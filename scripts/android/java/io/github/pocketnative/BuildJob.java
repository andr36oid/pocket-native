package io.github.pocketnative;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;
import org.json.JSONException;
import org.json.JSONObject;

/** A persisted job and its compiler checkpoint. */
final class BuildJob {
    static final int COPY = 0, GENERATE = 1, COMPILE = 2, PACKAGE = 3, INSTALL = 4, COMPLETE = 5;
    private static final int LOG_LIMIT = 8192;
    final Uri source;
    final String name;
    final String extension;
    final long size;
    final int estimateMinutes;
    final String jobId;
    String sourceTitle;
    volatile File work;
    boolean decrypt = true;
    boolean overnight;
    /** paused because a game is playing (PlayPause); frozen: its processes are stopped in memory */
    boolean playPaused, frozen;
    boolean split, partial;
    int step;
    String status = "queued";
    String message = "";
    String titleId = "";
    String request = "";
    final StringBuilder log = new StringBuilder();
    long updatedAt;
    long elapsedMs, compileMs, doneWeight, totalWeight, generationKib, compileKib, linkKib, packageKib;
    int done, total;

    BuildJob(Uri source, String name, String extension, long size, int estimateMinutes,
             String jobId, String sourceTitle, File work) {
        this.source = source;
        this.name = name;
        this.extension = extension;
        this.size = size;
        this.estimateMinutes = estimateMinutes;
        this.jobId = jobId;
        this.sourceTitle = sourceTitle;
        this.work = work;
    }

    static BuildJob create(Uri uri, String name, String extension, long bytes, String id) {
        return create(uri, name, extension, bytes, id, BuildTiming.minutes(id, bytes));
    }

    /** With an estimate learned on this console (BuildTiming). */
    static BuildJob create(Uri uri, String name, String extension, long bytes, String id, int estimate) {
        return new BuildJob(uri, name, extension, bytes, estimate,
                UUID.randomUUID().toString(), id, null);
    }

    void chooseWork(Context context) throws IOException {
        if (work != null) return;
        work = availableVolume(context);
        work = new File(new File(work, ".console-builds"), jobId);
    }

    File availableVolume(Context context) throws IOException {
        long minimum = requiredBytes();
        for (File volume : GameLibrary.volumes(context)) {
            if (volume.getUsableSpace() >= minimum) return volume;
        }
        throw spaceError(minimum);
    }

    long requiredBytes() throws IOException {
        return required(size, decrypt);
    }

    /** The space a build of this ROM needs: the ROM (twice when it is decrypted) and work space. */
    static long required(long romSize, boolean decrypt) throws IOException {
        long romBytes = Math.max(0, romSize);
        try {
            long copies = Math.multiplyExact(romBytes, decrypt ? 2L : 1L);
            return Math.addExact(copies, Math.max(1L << 30, romBytes / 2));
        } catch (ArithmeticException tooLarge) {
            throw new IOException("The game is too large to build on this console");
        }
    }

    /** Whether a build fits on one of the volumes (their free bytes); no volume known does not block. */
    static boolean fits(long required, long[] usable) {
        if (usable.length == 0) return true;
        for (long u : usable) if (u >= required) return true;
        return false;
    }

    /** "1.3" (GB, one decimal) for the notice. */
    static String gigabytes(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f", bytes / (double) (1L << 30));
    }

    void checkSpace(File volume) throws IOException {
        checkSpace(volume, null);
    }

    void checkSpace(File volume, File publishedRom) throws IOException {
        long remaining = requiredBytes();
        if (publishedRom != null) remaining = Math.max(0, remaining - publishedRom.length());
        if (work != null && work.isDirectory()) {
            try (Stream<Path> paths = Files.walk(work.toPath(), 3)) {
                for (Path path : (Iterable<Path>) paths::iterator) {
                    if (Files.isRegularFile(path)) remaining -= Math.min(Math.max(0, remaining), Files.size(path));
                }
            }
        }
        remaining = Math.max(128L << 20, remaining);
        if (volume.getUsableSpace() < remaining) throw spaceError(remaining);
    }

    static IOException spaceError(long remaining) {
        long unit = 1L << 20;
        long mib = remaining / unit + (remaining % unit == 0 ? 0 : 1);
        return new IOException("Not enough storage space - free at least " + mib + " MiB on the build's storage volume.");
    }

