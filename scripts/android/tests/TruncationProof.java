package io.github.pocketnative;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/** BUG 2 (plain JVM): the import checks accept a header-only game.3ds and a header-only title.so. */
public final class TruncationProof {
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        ByteBuffer rom = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN);
        rom.position(0x100);
        rom.put(new byte[] {'N', 'C', 'S', 'D'});
        rom.putInt(0x104, 0x100000);              // NCSD says 512 MiB
        rom.putInt(0x120, 1).putInt(0x124, 0xFFFFF);
        rom.position(0x300);
        rom.put(new byte[] {'N', 'C', 'C', 'H'}).putLong(0x318, 0x0004000000054000L);
        rom.put(0x38f, (byte) 4);
        File game = new File(dir, "truncated-game.3ds");
        Files.write(game.toPath(), rom.array());

        ByteBuffer elf = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
        elf.put(new byte[] {0x7f, 'E', 'L', 'F', 2, 1, 1}).putShort(16, (short) 3).putShort(18, (short) 183);
        elf.putLong(0x20, 64).putShort(0x34, (short) 64)
                .putShort(0x36, (short) 56).putShort(0x38, (short) 1);
        elf.putInt(64, 1).putLong(64 + 0x20, 128).putLong(64 + 0x28, 128);
        elf.putLong(0x28, 50L * 1024 * 1024).putShort(0x3a, (short) 64).putShort(0x3c, (short) 1);
        File code = new File(dir, "truncated-title.so");
        Files.write(code.toPath(), elf.array());

        int failures = 0;
        try {
            String id = GameLibrary.titleId(game);
            System.out.println("FAIL: 1 KiB game.3ds whose header declares 512 MiB accepted as " + id);
            failures++;
        } catch (java.io.IOException expected) {
            System.out.println("ok: truncated game.3ds rejected: " + expected.getMessage());
        }
        try {
            GameLibrary.checkCode(code);
            System.out.println("FAIL: title.so with missing section headers accepted as complete");
            failures++;
        } catch (java.io.IOException expected) {
            System.out.println("ok: truncated title.so rejected: " + expected.getMessage());
        }
        elf.putLong(0x28, 0).putShort(0x3a, (short) 0).putShort(0x3c, (short) 0);
        elf.putLong(64 + 0x20, 256).putLong(64 + 0x28, 256);
        Files.write(code.toPath(), elf.array());
        try {
            GameLibrary.checkCode(code);
            System.out.println("FAIL: title.so with a truncated load segment accepted as complete");
            failures++;
        } catch (java.io.IOException expected) {
            System.out.println("ok: truncated ELF load segment rejected: " + expected.getMessage());
        }
        Files.delete(game.toPath());
        Files.delete(code.toPath());
        if (failures > 0) System.exit(1);
    }
}
