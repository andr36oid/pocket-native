package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Orders builds and persists all state transitions before publishing them. */
final class BuildQueue {
    private BuildQueue() {}

    private static AtomicFile state(Context context) {
        return new AtomicFile(new File(context.getFilesDir(), "console-queue.json"));
    }

    static synchronized List<BuildJob> read(Context context) throws IOException {
        AtomicFile file = state(context);
        try {
            JSONArray array = new JSONArray(new String(file.readFully(), StandardCharsets.UTF_8));
            List<BuildJob> jobs = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) jobs.add(BuildJob.decode(array.getJSONObject(i)));
            return jobs;
        } catch (FileNotFoundException missing) {
            if (file.getBaseFile().exists()) throw missing;
            return migrate(context);
        } catch (JSONException bad) {
            throw new IOException("The build queue could not be read", bad);
        }
    }

    private static List<BuildJob> migrate(Context context) throws IOException {
        AtomicFile old = new AtomicFile(new File(context.getFilesDir(), "console-build.json"));
        List<BuildJob> jobs = new ArrayList<>();
        byte[] record;
        try {
            record = old.readFully();
        } catch (FileNotFoundException missing) {
            if (!old.getBaseFile().exists()) return jobs;
            throw missing;
        }
        try {
            BuildJob job = BuildJob.decode(new JSONObject(new String(record, StandardCharsets.UTF_8)));
            job.sourceTitle = job.titleId;
            if (job.sourceTitle.isEmpty()) {
                try {
                    job.sourceTitle = BuildInput.title(context, job.rom().isFile()
                            ? android.net.Uri.fromFile(job.rom()) : job.source, job.extension);
                } catch (IOException | SecurityException unavailable) {
                    // The job can still recover its title after its source storage is back.
                }
            }
            try {
                job.decrypt = BuildInput.encrypted(context, job.rom().isFile()
                        ? Uri.fromFile(job.rom()) : job.source, job.extension);
            } catch (IOException | SecurityException unavailable) {
                // Use the conservative space budget until the source can be read.
            }
            switch (job.status) {
                case "Complete": job.status = "complete"; job.work = null; break;
                case "Paused": job.status = "paused"; break;
                case "Stopped": job.status = "failed"; break;
                default: job.status = "queued";
            }
            job.updatedAt = System.currentTimeMillis();
            jobs.add(job);
            write(context, jobs);
            old.delete();
            return jobs;
        } catch (JSONException bad) {
            throw new IOException("The previous build checkpoint could not be read", bad);
        }
    }

    private static void write(Context context, List<BuildJob> jobs) throws IOException {
        AtomicFile file = state(context);
        FileOutputStream stream = file.startWrite();
        try {
            JSONArray array = new JSONArray();
            for (BuildJob job : jobs) array.put(job.encode());
            stream.write(array.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException | JSONException failure) {
            file.failWrite(stream);
            throw new IOException("Could not save the build queue", failure);
        }
    }

    private static void publish(Context context, List<BuildJob> jobs) throws IOException {
        write(context, jobs);
        context.getContentResolver().notifyChange(GamesProvider.BUILDS, null);
    }

    static synchronized void enqueue(Context context, BuildJob job) throws IOException {
        List<BuildJob> jobs = read(context);
        for (BuildJob other : jobs) {
            if (other.sourceTitle.equals(job.sourceTitle)) {
                if (!BuildQueuePolicy.terminal(other.status)) throw new IOException("This game already has a build in the queue");
                if (other.work != null || "failed".equals(other.status)) {
                    throw new IOException("Resume or cancel this game's existing build first");
                }
            } else if (other.source.equals(job.source) && !"complete".equals(other.status) && !"cancelled".equals(other.status)) {
                throw new IOException("This file is already used by another build in the queue");
            }
        }
        context.getContentResolver().takePersistableUriPermission(job.source, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            List<BuildJob> replaced = new ArrayList<>();
            for (BuildJob other : jobs) if (other.sourceTitle.equals(job.sourceTitle)) replaced.add(other);
            jobs.removeAll(replaced);
            job.updatedAt = System.currentTimeMillis();
            jobs.add(job);
            publish(context, jobs);
            for (BuildJob other : replaced) releaseUnused(context, jobs, other.source);
        } catch (IOException error) {
            BuildInput.release(context, job.source);
            throw error;
        }
    }

    private static BuildJob find(List<BuildJob> jobs, String id) throws IOException {
        for (BuildJob job : jobs) if (job.jobId.equals(id)) return job;
        throw new IOException("This build is no longer in the queue");
    }

    static synchronized BuildJob next(Context context, boolean charging, int percent) throws IOException {
        return next(context, charging, percent, false);
    }

    static synchronized BuildJob next(Context context, boolean charging, int percent, boolean cooling) throws IOException {
        List<BuildJob> jobs = read(context);
        List<String> states = new ArrayList<>();
        boolean overnight = BuildQueuePolicy.overnightReady(charging,
                context.getSystemService(PowerManager.class).isInteractive());
        boolean changed = false;
        for (BuildJob job : jobs) {
            String paused = pauseState(job.request);
            if (paused != null) {
                job.status = paused;
                job.message = pauseMessage(job.status);
                job.request = "";
                job.updatedAt = System.currentTimeMillis();
                changed = true;
            }
            states.add(job.state());
        }
        for (int i = 0; i < jobs.size(); i++) {
            BuildJob job = jobs.get(i);
            if (BuildQueuePolicy.terminal(job.status)) continue;
            if ("paused".equals(job.status) || "cancel".equals(job.request)) break;
            String waiting = !job.storageReady(context) ? "waiting_for_storage" :
                    job.overnight && !overnight ? "waiting_for_overnight" :
                    cooling ? "waiting_for_cooling" : null;
            if (waiting == null && ("waiting_for_storage".equals(job.status) ||
                    "waiting_for_overnight".equals(job.status) ||
                    "waiting_for_cooling".equals(job.status))) waiting = "queued";
            if (waiting != null && !waiting.equals(job.status)) {
                job.status = waiting;
                job.message = pauseMessage(job.status);
                job.updatedAt = System.currentTimeMillis();
                changed = true;
            }
            states.set(i, job.state());
            break;
        }
        int index = BuildQueuePolicy.next(states, charging, percent);
        if (index < 0 && BuildQueuePolicy.lowBattery(charging, percent)) {
            for (BuildJob job : jobs) {
                if (BuildQueuePolicy.terminal(job.status)) continue;
                if ("queued".equals(job.status) || "building".equals(job.status)) {
                    job.status = "waiting_for_charge";
                    job.message = pauseMessage(job.status);
                    job.updatedAt = System.currentTimeMillis();
                    changed = true;
                }
                break;
            }
        }
        if (changed) publish(context, jobs);
        return index < 0 ? null : jobs.get(index);
    }

    static String pauseMessage(String state) {
        if ("waiting_for_overnight".equals(state) || "waiting_for_cooling".equals(state) ||
                "queued".equals(state)) return "";
        if ("waiting_for_storage".equals(state)) return "Put the games card back in to continue the build.";
        return "waiting_for_charge".equals(state) ? "Battery below 20 percent - plug in to continue."
                : "Completed files are saved.";
    }

    static String pauseState(String request) {
        switch (request) {
            case "pause": case "play": return "paused";
            case "battery": return "waiting_for_charge";
            case "overnight": return "waiting_for_overnight";
            case "thermal": return "waiting_for_cooling";
            default: return null;
        }
    }

    static synchronized BuildJob waitingForConditions(Context context) throws IOException {
        for (BuildJob job : read(context)) {
            if (!BuildQueuePolicy.terminal(job.status)) {
                return "waiting_for_overnight".equals(job.status) || "waiting_for_cooling".equals(job.status) ? job : null;
            }
        }
        return null;
    }

    static synchronized boolean waitingForCharge(Context context) throws IOException {
        for (BuildJob job : read(context)) {
            if (!BuildQueuePolicy.terminal(job.status)) return "waiting_for_charge".equals(job.status);
        }
        return false;
    }

    static synchronized void control(Context context, String method, String id) throws IOException {
        List<BuildJob> jobs = read(context);
        BuildJob job = find(jobs, id);
        switch (method) {
            case "pause":
                PlayPause.beforeCancel(job, ConsoleBuilder.FREEZER);
                job.playPaused = false;
                if (BuildQueuePolicy.terminal(job.status) || "cancel".equals(job.request)) {
                    throw new IOException("This build cannot be paused");
                }
                if (ConsoleBuilder.active(job.jobId)) job.request = "pause";
                else {
                    job.status = "paused";
                    job.message = pauseMessage(job.status);
                    job.request = "";
                }
                break;
            case "resume":
                job.playPaused = false;
                if (job.frozen) {
                    PlayPause.beforeCancel(job, ConsoleBuilder.FREEZER);
                    job.status = "building";
                    job.message = "";
                    break;
                }
                if (!"paused".equals(job.status) && !"failed".equals(job.status)) {
                    throw new IOException("This build cannot be resumed");
                }
                job.status = "queued";
                job.message = "";
                job.request = "";
                break;
            case "build_now":
                if (!job.overnight || !"waiting_for_overnight".equals(job.state())) throw new IOException();
                job.overnight = false;
                job.status = "queued";
                job.message = "";
                break;
            case "cancel":
                if ("complete".equals(job.status)) throw new IOException("This build is already complete");
                PlayPause.beforeCancel(job, ConsoleBuilder.FREEZER);
                job.playPaused = false;
                job.request = "cancel";
                if (!ConsoleBuilder.active(job.jobId) || BuildQueuePolicy.terminal(job.status)) {
                    job.status = "cancelled";
                    job.request = "";
                    job.message = "Build cancelled.";
                    ConsoleBuilder.cleanJob(context, job);
                }
                break;
            case "dismiss":
                if (!BuildQueuePolicy.terminal(job.status) || job.work != null) {
                    throw new IOException("Cancel this build and remove its saved work before dismissing it");
                }
                jobs.remove(job);
                break;
            default:
                throw new IllegalArgumentException("Unknown build control");
        }
        job.updatedAt = System.currentTimeMillis();
        publish(context, jobs);
        if ("dismiss".equals(method) || "cancelled".equals(job.status)) releaseUnused(context, jobs, job.source);
    }

    /** A game starts from the launcher: the builds pause while it plays (PlayPause). */
    static synchronized void pauseForPlay(Context context, boolean freeze) throws IOException {
        List<BuildJob> jobs = read(context);
        BuildJob running = ConsoleBuilder.current();
        if (PlayPause.pause(jobs, running == null ? null : running.jobId, freeze, ConsoleBuilder.FREEZER)) publish(context, jobs);
    }

    /** Back at Home: only the builds paused for play go on. */
    static synchronized void resumeAfterPlay(Context context) throws IOException {
        List<BuildJob> jobs = read(context);
        if (PlayPause.resume(jobs, ConsoleBuilder.FREEZER)) publish(context, jobs);
    }

    private static void releaseUnused(Context context, List<BuildJob> jobs, Uri uri) {
        for (BuildJob job : jobs) {
            if (job.source.equals(uri) && !"complete".equals(job.status) && !"cancelled".equals(job.status)) return;
        }
        BuildInput.release(context, uri);
    }

    static synchronized void requestBatteryPause(Context context, String id) throws IOException {
        requestConditionPause(context, id, "battery");
    }

    static synchronized void requestConditionPause(Context context, String id, String reason) throws IOException {
        List<BuildJob> jobs = read(context);
        BuildJob job = find(jobs, id);
        if (!BuildQueuePolicy.terminal(job.status) && job.request.isEmpty()) {
            job.request = reason;
            job.updatedAt = System.currentTimeMillis();
            publish(context, jobs);
        }
    }

    static synchronized String request(Context context, String id) throws IOException {
        return find(read(context), id).request;
    }

    static synchronized BuildJob failedJob(Context context, String id) throws IOException {
        BuildJob job = find(read(context), id);
        if (!"failed".equals(job.status)) throw new IOException();
        return job;
    }

    static synchronized void checkpoint(Context context, BuildJob job, boolean finishing) throws IOException {
        List<BuildJob> jobs = read(context);
        BuildJob old = find(jobs, job.jobId);
        job.request = finishing ? "" : old.request;
        job.updatedAt = System.currentTimeMillis();
        jobs.set(jobs.indexOf(old), job);
        publish(context, jobs);
    }

    static synchronized void cleanFinished(Context context) throws IOException {
        List<BuildJob> jobs = read(context);
        boolean changed = false;
        for (BuildJob job : jobs) {
            if (job.work != null && ("complete".equals(job.status) || "cancelled".equals(job.status))) {
                ConsoleBuilder.cleanJob(context, job);
                changed |= job.work == null;
            }
        }
        if (changed) write(context, jobs);
    }
}
