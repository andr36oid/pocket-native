package io.github.pocketnative;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 3DS save import (owner pick 2026-12-13): saves backed up on a real 3DS with Checkpoint
 * (3ds/Checkpoint/saves/0x<unique id> <name>/<backup>/) or JKSM / JKSV (JKSM/Saves/<name>/<backup>/,
 * JKSV/<name>/<backup>/) become a game's save here. The save before stays as <id>.before-import.
 */
final class SaveImport {
    private SaveImport() {}

    static final class Backup {
        final File dir;
        final String tool;

        Backup(File dir, String tool) {
            this.dir = dir;
            this.tool = tool;
        }
    }

    /** The storages' own folders: internal storage and each card (where Checkpoint keeps 3ds/). */
    static List<File> roots(android.content.Context context) {
        List<File> out = new ArrayList<>();
        for (File volume : GameLibrary.volumes(context)) {
            String path = volume.getAbsolutePath();
            int at = path.indexOf("/Android/");
            File root = new File(at > 0 ? path.substring(0, at) : path);
            if (!out.contains(root)) out.add(root);
        }
        return out;
    }

    /** Checkpoint's folder id: the title's unique id, 0x and five hex digits. */
    static String checkpointId(String titleId) {
        long tid = Long.parseUnsignedLong(titleId, 16);
        return String.format(Locale.ROOT, "0x%05X", (tid >> 8) & 0xFFFFF);
    }

    static String plain(String name) {
        // "Pokemon X (Europe) (En,Fr) [!]" is "Pokemon X" in a JKSM folder
        String bare = (name == null ? "" : name).replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ");
        String n = Normalizer.normalize(bare, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return n.replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** Every backup of this game on these storages, newest first. */
    static List<Backup> backups(List<File> roots, String titleId, String name) {
        List<Backup> out = new ArrayList<>();
        String id = checkpointId(titleId), wanted = plain(name);
        for (File root : roots) {
            File[] games = new File(root, "3ds/Checkpoint/saves").listFiles();
            if (games != null) for (File g : games) {
                if (g.isDirectory() && (g.getName().equalsIgnoreCase(id) || g.getName().toUpperCase(Locale.ROOT).startsWith(id.toUpperCase(Locale.ROOT) + " "))) {
                    add(out, g, "Checkpoint");
                }
            }
            for (String[] place : new String[][] {{"JKSV", "JKSV"}, {"JKSM/Saves", "JKSM"}}) {
                File[] titles = new File(root, place[0]).listFiles();
                if (titles == null || wanted.isEmpty()) continue;
                for (File t : titles) if (t.isDirectory() && plain(t.getName()).equals(wanted)) add(out, t, place[1]);
            }
        }
        out.sort((a, b) -> Long.compare(newest(b.dir), newest(a.dir)));
        return out;
    }

    private static void add(List<Backup> out, File game, String tool) {
        File[] backups = game.listFiles();
        if (backups != null) for (File b : backups) if (b.isDirectory()) out.add(new Backup(b, tool));
    }

    /** The newest file in it: a folder's own time changes whenever something is added to it. */
    private static long newest(File dir) {
        long time = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) time = Math.max(time, f.isDirectory() ? newest(f) : f.lastModified());
        return time;
    }

    /** The backup's files become the save; the save there before the first import is kept. */
    static void importInto(File backup, File save) throws IOException {
        File parent = save.getParentFile();
        Files.createDirectories(parent.toPath());
        File before = new File(parent, save.getName() + ".before-import");
        File incoming = new File(parent, save.getName() + ".importing");
        delete(incoming);
        copy(backup, incoming);
        if (save.exists()) {
            if (!before.exists()) {
                if (!save.renameTo(before)) throw new IOException("Could not keep the save before");
            } else {
                delete(save);
            }
        }
        if (!incoming.renameTo(save)) throw new IOException("Could not put the save in place");
    }

    private static void copy(File from, File to) throws IOException {
        Files.createDirectories(to.toPath());
        File[] files = from.listFiles();
        if (files == null) return;
        for (File f : files) {
            File target = new File(to, f.getName());
            if (f.isDirectory()) copy(f, target);
            else Files.copy(f.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private static void delete(File f) throws IOException {
        if (!f.exists()) return;
        File[] files = f.isDirectory() && !Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (files != null) for (File c : files) delete(c);
        if (!f.delete()) throw new IOException("Could not remove " + f);
    }
}
