package io.github.pocketnative;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.app.ActivityManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import java.io.IOException;
import java.util.Arrays;
import java.io.File;
import java.util.List;

/** Publishes installed games and Yasaburo's private build queue and settings. */
public final class GamesProvider extends ContentProvider {
    static final Uri GAMES = Uri.parse("content://org.andr36oid.pocketnative.games/games");
    static final Uri BUILDS = Uri.parse("content://org.andr36oid.pocketnative.games/builds");
    private static final String COLUMN = "title_id";
    private static final String YASABURO = "org.andr36oid.yasaburo";
    private static final String REMOTE_CONTROL = "org.andr36oid.remotecontrol";
    private static final String[] BUILD_COLUMNS = {"job_id", COLUMN, "name", "state", "stage",
            "percent", "done", "total", "remaining_seconds", "elapsed_seconds", "message", "updated_at_ms", "partial"};

    @Override public boolean onCreate() {
        return true;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        if (selection != null || args != null || order != null) {
            throw new IllegalArgumentException("Only a column projection is supported");
        }
        if (BUILDS.equals(uri)) {
            requireCaller(true);
            long caller = Binder.clearCallingIdentity();
            try {
                return builds(projection);
            } catch (IOException failure) {
                throw new IllegalStateException(failure.getMessage(), failure);
            } finally {
                Binder.restoreCallingIdentity(caller);
            }
        }
        if (!GAMES.equals(uri)) throw new IllegalArgumentException("Unknown URI");
        if (projection != null && (projection.length != 1 || !COLUMN.equals(projection[0]))) {
            throw new IllegalArgumentException("Query accepts only the title_id column");
        }
        MatrixCursor cursor = new MatrixCursor(new String[] {COLUMN});
        for (String id : GameLibrary.games(getContext()).keySet()) cursor.addRow(new Object[] {id});
        cursor.setNotificationUri(getContext().getContentResolver(), GAMES);
        return cursor;
    }

