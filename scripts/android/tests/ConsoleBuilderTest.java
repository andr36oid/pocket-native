package io.github.pocketnative;

import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/** Host-only checks for the build estimate and cartridge inspection. */
public final class ConsoleBuilderTest {
    public static void main(String[] args) throws Exception {
        check(!BuildMemory.sufficient(512L * 1024 * 1024), "512 MiB clone cannot start a build");
        check(!BuildMemory.sufficient(BuildMemory.MINIMUM_BYTES - 1), "just below the build threshold");
        check(BuildMemory.sufficient(BuildMemory.MINIMUM_BYTES), "exact build threshold");
        check(BuildMemory.sufficient(1_003_684L * 1024), "Ultra measured memory passes");
        check(BuildMemory.MESSAGE.contains("official Pocket Native app") &&
                BuildMemory.MESSAGE.contains("Pocket Native kit on a PC"), "both off-device alternatives");
        check(BuildTiming.minutes("0004000000054000", 0) == 40, "SM3DL estimate");
        check(BuildTiming.minutes("0004000000055D00", 0) == 155, "Pokémon estimate");
        check(BuildTiming.remaining(600_000, 120_000, 25, 100) == 450_000, "weighted ETA (2026-12-14: blended, 1/4 pace 6 min + 3/4 estimate 8 min)");
        check(BuildTiming.remaining(600_000, 120_000, 100, 100) == 0, "completed ETA");
        check(BuildTiming.remaining(600_000, 123_000, 0, 0) == 477_000, "initial ETA");

        ByteBuffer image = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN);
        image.position(0x100);
        image.put(new byte[] {'N', 'C', 'S', 'D'}).putInt(0x120, 1).putInt(0x124, 1);
        image.position(0x300);
        image.put(new byte[] {'N', 'C', 'C', 'H'}).putLong(0x318, 0x0004000000054000L);
        Path rom = Files.createTempFile("pocket-headers", ".cci");
        try {
            Files.write(rom, image.array());
            try (FileChannel input = FileChannel.open(rom)) {
                check("0004000000054000".equals(GameLibrary.titleId(input, false)), "encrypted cartridge estimate ID");
            }
            try {
                GameLibrary.titleId(rom.toFile());
                throw new AssertionError("encrypted ROM accepted as an installed build");
            } catch (java.io.IOException expected) {
                check(expected.getMessage().contains("encrypted"), "encryption validation");
            }
            image.put(0x38F, (byte) 4);
            Files.write(rom, image.array());
            check("0004000000054000".equals(GameLibrary.titleId(rom.toFile())), "decrypted cartridge ID");
            Files.write(rom, new byte[0x100]);
            try {
                GameLibrary.titleId(rom.toFile());
                throw new AssertionError("truncated ROM accepted");
            } catch (EOFException expected) {
                // The provider must skip this build.
            }
            ByteBuffer cia = ByteBuffer.allocate(0x360).order(ByteOrder.LITTLE_ENDIAN);
            cia.putInt(0, 0x31).putInt(8, 0x21).putInt(12, 0x47).putInt(16, 0x250);
            cia.order(ByteOrder.BIG_ENDIAN).putInt(0x100, 0x10004)
                    .putLong(0x100 + 0x140 + 0x4C, 0x0004000000055D00L);
            Files.write(rom, cia.array());
            try (FileChannel input = FileChannel.open(rom)) {
                check("0004000000055D00".equals(GameLibrary.ciaTitleId(input)), "CIA TMD title ID");
            }
            cia.order(ByteOrder.LITTLE_ENDIAN).putInt(16, 0x140);
            Files.write(rom, cia.array());
            try (FileChannel input = FileChannel.open(rom)) {
                GameLibrary.ciaTitleId(input);
                throw new AssertionError("TMD title read outside declared section");
            } catch (EOFException expected) {
                // A title ID must fit inside the metadata section.
            }
        } finally {
            Files.delete(rom);
        }
        cancelledWorkIsDeletedCompletely();
    }

    /**
     * andr36oid 2026-12-14, owner: "make sure the user can abort a recompile and no garbage is left behind". A
     * cancelled build's whole work folder goes, nested folders too, and nothing outside it.
     */
    static void cancelledWorkIsDeletedCompletely() throws Exception {
        Path root = Files.createTempDirectory("pn-clean");
        Path builds = Files.createDirectories(root.resolve(".console-builds"));
        Path job = builds.resolve("job-1");
        for (String file : new String[] {"recomp/hand/deep/deeper/a.o", "output/sysdata/romfs/b.bin",
                "preview/recomp/c.cpp", "source.3ds.part", "compile-slots", "prepared.txt"}) {
            Path p = job.resolve(file);
            Files.createDirectories(p.getParent());
            Files.write(p, new byte[] {1});
        }
        Path other = Files.createDirectories(builds.resolve("job-2"));
        Files.write(other.resolve("keep"), new byte[] {1});
        Path games = Files.createDirectories(root.resolve("games"));
        Files.write(games.resolve("built.so"), new byte[] {1});
        Files.createSymbolicLink(job.resolve("output/link-to-games"), games);

        check(ConsoleBuilder.deleteWork(job.toFile()), "the work folder is reported gone");
        check(!Files.exists(job, java.nio.file.LinkOption.NOFOLLOW_LINKS), "nothing of the cancelled build is left");
        check(Files.exists(other.resolve("keep")), "another build's work stays");
        check(Files.exists(games.resolve("built.so")), "a link inside the work folder is removed, not followed");
        check(Files.exists(builds), "the shared builds folder stays");
        check(!ConsoleBuilder.deleteWork(games.toFile()) && Files.exists(games.resolve("built.so")),
                "a folder outside .console-builds is never deleted");
        check(!ConsoleBuilder.deleteWork(builds.toFile()) && Files.exists(other.resolve("keep")),
                "the builds folder itself is never deleted");
        check(ConsoleBuilder.deleteWork(builds.resolve("job-gone").toFile()), "a missing work folder is already clean");
    }

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }
}
