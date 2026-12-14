package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

final class BuildInput {
    private BuildInput() {}

    static BuildJob read(Context context, String source, String title) throws IOException {
        return read(context, source, title, 0);
    }

    /** measured: the build time Yasaburo knows for this game (its bundled list), 0 when none. */
    static BuildJob read(Context context, String source, String title, int measured) throws IOException {
        Uri uri = Uri.parse(source == null ? "" : source);
        if (!"content".equals(uri.getScheme()) || !"org.andr36oid.yasaburo.files".equals(uri.getAuthority())) {
            throw new IOException("Choose a 3DS game in Yasaburo");
        }
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String name;
        long size;
        try (Cursor metadata = context.getContentResolver().query(uri, columns, null, null, null)) {
            if (metadata == null || !metadata.moveToFirst() || metadata.isNull(0)) {
                throw new IOException("The original game could not be opened");
            }
            name = metadata.getString(0);
            size = metadata.isNull(1) ? -1 : metadata.getLong(1);
        }
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
        if (!supported(extension)) {
            throw new IOException("Choose a .3ds, .cci, .cia or .3dsx game");
        }
        try (ParcelFileDescriptor.AutoCloseInputStream input = open(context, uri)) {
            FileChannel file = input.getChannel();
            if (!title.equals(title(file, extension))) throw new IOException("The selected game's title ID changed");
            long bytes = file.size();
            if (bytes <= 0 || (size > 0 && size != bytes)) throw new IOException("The original game's size changed");
            BuildJob job = BuildJob.create(uri, name, extension, bytes, title, BuildTiming.minutes(context, title, bytes, measured));
            job.decrypt = ".cia".equals(extension) || (!".3dsx".equals(extension) && GameLibrary.cartridgeEncrypted(file));
            return job;
        }
    }

    static String title(Context context, Uri uri, String extension) throws IOException {
        try (ParcelFileDescriptor.AutoCloseInputStream input = open(context, uri)) {
            return title(input.getChannel(), extension);
        }
    }

    static boolean supported(String extension) {
        return ".cia".equals(extension) || ".cci".equals(extension) || ".3ds".equals(extension) || ".3dsx".equals(extension);
    }

    static boolean encrypted(Context context, Uri uri, String extension) throws IOException {
        if (".cia".equals(extension)) return true;
        if (".3dsx".equals(extension)) return false;
        try (ParcelFileDescriptor.AutoCloseInputStream input = open(context, uri)) {
            return GameLibrary.cartridgeEncrypted(input.getChannel());
        }
    }

    static String title(FileChannel file, String extension) throws IOException {
        if (".3dsx".equals(extension) && homebrew(file)) return homebrewTitleId(file);
        return ".cia".equals(extension) ? GameLibrary.ciaTitleId(file) : GameLibrary.titleId(file, false);
    }

    private static boolean homebrew(FileChannel file) throws IOException {
        java.nio.ByteBuffer magic = java.nio.ByteBuffer.allocate(4);
        file.read(magic, 0);
        return "3DSX".equals(new String(magic.array(), 0, magic.position(), java.nio.charset.StandardCharsets.US_ASCII));
    }

    /** As 3dsrecomp homebrew gives it: 0x00040000_F0xxxxx00, xxxxx the low 20 bits of the file's CRC-32. */
    static String homebrewTitleId(FileChannel file) throws IOException {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(1 << 16);
        long at = 0;
        int count;
        while ((count = file.read(buffer, at)) > 0) {
            crc.update(buffer.array(), 0, count);
            at += count;
            buffer.clear();
        }
        long id = 0x00040000F0000000L | ((crc.getValue() & 0xFFFFFL) << 8);
        return String.format(Locale.ROOT, "%016X", id);
    }

    private static ParcelFileDescriptor.AutoCloseInputStream open(Context context, Uri uri) throws IOException {
        ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
        if (descriptor == null) throw new IOException("The original game could not be opened");
        return new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
    }

    static File keysOnCard(File root) {
        if (root == null) return null;
        File keys = new File(root, "Pocket Native/aes_keys.txt");
        return keys.isFile() && keys.canRead() ? keys : null;
    }

    static File biosOnCard(File root) {
        if (root == null) return null;
        File bios = new File(root, "bios");
        if (Files.isSymbolicLink(bios.toPath())) return null;
        for (String name : new String[] {"boot9.bin", "boot9_prot.bin", "3dsdec.keys"}) {
            File candidate = new File(bios, name);
            if (!Files.isSymbolicLink(candidate.toPath()) && candidate.isFile() && candidate.canRead()) return bios;
        }
        return null;
    }

    static void addKeyArgs(List<String> args, Context context, Uri source, File workVolume) {
        File explicit = keys(context, source, workVolume);
        if (explicit != null) {
            args.add("--keys");
            args.add(explicit.getPath());
            return;
        }
        StorageManager storage = context.getSystemService(StorageManager.class);
        File original = sourcePath(source);
        StorageVolume originalVolume = original == null ? null : storage.getStorageVolume(original);
        File bios = null;
        if (originalVolume != null && originalVolume.isRemovable()) {
            bios = biosOnCard(originalVolume.getDirectory());
        } else {
            for (StorageVolume volume : storage.getStorageVolumes()) {
                if (!volume.isRemovable() || !(Environment.MEDIA_MOUNTED.equals(volume.getState()) ||
                        Environment.MEDIA_MOUNTED_READ_ONLY.equals(volume.getState()))) continue;
                bios = biosOnCard(volume.getDirectory());
                if (bios != null) break;
            }
        }
        if (bios != null) {
            args.add("--bios");
            args.add(bios.getPath());
        }
    }

    static File keys(Context context, Uri source, File workVolume) {
        StorageManager storage = context.getSystemService(StorageManager.class);
        File original = sourcePath(source);
        StorageVolume originalVolume = original == null ? null : storage.getStorageVolume(original);
        if (originalVolume != null && originalVolume.isRemovable()) {
            File keys = keysOnCard(originalVolume.getDirectory());
            if (keys != null) return keys;
        }
        for (StorageVolume volume : storage.getStorageVolumes()) {
            if (!volume.isRemovable() || !Environment.MEDIA_MOUNTED.equals(volume.getState())) continue;
            File keys = keysOnCard(volume.getDirectory());
            if (keys != null) return keys;
        }
        File legacy = new File(workVolume, "ROMs/aes_keys.txt");
        return legacy.isFile() && legacy.canRead() ? legacy : null;
    }

    static boolean sourceCardMissing(Uri uri) {
        File file = sourcePath(uri);
        if (file == null) return false;
        File root = file;
        while (root.getParentFile() != null && !"/storage".equals(root.getParent())) root = root.getParentFile();
        return "/storage".equals(root.getParent()) && !root.getName().equals("emulated")
                && !root.getName().equals("self") && !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(root))
                && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(Environment.getExternalStorageState(root));
    }

    private static File sourcePath(Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) return new File(uri.getPath());
        List<String> path = uri.getPathSegments();
        if ("org.andr36oid.yasaburo.files".equals(uri.getAuthority()) && path.size() == 2 && "f".equals(path.get(0))) {
            return new File(path.get(1));
        }
        return null;
    }

    static void release(Context context, Uri uri) {
        if (!"content".equals(uri.getScheme())) return;
        try {
            context.getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException unavailable) {
            // The grant may already be gone if the source package was removed.
        }
    }
}
