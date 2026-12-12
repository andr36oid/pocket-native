package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowEnvironment;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Bug hunt proofs. Each test describes the behavior a user needs and fails on the current fork. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class BugHuntTest {
    private static final String MARIO = "0004000000054000";

    private Context context;
    private File appFiles;

    @Before public void mount() {
        context = RuntimeEnvironment.getApplication();
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
        appFiles = context.getExternalFilesDir(null);
        assertNotNull(appFiles);
        ShadowEnvironment.setExternalStorageState(appFiles, Environment.MEDIA_MOUNTED);
    }

    /** Control: a complete, fresh kit build is imported and found, so the failures below are not the harness. */
    @Test public void controlValidBuildImports() throws Exception {
        kitBuild("kit", rom(MARIO, 2));
        Robolectric.buildService(CardImportService.class).create().get()
                .scan(new File(appFiles, "Pocket Native/games"), appFiles);
        assertNotNull(GameLibrary.find(context, MARIO));
    }

    /** A decrypted NCSD image whose header is valid. imageUnits is the NCSD size field at 0x104. */
    static byte[] rom(String title, long imageUnits) {
        ByteBuffer rom = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN);
        rom.position(0x100);
        rom.put(new byte[] {'N', 'C', 'S', 'D'});
        rom.putInt(0x104, (int) imageUnits);
        rom.putInt(0x120, 1).putInt(0x124, (int) Math.max(1, imageUnits - 1));
        rom.position(0x300);
        rom.put(new byte[] {'N', 'C', 'C', 'H'}).putLong(0x318, Long.parseUnsignedLong(title, 16));
        rom.put(0x38f, (byte) 4);
        return rom.array();
    }

    static byte[] library() {
        ByteBuffer library = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
        library.put(new byte[] {0x7f, 'E', 'L', 'F', 2, 1, 1}).putShort(16, (short) 3).putShort(18, (short) 183);
        library.putLong(0x20, 64).putShort(0x34, (short) 64)
                .putShort(0x36, (short) 56).putShort(0x38, (short) 1);
        library.putInt(64, 1).putLong(64 + 0x20, 128).putLong(64 + 0x28, 128);
        return library.array();
    }

    private File kitBuild(String folder, byte[] rom) throws Exception {
        File dump = new File(appFiles, "Pocket Native/games/" + folder);
        Files.createDirectories(dump.toPath());
        Files.write(new File(dump, "game.3ds").toPath(), rom);
        Files.write(new File(dump, "title.so").toPath(), library());
        return dump;
    }

    /**
     * BUG 1. The games card keeps Android/data/.../files/games/<id> (game + saves) but the
     * executable code lives in this console's internal storage. After the card moves to another
     * console, or userdata is wiped while the games card is kept, the folder is hidden and
     * Launcher.settle refuses every re-import and every console rebuild because the folder exists.
     */
    @Test public void staleLibraryFolderWithoutCodeCanBeRepairedByImport() throws Exception {
        File stale = new File(appFiles, "games/" + MARIO);
        Files.createDirectories(new File(stale, "data").toPath());
        Files.write(new File(stale, "game.3ds").toPath(), rom(MARIO, 2));
        Files.write(new File(stale, "data/save.bin").toPath(), new byte[] {1, 2, 3});
        assertNull("precondition: without this console's code the game is hidden", GameLibrary.find(context, MARIO));

        File source = new File(appFiles, "Pocket Native/games");
        kitBuild("kit", rom(MARIO, 2));
        CardImportService importer = Robolectric.buildService(CardImportService.class).create().get();
        importer.scan(source, appFiles);

        assertArrayEquals("the user's save must survive unchanged", new byte[] {1, 2, 3},
                Files.readAllBytes(new File(stale, "data/save.bin").toPath()));
        assertNotNull("importing a valid build must make the game playable again", GameLibrary.find(context, MARIO));
    }

    /** BUG 1, console path: the end of a 40-70 minute console build calls the same settle. */
    @Test public void consoleBuildInstallSucceedsOverStaleFolder() throws Exception {
        File stale = new File(appFiles, "games/" + MARIO);
        Files.createDirectories(stale.toPath());
        Files.write(new File(stale, "game.3ds").toPath(), rom(MARIO, 2));

        File output = new File(appFiles, ".console-builds/job/output");
        Files.createDirectories(output.toPath());
        Files.write(new File(output, "game.3ds").toPath(), rom(MARIO, 2));
        Files.write(new File(output, "title.so").toPath(), library());
        // ConsoleBuilder.runBuild INSTALL: find(...) == null && !settle(...) -> "Could not add the built game to the library"
        assertTrue("INSTALL must not fail after the full build", Launcher.settle(context, output, new File(appFiles, "games")));
    }

    /**
     * BUG 2. A partially copied kit build (header intact, rest missing) is imported. The NCSD
     * header says the image is 0x100000 media units (512 MiB) but the file is 1 KiB.
     */
    @Test public void truncatedCardBuildIsNotPublished() throws Exception {
        kitBuild("partial", rom(MARIO, 0x100000));
        CardImportService importer = Robolectric.buildService(CardImportService.class).create().get();
        importer.scan(new File(appFiles, "Pocket Native/games"), appFiles);
        assertNull("a truncated game.3ds must not enter the library", GameLibrary.find(context, MARIO));
    }

    /**
     * BUG 3. "Choose files" -> game pack of a game that is already installed: settle returns
     * false and the full copy stays in games/.incoming-* forever (upstream deleted it).
     */
    @Test public void duplicatePackImportLeavesNoCopyBehind() throws Exception {
        kitBuild("first", rom(MARIO, 2));
        Robolectric.buildService(CardImportService.class).create().get()
                .scan(new File(appFiles, "Pocket Native/games"), appFiles);
        assertNotNull(GameLibrary.find(context, MARIO));

        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipped)) {
            zip.putNextEntry(new ZipEntry("pack/game.3ds"));
            zip.write(rom(MARIO, 2));
            zip.putNextEntry(new ZipEntry("pack/title.so"));
            zip.write(library());
        }
        Uri pack = Uri.parse("content://com.android.externalstorage.documents/document/pack.zip");
        shadowOf(context.getContentResolver()).registerInputStream(pack, new ByteArrayInputStream(zipped.toByteArray()));

        Intent play = new Intent(Launcher.PLAY_GAME).putExtra(Launcher.TITLE_ID, "FFFFFFFFFFFFFFFF");
        Launcher launcher = Robolectric.buildActivity(Launcher.class, play).create().get();
        Class<?> progress = Class.forName("io.github.pocketnative.Launcher$Progress");
        Method importPack = Launcher.class.getDeclaredMethod("importPack", Uri.class, progress);
        importPack.setAccessible(true);
        assertEquals(0, importPack.invoke(launcher, pack, null));

        String[] left = new File(appFiles, "games").list((dir, name) -> name.startsWith(".incoming-"));
        assertEquals("leftover import copies: " + java.util.Arrays.toString(left), 0, left.length);
    }

    /** BUG 4. Dismissing a failed job that never got work keeps Yasaburo's persisted ROM grant forever. */
    @Test public void dismissedFailedJobReleasesItsSourceGrant() throws Exception {
        Uri source = Uri.parse("content://org.andr36oid.yasaburo.files/f/" + MARIO);
        BuildJob job = BuildJob.create(source, MARIO + ".cci", ".cci", 123, MARIO);
        BuildQueue.enqueue(context, job);
        assertEquals(1, context.getContentResolver().getPersistedUriPermissions().size());

        // runBuild failed before chooseWork (low memory, missing tools, full card, ...)
        job.status = "failed";
        job.message = "There is not enough space for a copy of this game and its build files";
        BuildQueue.checkpoint(context, job, true);
        BuildQueue.control(context, "dismiss", job.jobId);

        assertEquals(0, BuildQueue.read(context).size());
        assertEquals("grant must be released with the dismissed job", 0,
                context.getContentResolver().getPersistedUriPermissions().size());
    }

    @Test public void refusesWhenRomFitsButBuildFilesDoNot() throws Exception {
        long mib = 1024L * 1024;
        long largest = GameLibrary.volumes(context).get(0).getUsableSpace();
        BuildJob job = BuildJob.create(Uri.fromFile(new File(appFiles, "large.cci")), "large.cci", ".cci",
                largest - 256 * mib, MARIO);
        assertThrows(IOException.class, () -> job.chooseWork(context));
        assertNull(job.work);
    }

    @Test public void spaceBudgetIncludesDecryptedCopyAndWorkingFiles() throws Exception {
        long gib = 1L << 30;
        BuildJob job = BuildJob.create(Uri.fromFile(new File(appFiles, "large.cci")), "large.cci", ".cci", 3 * gib, MARIO);
        assertEquals(7 * gib + gib / 2, job.requiredBytes());
        job.decrypt = false;
        assertEquals(4 * gib + gib / 2, job.requiredBytes());
    }

    @Test public void automaticFrameCapLeavesTheGameSettingAlone() throws Exception {
        Intent play = new Intent(Launcher.PLAY_GAME).putExtra(Launcher.TITLE_ID, "FFFFFFFFFFFFFFFF");
        Launcher launcher = Robolectric.buildActivity(Launcher.class, play).create().get();
        Method start = Launcher.class.getDeclaredMethod("start", File.class, boolean.class);
        start.setAccessible(true);
        File game = new File(appFiles, "games/" + MARIO);
        start.invoke(launcher, game, true);
        Intent first = shadowOf(launcher).getNextStartedActivity();
        assertFalse(first.hasExtra("launcher_frame_cap"));
        assertEquals("30", first.getStringExtra("launcher_default_frame_cap"));

        Bundle settings = new Bundle();
        settings.putInt("frame_cap", 60);
        assertTrue(TitleSettings.set(context, MARIO, settings));
        start.invoke(launcher, game, true);
        assertEquals("60", shadowOf(launcher).getNextStartedActivity().getStringExtra("launcher_frame_cap"));
    }

    @Test public void usesKeysInTheReachableCardRootFolder() throws Exception {
        File card = new File(appFiles, "test-card");
        File folder = new File(card, "Pocket Native");
        Files.createDirectories(folder.toPath());
        File keys = new File(folder, "aes_keys.txt");
        Files.write(keys.toPath(), new byte[] {1});

        Method findKeys = BuildInput.class.getDeclaredMethod("keysOnCard", File.class);
        assertEquals(keys, findKeys.invoke(null, card));
    }

    @Test public void queuedBuildWaitsUntilItsWorkCardMounts() throws Exception {
        Uri source = Uri.parse("content://org.andr36oid.yasaburo.files/f/" + MARIO);
        BuildJob job = BuildJob.create(source, MARIO + ".cci", ".cci", 123, MARIO);
        BuildQueue.enqueue(context, job);
        job.work = new File(appFiles, ".console-builds/" + job.jobId);
        job.step = BuildJob.COMPILE;
        job.status = "building";
        job.done = 8;
        BuildQueue.checkpoint(context, job, false);

        ShadowEnvironment.setExternalStorageState(appFiles, Environment.MEDIA_UNMOUNTED);
        assertNull(BuildQueue.next(context, true, 100));
        assertEquals("waiting_for_storage", BuildQueue.read(context).get(0).state());
        ShadowEnvironment.setExternalStorageState(appFiles, Environment.MEDIA_MOUNTED);
        assertEquals(8, BuildQueue.next(context, true, 100).done);
    }
}
