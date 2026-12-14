package io.github.pocketnative;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class ConsoleBuilder extends Service {
    private static final String CHANNEL = "console-build";
    private static final int NOTICE = 3;
    private static final String TOOLS = "/system/bin/pocket-native";
    private static volatile BuildJob active;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tryQueue = this::runNext;
    private PowerManager power;
    private PowerManager.WakeLock wake;
    private long started, carried, lastNotice;
    private long coolUntil;
    private volatile boolean cooling;
    private int lastStartId;
    private boolean waitingConditions;
    private boolean thermalListenerRegistered;

    static boolean running() { return active != null; }

    static BuildJob current() { return active; }

    /** Freezes the build where it is (owner ruling 2026-12-14, 2 GB consoles): every process under this
     *  app's own, which are the build's only, stopped parent first so none starts another. */
    static final PlayPause.Freezer FREEZER = new PlayPause.Freezer() {
        @Override public boolean freeze(String jobId) {
            if (!active(jobId)) return false;
            List<Integer> tree = buildProcesses();
            for (int pid : tree) android.os.Process.sendSignal(pid, 19);
            return !tree.isEmpty();
        }
        @Override public void thaw(String jobId) {
            for (int pid : buildProcesses()) android.os.Process.sendSignal(pid, 18);
        }
    };

    private static List<Integer> buildProcesses() {
        java.util.Map<Integer, Integer> parents = new java.util.HashMap<>();
        File[] all = new File("/proc").listFiles();
        if (all != null) for (File dir : all) {
            String name = dir.getName();
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            try {
                String stat = new String(Files.readAllBytes(new File(dir, "stat").toPath()), StandardCharsets.UTF_8);
                parents.put(Integer.parseInt(name), PlayPause.parentOf(stat));
            } catch (IOException | NumberFormatException | SecurityException gone) {
                // the process ended while we looked
            }
        }
        List<Integer> tree = PlayPause.tree(parents, android.os.Process.myPid());
        tree.remove(0);
        return tree;
    }

    static boolean active(String jobId) {
        BuildJob job = active;
        return job != null && jobId.equals(job.jobId);
    }

    static void kick(Context context) {
        try {
            context.startForegroundService(new Intent(context, ConsoleBuilder.class));
        } catch (IllegalStateException | SecurityException deferred) {
            Log.i("PocketNative", "Queue start deferred", deferred);
        }
    }

    static boolean available() {
        return new File(TOOLS, "3dsrecomp").canExecute() &&
                new File(TOOLS, "clang").canExecute() && new File(TOOLS, "ld.lld").canExecute();
    }

    static boolean hasEnoughMemory(Context context) {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        return BuildMemory.sufficient(memory.totalMem);
    }

    static final class Battery {
        final boolean charging;
        final int percent;
        final int temperature;

        Battery(Intent intent) {
            charging = intent != null && intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            int level = intent == null ? -1 : intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent == null ? -1 : intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            percent = level < 0 || scale <= 0 ? -1 : level * 100 / scale;
            temperature = intent == null ? -1 : intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        }

        boolean low() { return BuildQueuePolicy.lowBattery(charging, percent); }
    }

    static Battery battery(Context context) {
        return new Battery(context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
    }

    private String conditionPause(BuildJob job, Battery state) {
        if (job.overnight && !BuildQueuePolicy.overnightReady(state.charging,
                power.isInteractive())) {
            return "overnight";
        }
        if (cooling) return "thermal";
        return state.low() ? "battery" : null;
    }

    private void updateCooling(Battery state, int thermalStatus) {
        long now = SystemClock.elapsedRealtime();
        if (BuildCooling.hot(thermalStatus, state.temperature)) {
            cooling = true;
            coolUntil = now + BuildCooling.RETRY_MS;
        } else if (now >= coolUntil && BuildCooling.cooled(thermalStatus, state.temperature)) {
            cooling = false;
        }
    }

    private void powerChanged(Battery state, int thermalStatus) {
        updateCooling(state, thermalStatus);
        BuildJob job = active;
        if (job == null) {
            holdAwake(false);
            if (waitingConditions) runNext();
            return;
        }
        String pause = conditionPause(job, state);
        holdAwake(state.charging && pause == null);
        try {
            if (pause != null) {
                BuildQueue.requestConditionPause(this, job.jobId, pause);
                signal(job);
            } else if (job.work != null && job.work.isDirectory()) {
                updateCompileSlots(job, state, thermalStatus);
            }
        } catch (IOException failure) {
            Log.w("PocketNative", "Could not update the build after a power change", failure);
        }
    }

    private final PowerManager.OnThermalStatusChangedListener thermalChanges =
            status -> powerChanged(battery(this), status);

    private final BroadcastReceiver powerChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            Battery state = Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())
                    ? new Battery(intent) : battery(context);
            powerChanged(state, power.getCurrentThermalStatus());
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        power = getSystemService(PowerManager.class);
        wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketnative:console-build");
        wake.setReferenceCounted(false);
        try {
            power.addThermalStatusListener(getMainExecutor(), thermalChanges);
            thermalListenerRegistered = true;
        } catch (RuntimeException unavailable) {
            Log.i("PocketNative", "Thermal status listener unavailable", unavailable);
        }
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(powerChanges, filter);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Game builds", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        startForeground(NOTICE, notice(active));
        if (active == null) {
            runNext();
        } else {
            try {
                signal(active);
            } catch (IOException failure) {
                Log.w("PocketNative", "Could not signal the build", failure);
            }
        }
        return START_STICKY;
    }

    private void runNext() {
        main.removeCallbacks(tryQueue);
        waitingConditions = false;
        long startDelay = Launcher.gameStartDelay();
        if (startDelay > 0) {
            main.postDelayed(tryQueue, startDelay);
            return;
        }
        try {
            if (!Launcher.gameBusy(this)) {
                Battery state = battery(this);
                updateCooling(state, power.getCurrentThermalStatus());
                BuildJob job;
                synchronized (BuildQueue.class) {
                    job = BuildQueue.next(this, state.charging, state.percent, cooling);
                    active = job;
                }
                if (job != null) {
                    holdAwake(state.charging);
                    getSystemService(NotificationManager.class).notify(NOTICE, notice(job));
                    new Thread(() -> runBuild(job), "Pocket Native build").start();
                    return;
                }
            }
            BuildJob waiting = BuildQueue.waitingForConditions(this);
            if (waiting != null) {
                waitingConditions = true;
                holdAwake(false);
                getSystemService(NotificationManager.class).notify(NOTICE, notice(waiting));
                if ("waiting_for_cooling".equals(waiting.status)) main.postDelayed(tryQueue, BuildCooling.RETRY_MS);
                return;
            }
            if (BuildQueue.waitingForCharge(this)) ConsoleEvents.whenCharging(this);
        } catch (IOException failure) {
            Log.w("PocketNative", "Could not open the build queue", failure);
        }
        stopIfIdle();
    }

    private void stopIfIdle() {
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void signal(BuildJob job) throws IOException {
        if (job.work != null && job.work.isDirectory() && !BuildQueue.request(this, job.jobId).isEmpty()) {
            job.pauseFile().createNewFile();
        }
    }

    private void checkRequested(BuildJob job) throws IOException {
        if (!BuildQueue.request(this, job.jobId).isEmpty()) throw new IOException("Build interrupted");
    }

    @Override public void onDestroy() {
        main.removeCallbacks(tryQueue);
        unregisterReceiver(powerChanges);
        if (thermalListenerRegistered) power.removeThermalStatusListener(thermalChanges);
        holdAwake(false);
        super.onDestroy();
    }

    private void holdAwake(boolean powered) {
        if (powered && active != null) {
            if (!wake.isHeld()) wake.acquire();
        } else if (wake.isHeld()) {
            wake.release();
        }
    }

    private Notification notice(BuildJob job) {
        Intent view = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setClassName("org.andr36oid.yasaburo", "org.andr36oid.yasaburo.HomeActivity");
        PendingIntent open = PendingIntent.getActivity(this, 0, view, PendingIntent.FLAG_IMMUTABLE);
        int progress = job == null ? 0 : BuildQueuePolicy.percent(job.state(), job.doneWeight, job.totalWeight);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(job == null ? "Pocket Native" : job.name)
                .setContentText(job == null ? "Opening build" :
                        "waiting_for_overnight".equals(job.status) || "waiting_for_cooling".equals(job.status)
                                ? null : job.phase())
                .setProgress(100, progress, progress == 0).setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(open).build();
    }

    private void runBuild(BuildJob job) {
        started = SystemClock.elapsedRealtime();
        carried = job.elapsedMs;
        File volume = null;
        try {
            checkRequested(job);
            if (!hasEnoughMemory(this)) throw new IOException(BuildMemory.MESSAGE);
            if (!available()) throw new IOException("This image does not include the offline compiler");
            String pause = conditionPause(job, battery(this));
            if (pause != null) {
                BuildQueue.requestConditionPause(this, job.jobId, pause);
                checkRequested(job);
            }
            job.chooseWork(this);
            volume = job.volume(this);
            job.checkSpace(volume, job.partial ? previewRom(job) : null);
            job.status = "building";
            job.message = "";
            save(job);
            Files.createDirectories(job.work.toPath());
            Files.deleteIfExists(job.pauseFile().toPath());
            checkRequested(job);
            if (job.step == BuildJob.COPY) {
                copyGame(job);
                advance(job, BuildJob.GENERATE);
            }
            if (job.step == BuildJob.GENERATE) {
                job.checkSpace(volume, job.partial ? previewRom(job) : null);
                if (job.split && !job.partial) buildPreview(job, volume);
                if (job.step == BuildJob.GENERATE) {
                    if (!new File(job.work, "prepared.txt").isFile()) {
                        prepare(job, volume, job.partial ? previewRom(job) : job.rom(), job.work, false);
                    }
                    advance(job, BuildJob.COMPILE);
                }
            }
            if (job.step == BuildJob.COMPILE) {
                job.checkSpace(volume, job.partial ? previewRom(job) : null);
                updateCompileSlots(job, battery(this), power.getCurrentThermalStatus());
                command(job, Arrays.asList("console-compile", job.work.getPath()));
                advance(job, BuildJob.PACKAGE);
            }
            if (job.step == BuildJob.PACKAGE) {
                if (!job.partial) command(job, Arrays.asList("console-finish", job.work.getPath()));
                advance(job, BuildJob.INSTALL);
            }
            if (job.step == BuildJob.INSTALL) {
                synchronized (BuildQueue.class) {
                    checkRequested(job);
                    if (job.partial) {
                        File folder = previewRom(job).getParentFile();
                        File built = new File(new File(job.work, "recomp"), job.sourceTitle + ".so");
                        Launcher.completePreview(this, folder, built, job.jobId);
                        job.partial = false;
                    } else {
                        File existing = GameLibrary.find(this, job.titleId);
                        if ((existing == null || GameLibrary.previewOwner(this, existing) != null) &&
                                !Launcher.settle(this, new File(job.work, "output"), new File(volume, "games")) &&
                                GameLibrary.find(this, job.titleId) == null) {
                            throw new IOException("Could not add the built game to the library");
                        }
                    }
                    getContentResolver().notifyChange(GamesProvider.GAMES, null);
                    job.step = BuildJob.COMPLETE;
                    job.status = "complete";
                    job.message = "Ready to play.";
                    cleanJob(this, job);
                    job.elapsedMs = carried + SystemClock.elapsedRealtime() - started;
                    BuildQueue.checkpoint(this, job, true);
                    BuildInput.release(this, job.source);
                    try {
                        // kept apart from the queue, which forgets a job once Yasaburo dismisses it (2026-12-14)
                        BuildTiming.remember(BuildTiming.historyFile(this), new BuildTiming.Done(job.sourceTitle,
                                job.size, Math.round(job.elapsedMs / 60000.0)));
                    } catch (IOException notKept) {
                        Log.w("PocketNative", "Could not keep the build time", notKept);
                    }
                }
            }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            if (!stopJob(job, failure)) {
                main.post(() -> {
                    active = null;
                    stopIfIdle();
                });
                return;
            }
        }
        main.post(() -> {
            active = null;
            runNext();
        });
    }

    private boolean stopJob(BuildJob job, Exception problem) {
        synchronized (BuildQueue.class) {
            try {
                String request = BuildQueue.request(this, job.jobId);
                switch (request) {
                    case "pause": case "play": case "battery": case "overnight": case "thermal":
                        job.status = BuildQueue.pauseState(request);
                        job.message = "play".equals(request) ? PlayPause.MESSAGE : BuildQueue.pauseMessage(job.status);
                        if ("play".equals(request)) job.playPaused = true;
                        break;
                    case "cancel":
                        job.status = "cancelled";
                        job.message = "Build cancelled.";
                        cleanJob(this, job);
                        break;
                    default:
                        if (!job.storageReady(this)) {
                            job.status = "waiting_for_storage";
                            job.message = BuildQueue.pauseMessage(job.status);
                        } else {
                            job.status = "failed";
                            String detail = problem.getMessage();
                            job.message = isOutOfSpace(detail) ? BuildJob.spaceError(128L << 20).getMessage()
                                    : detail == null ? "The build stopped." : detail;
                        }
                }
                job.elapsedMs = carried + SystemClock.elapsedRealtime() - started;
                BuildQueue.checkpoint(this, job, true);
                if ("cancelled".equals(job.status)) BuildInput.release(this, job.source);
                Log.i("PocketNative", job.name + " - " + job.status + " - " + job.message);
                return true;
            } catch (IOException lost) {
                Log.w("PocketNative", "Could not save the build status", lost);
                return false;
            }
        }
    }

    private void advance(BuildJob job, int step) throws IOException {
        checkRequested(job);
        job.step = step;
        save(job);
    }

    private File previewRom(BuildJob job) throws IOException {
        File folder = GameLibrary.previewFolder(this, job.sourceTitle, job.jobId);
        if (folder == null && job.step == BuildJob.INSTALL) folder = GameLibrary.find(this, job.sourceTitle);
        if (folder == null) throw new IOException("Put the build's storage card back in and resume");
        return new File(folder, "game.3ds");
    }

    private void prepare(BuildJob job, File volume, File rom, File work, boolean preview)
            throws IOException, InterruptedException {
        Launcher.unpackProfiles(this);
        String verb = preview ? "console-preview-prepare" : "console-prepare";
        List<String> args = new ArrayList<>(Arrays.asList(verb, rom.getPath(), work.getPath(),
                "--kit", new File(getFilesDir(), "titles").getPath()));
        if (job.decrypt) BuildInput.addKeyArgs(args, this, job.source, volume);
        command(job, args, preview);
    }

    static void decryptCardImport(Context context, File input, File output, File volume) throws IOException {
        List<String> args = new ArrayList<>(Arrays.asList(TOOLS + "/3dsrecomp", "decrypt",
                input.getPath(), output.getPath()));
        BuildInput.addKeyArgs(args, context, Uri.fromFile(input), volume);
        Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            String reason = "Card decryption failed";
            for (String line; (line = lines.readLine()) != null;) {
                if (!line.isEmpty()) reason = line;
            }
            if (child.waitFor() != 0) throw new IOException(reason);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private void buildPreview(BuildJob job, File volume) throws IOException, InterruptedException {
        File existing = GameLibrary.find(this, job.sourceTitle);
        if (existing != null) {
            String owner = GameLibrary.previewOwner(this, existing);
            if (owner == null) {
                job.titleId = job.sourceTitle;
                advance(job, BuildJob.INSTALL);
            } else if (job.jobId.equals(owner)) {
                job.partial = true;
                save(job);
            }
            return;
        }
        File preview = new File(job.work, "preview");
        Files.createDirectories(preview.toPath());
        if (!new File(preview, "prepared.txt").isFile()) prepare(job, volume, job.rom(), preview, true);
        command(job, Arrays.asList("console-compile", preview.getPath()), true);
        command(job, Arrays.asList("console-preview-finish", preview.getPath()), true);
        synchronized (BuildQueue.class) {
            checkRequested(job);
            if (!job.sourceTitle.equals(job.titleId)) throw new IOException("The selected game's title ID changed");
            if (Launcher.settle(this, new File(preview, "output"), new File(volume, "games"), job.jobId)) {
                job.partial = true;
                save(job);
                getContentResolver().notifyChange(GamesProvider.GAMES, null);
            } else {
                advance(job, BuildJob.INSTALL);
            }
        }
    }

    private void updateCompileSlots(BuildJob job, Battery state, int thermalStatus) throws IOException {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        getSystemService(ActivityManager.class).getMemoryInfo(memory);
        int slots = BuildCooling.slots(thermalStatus, state.temperature, memory.totalMem, memory.availMem);
        synchronized (job) {
            if (job.work != null && job.work.isDirectory()) {
                Files.write(new File(job.work, "compile-slots").toPath(),
                        Integer.toString(slots).getBytes(StandardCharsets.US_ASCII));
            }
        }
    }

    private void copyGame(BuildJob job) throws IOException, InterruptedException {
        if (job.rom().isFile()) return;
        File part = new File(job.work, "source.part");
        try (InputStream input = getContentResolver().openInputStream(job.source);
                FileOutputStream output = new FileOutputStream(part)) {
            if (input == null) throw new IOException("Could not open the original game");
            byte[] buffer = new byte[1024 * 1024];
            long copied = 0, shown = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (job.pauseFile().exists()) throw new IOException("Build paused");
                output.write(buffer, 0, count);
                copied += count;
                if (copied - shown >= 16L * 1024 * 1024) {
                    shown = copied;
                    save(job);
                }
            }
            if (copied == 0 || (job.size > 0 && copied != job.size)) {
                throw new IOException("The copy is incomplete. Check the original game");
            }
            output.getFD().sync();
        }
        String title = BuildInput.title(this, Uri.fromFile(part), job.extension);
        if (!job.sourceTitle.isEmpty() && !job.sourceTitle.equals(title)) {
            throw new IOException("The selected game's title ID changed");
        }
        job.sourceTitle = title;
        if (!job.rom().equals(job.copied())) {
            // a .3dsx: made a cartridge here, which the build and the game list take like any game
            Files.move(part.toPath(), job.copied().toPath(), StandardCopyOption.REPLACE_EXISTING);
            File cartridge = new File(job.work, "source.3ds.part");
            command(job, Arrays.asList("homebrew", job.copied().getPath(), cartridge.getPath()));
            Files.move(cartridge.toPath(), job.rom().toPath());
            Files.deleteIfExists(job.copied().toPath());
            return;
        }
        Files.move(part.toPath(), job.rom().toPath());
    }

    private void command(BuildJob job, List<String> args) throws IOException, InterruptedException {
        command(job, args, false);
    }

    private void command(BuildJob job, List<String> args, boolean preview) throws IOException, InterruptedException {
        checkRequested(job);
        job.appendLog("\n[" + args.get(0) + "]\n");
        List<String> command = new ArrayList<>();
        command.add(TOOLS + "/3dsrecomp");
        command.addAll(args);
        ProcessBuilder process = new ProcessBuilder(command).directory(job.work).redirectErrorStream(true);
        Map<String, String> environment = process.environment();
        // Android's linker does not resolve the private sibling libraries
        // through RUNPATH on the console image.
        environment.put("LD_LIBRARY_PATH", TOOLS + "/lib");
        environment.put("CC", TOOLS + "/clang");
        environment.put("RECOMP_LD", TOOLS + "/ld.lld");
        environment.put("RECOMP_TARGET", "aarch64-linux-android30");
        environment.put("RECOMP_CFLAGS", "-ffreestanding -fintegrated-cc1 -DRECOMP_FASTMEM -resource-dir " + TOOLS + "/resource");
        environment.put("RECOMP_A64", "1");
        environment.put("RECOMP_JOBS", "1");
        environment.put("POCKET_NATIVE_BUILD_CACHE", new File(getCacheDir(), "compiled-code").getPath());
        environment.put("POCKET_NATIVE_BUILD_PAUSE", job.pauseFile().getPath());
        environment.put("RAYON_NUM_THREADS", "1");
        environment.put("TMPDIR", job.work.getPath());
        Process child = process.start();
        String failure = "The build stopped. Completed files were kept for retry";
        boolean noSpace = false;
        try (BufferedReader output = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = output.readLine()) != null) {
                if (!line.startsWith("PROGRESS\t") && !line.startsWith("METRIC\t")) {
                    if (job.work != null) line = line.replace(job.work.getPath(), ".");
                    job.appendLog(line + "\n");
                }
                if (line.startsWith("ERROR\t")) failure = line.substring(6);
                noSpace |= isOutOfSpace(line);
                if (!preview || !line.startsWith("PROGRESS\t")) consume(job, line);
            }
            if (child.waitFor() != 0) throw new IOException(noSpace ? "No space left on device" : failure);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static boolean isOutOfSpace(String text) {
        return text != null && (text.contains("ENOSPC") ||
                text.toLowerCase(java.util.Locale.ROOT).contains("no space left on device"));
    }

    private void consume(BuildJob job, String line) throws IOException {
        String[] parts = line.split("\t");
        if (parts.length == 5 && "PROGRESS".equals(parts[0])) {
            job.done = Integer.parseInt(parts[1]);
            job.total = Integer.parseInt(parts[2]);
            job.doneWeight = Long.parseLong(parts[3]);
            job.totalWeight = Long.parseLong(parts[4]);
            save(job);
        } else if (parts.length == 4 && "METRIC".equals(parts[0])) {
            long peak = Long.parseLong(parts[2]);
            switch (parts[1]) {
                case "generate": job.generationKib = peak; break;
                case "object":
                    job.compileKib = Math.max(job.compileKib, peak);
                    job.compileMs += Long.parseLong(parts[3]);
                    break;
                case "compile": job.compileKib = Math.max(job.compileKib, peak); break;
                case "link": job.linkKib = peak; break;
                case "package": job.packageKib = peak; break;
                default: return;
            }
            save(job);
            Log.i("PocketNativeBuild", line);
        } else if (parts.length == 2 && "READY".equals(parts[0])) {
            job.titleId = GameLibrary.normalize(parts[1]);
            if (job.titleId == null) throw new IOException("The completed build has an invalid title ID");
            save(job);
        } else if (!line.isEmpty()) {
            Log.i("PocketNativeBuild", line);
        }
    }

    private void save(BuildJob job) throws IOException {
        long now = SystemClock.elapsedRealtime();
        job.elapsedMs = carried + now - started;
        BuildQueue.checkpoint(this, job, false);
        if (now - lastNotice >= 1000) {
            lastNotice = now;
            getSystemService(NotificationManager.class).notify(NOTICE, notice(job));
        }
    }

    /** Clear individual files in the job's known work directories. */
    static void cleanJob(Context context, BuildJob job) {
        if (job.work == null) return;
        try {
            job.volume(context);
        } catch (IOException unavailable) {
            return;
        }
        // andr36oid 2026-12-14: the whole job folder, nested folders included (a cancel used to leave every file
        // below the first level behind, and then dismiss refused because the work was still there)
        if (deleteWork(job.work)) job.work = null;
    }

    /**
     * Deletes a job's work folder and everything below it. Only a folder directly inside ".console-builds" is
     * ever deleted; links are removed, never followed. True when the folder is gone (or was never there).
     */
    static boolean deleteWork(File work) {
        File parent = work.getAbsoluteFile().getParentFile();
        if (parent == null || !".console-builds".equals(parent.getName())) return false;
        deleteTree(work);
        return !work.exists() && !java.nio.file.Files.isSymbolicLink(work.toPath());
    }

    private static void deleteTree(File file) {
        java.nio.file.Path path = file.toPath();
        if (!java.nio.file.Files.isSymbolicLink(path) && file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }
}