    JSONObject encode() throws JSONException {
        return new JSONObject().put("source", source.toString()).put("name", name)
                .put("extension", extension).put("size", size).put("estimate", estimateMinutes)
                .put("job_id", jobId).put("source_title", sourceTitle).put("request", request)
                .put("work", work == null ? "" : work.getPath()).put("updated_at", updatedAt)
                .put("decrypt", decrypt).put("overnight", overnight).put("log", log.toString())
                .put("split", split).put("partial", partial).put("play_paused", playPaused).put("frozen", frozen)
                .put("step", step).put("status", status).put("message", message).put("titleId", titleId)
                .put("elapsed", elapsedMs).put("compileMs", compileMs).put("doneWeight", doneWeight)
                .put("totalWeight", totalWeight).put("done", done).put("total", total)
                .put("generationKib", generationKib).put("compileKib", compileKib)
                .put("linkKib", linkKib).put("packageKib", packageKib);
    }

    static BuildJob decode(JSONObject data) throws JSONException {
        String path = data.optString("work");
        File work = path.isEmpty() ? null : new File(path);
        BuildJob job = new BuildJob(Uri.parse(data.getString("source")), data.getString("name"),
                data.getString("extension"), data.getLong("size"), data.getInt("estimate"),
                data.optString("job_id", work == null ? "" : work.getName()),
                data.optString("source_title"), work);
        job.step = data.getInt("step");
        job.status = data.getString("status");
        job.message = data.optString("message");
        job.titleId = data.optString("titleId");
        job.request = data.optString("request");
        job.updatedAt = data.optLong("updated_at");
        job.decrypt = data.optBoolean("decrypt", true);
        job.overnight = data.optBoolean("overnight");
        job.split = data.optBoolean("split");
        job.partial = data.optBoolean("partial");
        job.playPaused = data.optBoolean("play_paused");
        job.frozen = data.optBoolean("frozen");
        job.appendLog(data.optString("log"));
        job.elapsedMs = data.optLong("elapsed");
        job.compileMs = data.optLong("compileMs");
        job.doneWeight = data.optLong("doneWeight");
        job.totalWeight = data.optLong("totalWeight");
        job.generationKib = data.optLong("generationKib");
        job.compileKib = data.optLong("compileKib");
        job.linkKib = data.optLong("linkKib");
        job.packageKib = data.optLong("packageKib");
        job.done = data.optInt("done");
        job.total = data.optInt("total");
        return job;
    }

    File volume(Context context) throws IOException {
        File parent = work.getCanonicalFile().getParentFile();
        for (File volume : GameLibrary.volumes(context)) {
            if (new File(volume, ".console-builds").getCanonicalFile().equals(parent)) return volume;
        }
        throw new IOException("Put the build's storage card back in and resume");
    }

    boolean storageReady(Context context) {
        if (work != null) {
            try {
                volume(context);
            } catch (IOException unavailable) {
                return false;
            }
        }
        if (partial && GameLibrary.previewFolder(context, sourceTitle, jobId) == null &&
                (step != INSTALL || GameLibrary.find(context, sourceTitle) == null)) return false;
        return step != COPY || romAvailable() || !BuildInput.sourceCardMissing(source);
    }

    private boolean romAvailable() {
        return work != null && rom().isFile();
    }

    File pauseFile() { return new File(work, "pause"); }
    /** What the build works on: a .3dsx is made a cartridge first (3dsrecomp homebrew). */
    File rom() { return new File(work, "source" + (".3dsx".equals(extension) ? ".3ds" : extension)); }
    /** Where the original game is copied to. */
    File copied() { return new File(work, "source" + extension); }

    void appendLog(String text) {
        int from = Math.max(0, text.length() - LOG_LIMIT);
        log.append(text, from, text.length());
        int excess = log.length() - LOG_LIMIT;
        if (excess > 0) log.delete(0, excess);
    }

    String state() {
        switch (request) {
            case "pause": case "play": case "battery": case "overnight": case "thermal": return "pausing";
            case "cancel": return "cancelling";
            default: return status;
        }
    }

    String stage() {
        switch (step) {
            case COPY: return "copy";
            case GENERATE: return "generate";
            case COMPILE: return done == total && total > 0 ? "link" : "compile";
            case PACKAGE: return "package";
            case INSTALL: return "install";
            default: return "done";
        }
    }

    String phase() {
        switch (stage()) {
            case "copy": return "Copying game";
            case "generate": return "Generating code";
            case "compile": return "Compiling code";
            case "link": return "Linking game";
            case "package": return "Finishing files";
            case "install": return "Adding to library";
            default: return "Ready to play";
        }
    }

    long remainingSeconds() {
        if (step > COMPILE || BuildQueuePolicy.terminal(status)) return -1;
        long workTime = totalWeight > 0 && doneWeight > totalWeight / 20 ? compileMs : elapsedMs;
        return (BuildTiming.remaining(estimateMinutes * 60_000L, workTime, doneWeight, totalWeight) + 999) / 1000;
    }
}