    private Cursor builds(String[] projection) throws IOException {
        List<String> columns = Arrays.asList(BUILD_COLUMNS);
        String[] result = projection == null ? BUILD_COLUMNS : projection;
        int[] indexes = new int[result.length];
        for (int i = 0; i < result.length; i++) {
            indexes[i] = columns.indexOf(result[i]);
            if (indexes[i] < 0) throw new IllegalArgumentException("Unknown build column");
        }
        MatrixCursor cursor = new MatrixCursor(result);
        for (BuildJob job : BuildQueue.read(getContext())) {
            String state = job.state();
            Object[] full = {job.jobId, job.sourceTitle, job.name, state, job.stage(),
                    BuildQueuePolicy.percent(state, job.doneWeight, job.totalWeight), job.done, job.total,
                    job.remainingSeconds(), job.elapsedMs / 1000, job.message, job.updatedAt, job.partial ? 1 : 0};
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (int index : indexes) row.add(full[index]);
        }
        cursor.setNotificationUri(getContext().getContentResolver(), BUILDS);
        return cursor;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        requireCaller("pause".equals(method) || "resume".equals(method) ||
                "cancel".equals(method) || "refresh".equals(method));
        if (("export_build".equals(method) || "import_build".equals(method)) &&
                !NearbyBuilds.platformSigned(getContext(), getCallingPackage())) throw new SecurityException();
        long caller = Binder.clearCallingIdentity();
        Context context = getContext();
        Bundle result = new Bundle();
        try {
            switch (method) {
                case "get_game":
                    describe(context, title(arg), extras, result);
                    break;
                case "set_game":
                    String id = title(arg);
                    if (!TitleSettings.set(context, id, extras)) throw new IOException("Could not save this game's settings");
                    describe(context, id, extras, result);
                    break;
                case "enqueue":
                    enqueue(context, title(arg), extras, result);
                    ConsoleBuilder.kick(context);
                    break;
                case "pause": case "resume": case "cancel": case "dismiss": case "build_now":
                    BuildQueue.control(context, method, arg);
                    ConsoleBuilder.kick(context);
                    break;
                case "pause_for_play": {
                    android.app.ActivityManager.MemoryInfo memory = new android.app.ActivityManager.MemoryInfo();
                    context.getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
                    BuildQueue.pauseForPlay(context, PlayPause.freezes(memory.totalMem));
                    ConsoleBuilder.kick(context);
                    break;
                }
                case "resume_after_play":
                    BuildQueue.resumeAfterPlay(context);
                    ConsoleBuilder.kick(context);
                    break;
                case "refresh":
                    CardImportService.request(context);
                    ConsoleBuilder.kick(context);
                    break;
                case "save_backups": {
                    // 3DS save import (2026-12-13): Checkpoint and JKSM backups of this game on the cards
                    List<SaveImport.Backup> found = SaveImport.backups(SaveImport.roots(context), title(arg),
                            extras == null ? "" : extras.getString("name", ""));
                    String[] labels = new String[found.size()], paths = new String[found.size()];
                    for (int i = 0; i < labels.length; i++) {
                        labels[i] = found.get(i).tool + " - " + found.get(i).dir.getName();
                        paths[i] = found.get(i).dir.getAbsolutePath();
                    }
                    result.putStringArray("backup_labels", labels);
                    result.putStringArray("backup_paths", paths);
                    break;
                }
                case "import_save": {
                    String game = title(arg), path = extras == null ? null : extras.getString("path");
                    File folder = GameLibrary.find(context, game);
                    if (folder == null) throw new IOException("This game has no build here yet. Build it first, then import the save.");
                    SaveImport.Backup chosen = null;
                    for (SaveImport.Backup b : SaveImport.backups(SaveImport.roots(context), game,
                            extras.getString("name", ""))) if (b.dir.getAbsolutePath().equals(path)) chosen = b;
                    if (chosen == null) throw new IOException("That backup is not there any more.");
                    SaveImport.importInto(chosen.dir, new File(folder, "data/user/savedata/" + game.toUpperCase(java.util.Locale.ROOT)));
                    break;
                }
                case "failure_report":
                    result.putString("report_text", failureReport(context, BuildQueue.failedJob(context, arg)));
                    break;
                case "export_build":
                    NearbyBuilds.offer(context, title(arg), result);
                    break;
                case "import_build":
                    NearbyBuilds.receive(context, title(arg), extras);
                    break;
                default:
                    throw new IllegalArgumentException("Unknown build request");
            }
            result.putBoolean("ok", true);
        } catch (IOException | RuntimeException failure) {
            result.putBoolean("ok", false);
            result.putString("message", failure.getMessage() == null ? "The request could not be completed." : failure.getMessage());
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
        return result;
    }

    private void requireCaller(boolean allowRemote) {
        String caller = getCallingPackage();
        if (YASABURO.equals(caller)) return;
        if (allowRemote && REMOTE_CONTROL.equals(caller) &&
                getContext().getPackageManager().checkSignatures("android", caller) ==
                        PackageManager.SIGNATURE_MATCH) return;
        throw new SecurityException("This interface is for Yasaburo");
    }

    private static String title(String id) {
        String title = GameLibrary.normalize(id);
        if (title == null) throw new IllegalArgumentException("Expected a 16-digit title ID");
        return title;
    }

    private static void enqueue(Context context, String title, Bundle extras, Bundle result) throws IOException {
        if (!ConsoleBuilder.hasEnoughMemory(context)) throw new IOException(BuildMemory.MESSAGE);
        if (!ConsoleBuilder.available()) throw new IOException("This image does not include the offline compiler");
        java.io.File installed = GameLibrary.find(context, title);
        if (installed != null && GameLibrary.previewOwner(context, installed) == null) {
            throw new IOException("This game is already in your library");
        }
        BuildJob job = BuildInput.read(context, extras == null ? null : extras.getString("source_uri"), title,
                extras == null ? 0 : extras.getInt("measured_minutes"));
        job.overnight = extras != null && extras.getBoolean("overnight");
        job.split = extras != null && extras.getBoolean("split");
        job.availableVolume(context);
        BuildQueue.enqueue(context, job);
        result.putString("job_id", job.jobId);
    }

    private static void describe(Context context, String id, Bundle extras, Bundle result) {
        int estimate = BuildTiming.minutes(context, id, extras == null ? 0 : extras.getLong("rom_size"),
                extras == null ? 0 : extras.getInt("measured_minutes"));
        ConsoleBuilder.Battery battery = ConsoleBuilder.battery(context);
        boolean memory = ConsoleBuilder.hasEnoughMemory(context);
        boolean tools = ConsoleBuilder.available();
        String label = TitleCompatibility.label(context, id);
        // space before the build is queued (owner pick 2026-12-13); the builder checks again as it goes
        long romSize = extras == null ? 0 : extras.getLong("rom_size");
        long need = 0;
        boolean space = true;
        long most = 0;
        try {
            need = BuildJob.required(romSize, false);
            java.util.List<java.io.File> volumes = GameLibrary.volumes(context);
            long[] usable = new long[volumes.size()];
            for (int i = 0; i < usable.length; i++) {
                usable[i] = volumes.get(i).getUsableSpace();
                most = Math.max(most, usable[i]);
            }
            space = romSize <= 0 || BuildJob.fits(need, usable);
        } catch (java.io.IOException | RuntimeException unknown) {
            space = true;
        }
        String notice;
        if (!space) {
            notice = "Not enough free space for this build. It needs about " + BuildJob.gigabytes(need)
                    + " GB, and the most free space on the console or a card is " + BuildJob.gigabytes(most)
                    + " GB. Free up space, then try again.\n\n" + BuildMemory.importHelp();
        } else if (!memory) {
            notice = BuildMemory.MESSAGE;
        } else if (!tools) {
            notice = "This image does not include the offline compiler.\n\n" + BuildMemory.importHelp();
        } else {
            notice = "Building here may take about " + estimate + " minutes.\n\n" +
                    (battery.charging ? "" : battery.low()
                            ? "Battery below 20 percent - the build will wait for the charger.\n\n"
                            : "Charger disconnected - building pauses below 20 percent and continues when plugged in.\n\n") +
                    "A supported phone with at least 4 GB of memory can build much faster with the official Pocket Native app. " +
                    "A PC can build much faster with the Pocket Native kit.\n\n" + BuildMemory.importHelp();
            int keysHelp = context.getResources().getIdentifier("encrypted_card_key_help", "string", context.getPackageName());
            if (keysHelp != 0) notice += "\n\n" + context.getString(keysHelp);
        }
        result.putBoolean("build_allowed", memory && tools && space);
        result.putBoolean("overnight_supported", true);
        result.putBoolean("failure_report_supported", true);
        result.putBoolean("split_supported", true);
        result.putBoolean("nearby_build_supported", true);
        result.putBoolean("partial_build", GameLibrary.previewOwner(context, GameLibrary.find(context, id)) != null);
        result.putString("notice", label + "\n\n" + notice);
        result.putInt("estimate_minutes", estimate);
        result.putBoolean("charging", battery.charging);
        result.putInt("battery_percent", battery.percent);
        result.putString("compatibility", label);
        result.putInt("frame_cap", TitleSettings.cap(context, id));
        result.putInt("default_frame_cap", TitleSettings.defaultCap(id));
        result.putString("screen_layout", TitleSettings.layout(context, id));
    }

    private static String failureReport(Context context, BuildJob job) {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        return "Pocket Native\nTitle ID: " + job.sourceTitle + "\nStage: " + job.stage() +
                "\nError: " + job.message + "\nConsole: " + Build.MANUFACTURER + " " + Build.MODEL +
                "\nAndroid: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")" +
                "\nHardware: " + Build.HARDWARE + "\nRAM: " + (memory.totalMem >> 20) + " MiB" +
                "\n\nBuild log:\n" + job.log;
    }

    @Override public String getType(Uri uri) {
        if (GAMES.equals(uri)) return "vnd.android.cursor.dir/vnd.org.andr36oid.pocketnative.game";
        if (BUILDS.equals(uri)) return "vnd.android.cursor.dir/vnd.org.andr36oid.pocketnative.build";
        throw new IllegalArgumentException("Unknown URI");
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only collections");
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException("Read-only collections");
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("Read-only collections");
    }
}
