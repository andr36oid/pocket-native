package io.github.pocketnative;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Resolves game IDs using only the app's library on mounted volumes. */
final class GameLibrary {
    private GameLibrary() {}

    static String normalize(String id) {
        return id != null && id.matches("[0-9A-Fa-f]{16}") ? id.toUpperCase(Locale.ROOT) : null;
    }

    static List<File> volumes(Context context) {
        List<File> found = new ArrayList<>();
        for (File dir : context.getExternalFilesDirs(null)) {
            if (dir != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dir))) {
                found.add(dir);
            }
        }
        found.sort((a, b) -> Long.compare(b.getUsableSpace(), a.getUsableSpace()));
        return found;
    }

    static File code(Context context, File folder) {
        StorageVolume volume = context.getSystemService(StorageManager.class).getStorageVolume(folder);
        String uuid = volume == null ? null : volume.getUuid();
        File base = new File(context.getFilesDir(), "code");
        File bucket = new File(base, uuid == null ? "primary" : uuid);
        return new File(bucket, folder.getName() + ".so");
    }

    static File previewMarker(Context context, File folder) {
        return new File(code(context, folder).getParentFile(), folder.getName() + ".partial");
    }

    static String previewOwner(Context context, File folder) {
        if (folder == null) return null;
        try {
            return new String(Files.readAllBytes(previewMarker(context, folder).toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException missing) {
            return null;
        }
    }

    static File previewFolder(Context context, String input, String jobId) {
        String id = normalize(input);
        if (id == null) return null;
        for (File volume : volumes(context)) {
            File folder = new File(new File(volume, "games"), id);
            if (jobId.equals(previewOwner(context, folder)) && new File(folder, "game.3ds").isFile()) {
                return folder;
            }
        }
        return null;
    }

    static Map<String, File> games(Context context) {
        Map<String, File> found = new TreeMap<>();
        for (File volume : volumes(context)) {
            File[] folders = new File(volume, "games").listFiles();
            if (folders == null) {
                continue;
            }
            for (File folder : folders) {
                String id = normalize(folder.getName());
                if (id != null && id.equals(folder.getName()) && ready(context, folder)) {
                    found.putIfAbsent(id, folder);
                }
            }
        }
        return found;
    }

    static File find(Context context, String input) {
        String id = normalize(input);
        if (id != null) {
            for (File volume : volumes(context)) {
                File folder = new File(new File(volume, "games"), id);
                if (ready(context, folder)) {
                    return folder;
                }
            }
        }
        return null;
    }

    private static boolean ready(Context context, File folder) {
        if (!folder.isDirectory() || !code(context, folder).isFile()) {
            return false;
        }
        try {
            checkCode(code(context, folder));
            return folder.getName().equals(titleId(new File(folder, "game.3ds")));
        } catch (IOException error) {
            return false;
        }
    }

    static String titleId(File rom) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(rom, "r")) {
            return titleId(in.getChannel(), true);
        }
    }

    static String titleId(FileChannel in, boolean requireDecrypted) throws IOException {
        ByteBuffer card = header(in, 0x100, 0x90);
        if (!"NCSD".equals(new String(card.array(), 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("Expected a .3ds or .cci game");
        }
        long unit = mediaUnit(card);
        long first = Integer.toUnsignedLong(card.getInt(0x20)) * unit;
        if (first < unit) {
            throw new IOException("Missing the game partition");
        }
        if (requireDecrypted) {
            long firstSize = Integer.toUnsignedLong(card.getInt(0x24)) * unit;
            if (firstSize < 0x190) throw new IOException("Missing the game partition");
            long extent = in.size();
            for (int partition = 0; partition < 8; partition++) {
                int offset = 0x20 + partition * 8;
                long at = Integer.toUnsignedLong(card.getInt(offset)) * unit;
                long bytes = Integer.toUnsignedLong(card.getInt(offset + 4)) * unit;
                if (bytes != 0 && (at < unit || at > extent || bytes > extent - at)) {
                    throw new EOFException("The built game's cartridge is truncated");
                }
            }
        }
        ByteBuffer ncch = header(in, first + 0x100, 0x90);
        if (!"NCCH".equals(new String(ncch.array(), 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("Missing the game partition");
        }
        if (requireDecrypted && (ncch.get(0x8F) & 4) == 0) {
            throw new IOException("The built game is still encrypted");
        }
        return String.format(Locale.ROOT, "%016X", ncch.getLong(0x18));
    }

    static boolean cartridgeEncrypted(FileChannel in) throws IOException {
        ByteBuffer card = header(in, 0x100, 0x90);
        long first = Integer.toUnsignedLong(card.getInt(0x20)) * mediaUnit(card);
        return (header(in, first + 0x18f, 1).get(0) & 4) == 0;
    }

    private static long mediaUnit(ByteBuffer card) throws IOException {
        int exponent = Byte.toUnsignedInt(card.get(0x8e));
        if (exponent > 15) throw new IOException("Invalid cartridge media unit");
        return 0x200L << exponent;
    }

    static String ciaTitleId(FileChannel in) throws IOException {
        ByteBuffer cia = header(in, 0, 0x14);
        long length = Integer.toUnsignedLong(cia.getInt(0));
        long certificates = Integer.toUnsignedLong(cia.getInt(8));
        long ticket = Integer.toUnsignedLong(cia.getInt(12));
        long tmdSize = Integer.toUnsignedLong(cia.getInt(16));
        long tmd = aligned(aligned(aligned(length) + certificates) + ticket);
        if (length < 0x14 || tmdSize < 4 || tmd + tmdSize > in.size()) {
            throw new EOFException("The CIA metadata is truncated");
        }
        int body;
        switch (header(in, tmd, 4).order(ByteOrder.BIG_ENDIAN).getInt(0)) {
            case 0x10000: case 0x10003: body = 0x240; break;
            case 0x10001: case 0x10004: body = 0x140; break;
            case 0x10002: case 0x10005: body = 0x80; break;
            default: throw new IOException("Unknown CIA metadata signature");
        }
        long title = body + 0x4CL;
        if (title + 8 > tmdSize) throw new EOFException("The CIA title ID is truncated");
        return String.format(Locale.ROOT, "%016X",
                header(in, tmd + title, 8).order(ByteOrder.BIG_ENDIAN).getLong(0));
    }

    private static long aligned(long bytes) {
        return (bytes + 63) & ~63L;
    }

    private static ByteBuffer header(FileChannel file, long offset, int bytes) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        while (data.hasRemaining()) {
            if (file.read(data, offset + data.position()) <= 0) {
                throw new EOFException("The game header is truncated");
            }
        }
        return data;
    }

    static void checkCode(File library) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(library, "r")) {
            FileChannel file = in.getChannel();
            long length = file.size();
            ByteBuffer elf = header(file, 0, 64);
            if (elf.getInt(0) != 0x464c457f || elf.get(4) != 2 || elf.get(5) != 1 ||
                    elf.getShort(16) != 3 || elf.getShort(18) != 183 || elf.getShort(0x34) != 64) {
                throw new IOException("Expected a 64-bit ARM shared library");
            }
            long programs = elf.getLong(0x20), sections = elf.getLong(0x28);
            int programSize = Short.toUnsignedInt(elf.getShort(0x36));
            int programCount = Short.toUnsignedInt(elf.getShort(0x38));
            int sectionSize = Short.toUnsignedInt(elf.getShort(0x3a));
            int sectionCount = Short.toUnsignedInt(elf.getShort(0x3c));
            if (programs < 64 || programSize != 56 || programCount == 0 ||
                    !within(programs, (long) programSize * programCount, length) ||
                    (sections != 0 && (sectionSize != 64 ||
                            !within(sections, (long) sectionSize * Math.max(1, sectionCount), length)))) {
                throw new EOFException("The built game's library is truncated");
            }
            boolean loadable = false;
            for (int i = 0; i < programCount; i++) {
                ByteBuffer program = header(file, programs + (long) i * programSize, programSize);
                if (program.getInt(0) != 1) continue; // PT_LOAD
                long bytes = program.getLong(0x20);
                if (!within(program.getLong(8), bytes, length) || program.getLong(0x28) < bytes) {
                    throw new EOFException("The built game's library data is truncated");
                }
                loadable |= bytes > 0;
            }
            if (!loadable) throw new IOException("The built game's library has no loadable code");
        }
    }

    private static boolean within(long offset, long bytes, long length) {
        return offset >= 0 && offset <= length && bytes >= 0 && bytes <= length - offset;
    }
}
