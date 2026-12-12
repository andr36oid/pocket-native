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
        ByteBuffer card = header(in, 0x100, 0x24);
        if (!"NCSD".equals(new String(card.array(), 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("Expected a .3ds or .cci game");
        }
        long first = Integer.toUnsignedLong(card.getInt(0x20)) * 0x200L;
        if (first < 0x200) {
            throw new IOException("Missing the game partition");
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
            if (in.length() < 64 || in.readInt() != 0x7f454c46 || in.readUnsignedByte() != 2 || in.readUnsignedByte() != 1) {
                throw new IOException("Expected a 64-bit ARM shared library");
            }
            in.seek(16);
            if (in.readUnsignedShort() != 0x0300 || in.readUnsignedShort() != 0xb700) {
                throw new IOException("Expected a 64-bit ARM shared library");
            }
        }
    }
}
