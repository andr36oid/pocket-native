package io.github.pocketnative;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/** Builds for .3dsx homebrew (owner pick 2026-12-13): the title ID matches 3dsrecomp's, the build works on the cartridge it makes. */
public final class HomebrewTest {
    private static int failed;

    private static void check(String name, Object want, Object got) {
        boolean ok = want.equals(got);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : ": want " + want + " got " + got));
        if (!ok) failed++;
    }

    private static String title(byte[] bytes, String extension) throws Exception {
        File file = File.createTempFile("homebrew", extension);
        try {
            Files.write(file.toPath(), bytes);
            try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                return BuildInput.title(in.getChannel(), extension);
            }
        } finally {
            file.delete();
        }
    }

    /** a one-partition cartridge, its game partition decrypted, with the given program ID */
    private static byte[] cartridge(long program) {
        ByteBuffer b = ByteBuffer.allocate(0x4000 + 0x400).order(ByteOrder.LITTLE_ENDIAN);
        b.put(0x100, (byte) 'N').put(0x101, (byte) 'C').put(0x102, (byte) 'S').put(0x103, (byte) 'D');
        b.putInt(0x104, 0x22).putInt(0x120, 0x20).putInt(0x124, 2);
        int n = 0x4000;
        b.put(n + 0x100, (byte) 'N').put(n + 0x101, (byte) 'C').put(n + 0x102, (byte) 'C').put(n + 0x103, (byte) 'H');
        b.putLong(n + 0x118, program).put(n + 0x18F, (byte) 4);
        return b.array();
    }

    public static void main(String[] args) throws Exception {
        byte[] homebrew = new byte[64];
        homebrew[0] = '3'; homebrew[1] = 'D'; homebrew[2] = 'S'; homebrew[3] = 'X';
        for (int i = 4; i < 64; i++) homebrew[i] = (byte) (i - 4);
        // zlib.crc32 of these bytes, as 3dsrecomp homebrew gives it
        check("a .3dsx gets the title ID 3dsrecomp gives it", "00040000F5B51900", title(homebrew, ".3dsx"));
        check("once made a cartridge its ID is read from it", "00040000F5B51900", title(cartridge(0x00040000F5B51900L), ".3dsx"));
        check("a .3dsx is accepted", true, BuildInput.supported(".3dsx"));
        check("so are cartridges", true, BuildInput.supported(".3ds") && BuildInput.supported(".cci") && BuildInput.supported(".cia"));
        check("nothing else", false, BuildInput.supported(".nds"));
        BuildJob job = new BuildJob(null, "whittle.3dsx", ".3dsx", 64, 1, "j", "", new File("/w"));
        check("the build works on the cartridge made from it", new File("/w/source.3ds"), job.rom());
        check("and copies the .3dsx beside it", new File("/w/source.3dsx"), job.copied());
        BuildJob cia = new BuildJob(null, "game.cia", ".cia", 64, 1, "j", "", new File("/w"));
        check("other games are copied to where they are built from", cia.rom(), cia.copied());
        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("ALL PASSED (Homebrew)");
    }
}
