package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.BatteryManager;
import android.os.Environment;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowEnvironment;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class QueueStoreTest {
    private static final String MARIO = "0004000000054000";
    private static final String POKEMON = "0004000000055D00";

    @Test public void rereadAfterInterruptionKeepsOrderAndObjects() throws Exception {
        Context context = context();
        BuildJob mario = enqueue(context, MARIO);
        BuildJob pokemon = enqueue(context, POKEMON);
        assertEquals(mario.jobId, BuildQueue.next(context, true, 100).jobId);

        mario.status = "building";
        mario.step = BuildJob.COMPILE;
        mario.done = 8;
        mario.total = 58;
        mario.compileMs = 120_000;
        BuildQueue.checkpoint(context, mario, false);

        BuildJob resumed = BuildQueue.next(context, true, 100);
        assertEquals(mario.jobId, resumed.jobId);
        assertEquals(mario.source, resumed.source);
        assertEquals(BuildJob.COMPILE, resumed.step);
        assertEquals(8, resumed.done);
        assertEquals(58, resumed.total);
        assertEquals(120_000, resumed.compileMs);

        resumed.step = BuildJob.COMPLETE;
        resumed.status = "complete";
        BuildQueue.checkpoint(context, resumed, true);
        assertEquals(pokemon.jobId, BuildQueue.next(context, true, 100).jobId);
    }

    @Test public void userPauseAndBatteryPauseHaveDifferentResumeRules() throws Exception {
        Context context = context();
        BuildJob mario = enqueue(context, MARIO);
        BuildJob pokemon = enqueue(context, POKEMON);

        assertNull(BuildQueue.next(context, false, 19));
        assertEquals("waiting_for_charge", BuildQueue.read(context).get(0).state());
        assertTrue(BuildQueue.waitingForCharge(context));
        assertNull(BuildQueue.next(context, false, 50));
        assertEquals(mario.jobId, BuildQueue.next(context, true, 12).jobId);

        BuildQueue.control(context, "pause", mario.jobId);
        assertNull(BuildQueue.next(context, true, 100));
        assertFalse(BuildQueue.waitingForCharge(context));
        BuildQueue.control(context, "resume", mario.jobId);
        assertEquals(mario.jobId, BuildQueue.next(context, false, 20).jobId);

        BuildQueue.control(context, "cancel", mario.jobId);
        assertEquals("cancelled", BuildQueue.read(context).get(0).state());
        assertEquals(pokemon.jobId, BuildQueue.next(context, true, 20).jobId);
        BuildQueue.control(context, "dismiss", mario.jobId);
        assertEquals(1, BuildQueue.read(context).size());
    }

    @Test public void settingsKeepUnspecifiedFieldsAndDoNotLeakAcrossTitles() {
        Context context = context();
        Bundle cap = new Bundle();
        cap.putInt("frame_cap", 60);
        assertTrue(TitleSettings.set(context, MARIO, cap));
        Bundle layout = new Bundle();
        layout.putString("screen_layout", "swapped");
        assertTrue(TitleSettings.set(context, MARIO, layout));
        assertEquals(60, TitleSettings.effectiveCap(context, MARIO));
        assertEquals("swapped", TitleSettings.layout(context, MARIO));
        assertEquals(30, TitleSettings.effectiveCap(context, POKEMON));
        assertEquals("auto", TitleSettings.layout(context, POKEMON));
    }

    @Test public void chargingStatusUsesPlugAndScaledBatteryLevel() {
        Intent status = new Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 39)
                .putExtra(BatteryManager.EXTRA_SCALE, 200);
        ConsoleBuilder.Battery unplugged = new ConsoleBuilder.Battery(status);
        assertEquals(19, unplugged.percent);
        assertTrue(unplugged.low());
        status.putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC);
        assertFalse(new ConsoleBuilder.Battery(status).low());
    }

    @Test public void upgradesTheSingleBuildCheckpoint() throws Exception {
        Context context = context();
        BuildJob old = BuildJob.create(Uri.parse("file:///original.cci"), "original.cci", ".cci", 100, MARIO);
        File legacy = new File(context.getFilesDir(), "console-build.json");
        Files.write(legacy.toPath(), old.encode().put("status", "Building").put("step", BuildJob.COMPILE)
                .put("titleId", MARIO).put("done", 8).toString().getBytes(StandardCharsets.UTF_8));
        BuildJob migrated = BuildQueue.next(context, true, 80);
        assertEquals(MARIO, migrated.sourceTitle);
        assertEquals(8, migrated.done);
        assertEquals(BuildJob.COMPILE, migrated.step);
        assertFalse(legacy.exists());
        assertEquals(migrated.jobId, BuildQueue.read(context).get(0).jobId);
    }

    @Test public void progressRowsHaveTheDocumentedColumnsAndNotify() throws Exception {
        Context context = context();
        GamesProvider provider = new GamesProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = GamesProvider.GAMES.getAuthority();
        provider.attachInfo(context, info);
        assertThrows(SecurityException.class, () -> provider.query(GamesProvider.BUILDS, null, null, null, null));
        shadowOf(provider).setCallingPackage("org.andr36oid.yasaburo");

        BuildJob job = enqueue(context, MARIO);
        assertTrue(shadowOf(context.getContentResolver()).getNotifiedUris().stream()
                .anyMatch(entry -> GamesProvider.BUILDS.equals(entry.uri)));
        try (Cursor cursor = provider.query(GamesProvider.BUILDS, null, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(job.jobId, cursor.getString(cursor.getColumnIndexOrThrow("job_id")));
            assertEquals(MARIO, cursor.getString(cursor.getColumnIndexOrThrow("title_id")));
            assertEquals("queued", cursor.getString(cursor.getColumnIndexOrThrow("state")));
            assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("percent")));
            assertEquals(GamesProvider.BUILDS, cursor.getNotificationUri());
        }
    }

    @Test public void cardScanPublishesAValidBuildAndKeepsTheOriginal() throws Exception {
        Context context = context();
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
        File appFiles = context.getExternalFilesDir(null);
        assertNotNull(appFiles);
        File source = new File(appFiles, "Pocket Native/games");
        File dump = new File(source, "kit-media-id");
        Files.createDirectories(dump.toPath());
        ByteBuffer rom = ByteBuffer.allocate(0x390).order(ByteOrder.LITTLE_ENDIAN);
        rom.position(0x100);
        rom.put(new byte[] {'N', 'C', 'S', 'D'}).putInt(0x120, 1);
        rom.position(0x300);
        rom.put(new byte[] {'N', 'C', 'C', 'H'}).putLong(0x318, Long.parseUnsignedLong(MARIO, 16));
        rom.put(0x38f, (byte) 4);
        ByteBuffer library = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        library.put(new byte[] {0x7f, 'E', 'L', 'F', 2, 1, 1}).putShort(16, (short) 3).putShort(18, (short) 183);
        Files.write(new File(dump, "game.3ds").toPath(), rom.array());
        Files.write(new File(dump, "title.so").toPath(), library.array());

        CardImportService importer = Robolectric.buildService(CardImportService.class).create().get();
        importer.scan(source, appFiles);
        File published = new File(appFiles, "games/" + MARIO);
        assertTrue(new File(published, "game.3ds").isFile());
        assertTrue(GameLibrary.code(context, published).isFile());
        assertTrue(new File(dump, "game.3ds").isFile());
        importer.scan(source, appFiles);
        assertEquals(1, new File(appFiles, "games").list().length);
    }

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }

    private static BuildJob enqueue(Context context, String title) throws Exception {
        Uri source = Uri.parse("content://org.andr36oid.yasaburo.files/f/" + title);
        BuildJob job = BuildJob.create(source, title + ".cci", ".cci", 123, title);
        BuildQueue.enqueue(context, job);
        return job;
    }
}
