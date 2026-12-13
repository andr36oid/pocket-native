package io.github.pocketnative;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** 3DS save import (owner pick 2026-12-13): Checkpoint and JKSM backups from the cards. */
public final class SaveImportTest {
    private static int failed;

    private static void check(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : ": want " + want + " got " + got));
        if (!ok) failed++;
    }

    private static File write(File dir, String rel, String text, long time) throws Exception {
        File f = new File(dir, rel);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        f.setLastModified(time);
        return f;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        check("Checkpoint's folder id for Pokemon X", "0x0055D", SaveImport.checkpointId("0004000000055D00"));
        check("and for a long one", "0x00EC3", SaveImport.checkpointId("00040000000EC300"));

        File tmp = Files.createTempDirectory("saveimport").toFile();
        File card = new File(tmp, "card"), internal = new File(tmp, "internal");
        write(card, "3ds/Checkpoint/saves/0x0055D Pokemon X/20261101-120000/main", "older", 1_000_000L);
        write(card, "3ds/Checkpoint/saves/0x0055D Pokemon X/20261201-120000/main", "newer", 2_000_000L);
        write(card, "3ds/Checkpoint/saves/0x0055D Pokemon X/20261201-120000/sub/extra", "x", 2_000_000L);
        write(card, "3ds/Checkpoint/saves/0x00EC3 Link Between Worlds/a/save.bin", "zelda", 1_000_000L);
        write(internal, "JKSV/Pokemon X/2026-12-05/main", "jksv", 3_000_000L);
        write(internal, "JKSM/Saves/Pokemon X/old/main", "jksm", 500_000L);
        List<File> roots = Arrays.asList(card, internal);

        List<SaveImport.Backup> found = SaveImport.backups(roots, "0004000000055D00", "Pokemon X");
        check("all four Pokemon X backups", 4, found.size());
        check("newest first", "2026-12-05", found.get(0).dir.getName());
        check("labelled by its tool", "JKSV", found.get(0).tool);
        check("then Checkpoint's newest", "20261201-120000", found.get(1).dir.getName());
        check("JKSM names match without case and marks", 2,
                SaveImport.backups(roots, "0004000000099900", "POKÉMON  x").size());

        check("a launcher name with region tags matches too", 2,
                SaveImport.backups(roots, "0004000000099900", "Pokemon X (Europe) (En,Fr,De) [!]").size());
        File save = new File(tmp, "games/0004000000055D00/data/user/savedata/0004000000055D00");
        write(save, "main", "current", 4_000_000L);
        SaveImport.importInto(found.get(1).dir, save);
        check("the backup's files are the save now", "newer", read(new File(save, "main")));
        check("folders inside come along", "x", read(new File(save, "sub/extra")));
        check("the save before is kept", "current", read(new File(save.getParentFile(), "0004000000055D00.before-import/main")));
        SaveImport.importInto(found.get(0).dir, save);
        check("a second import keeps only the first save before", "current",
                read(new File(save.getParentFile(), "0004000000055D00.before-import/main")));
        check("and gives the second backup", "jksv", read(new File(save, "main")));
        check("no extra left from the earlier import", false, new File(save, "sub/extra").exists());

        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("ALL PASSED (SaveImport)");
    }
}
