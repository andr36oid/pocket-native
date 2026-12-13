package io.github.pocketnative;

import android.app.IntentService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Imports user-supplied builds on a worker and keeps the original copies on the card. */
public final class CardImportService extends IntentService {
    private static final String CHANNEL = "card-import";

    public CardImportService() {
        super("Pocket Native card import");
    }

    static void request(Context context) {
        try {
            context.startForegroundService(new Intent(context, CardImportService.class));
        } catch (IllegalStateException | SecurityException deferred) {
            Log.i("PocketNative", "Card scan deferred", deferred);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Card imports", NotificationManager.IMPORTANCE_LOW));
        startForeground(4, new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Pocket Native").setContentText("Checking the games card")
                .setOnlyAlertOnce(true).build());
        return super.onStartCommand(intent, flags, startId);
    }

    @Override protected void onHandleIntent(Intent intent) {
        try {
            BuildQueue.cleanFinished(this);
        } catch (IOException failure) {
            Log.w("PocketNative", "Could not clean a finished build", failure);
        }
        StorageManager storage = getSystemService(StorageManager.class);
        for (File appFiles : GameLibrary.volumes(this)) {
            StorageVolume volume = storage.getStorageVolume(appFiles);
            List<File> roots = new ArrayList<>();
            if (volume != null && volume.isRemovable() && volume.getDirectory() != null) {
                roots.add(new File(volume.getDirectory(), "Pocket Native"));
            }
            roots.add(new File(appFiles, "Pocket Native"));
            for (File root : roots) {
                scan(new File(root, "pocket-native/games"), appFiles);
                scan(new File(root, "games"), appFiles);
            }
        }
        getContentResolver().notifyChange(GamesProvider.GAMES, null);
    }

    void scan(File source, File appFiles) {
        File[] folders = source.listFiles(File::isDirectory);
        if (folders == null) return;
        for (File folder : folders) {
            try {
                importBuild(this, folder, appFiles);
            } catch (IOException | SecurityException failure) {
                Log.w("PocketNative", "A card build could not be imported", failure);
            }
        }
    }

    static File sourceRom(File folder) {
        if (Files.isSymbolicLink(folder.toPath())) return null;
        for (String name : new String[] {"game.3ds", "game.cci", "game.cia"}) {
            File rom = new File(folder, name);
            if (!Files.isSymbolicLink(rom.toPath()) && rom.isFile()) return rom;
        }
        return null;
    }

    static synchronized boolean importBuild(Context context, File source, File appFiles) throws IOException {
        File rom = sourceRom(source);
        File library = new File(source, "title.so");
        if (rom == null || Files.isSymbolicLink(library.toPath()) || !library.isFile()) return false;
        Uri original = Uri.fromFile(rom);
        String extension = rom.getName().substring("game".length());
        String title = BuildInput.title(context, original, extension);
        if (GameLibrary.find(context, title) != null) return false;
        GameLibrary.checkCode(library);
        if (appFiles.getUsableSpace() < rom.length() + library.length()) {
            Log.w("PocketNative", "Not enough space to import " + title);
            return false;
        }

        File games = new File(appFiles, "games");
        File incoming = new File(games, ".card-import-" + title);
        if (Files.isSymbolicLink(incoming.toPath())) throw new IOException("Card import staging is a link");
        Launcher.clearImport(incoming);
        Files.createDirectories(incoming.toPath());
        try {
            for (String name : Launcher.buildFiles(source)) {
                File from = "game.3ds".equals(name) ? rom : new File(source, name);
                if (Files.isSymbolicLink(from.toPath()) || !from.isFile()) continue;
                File to = new File(incoming, name);
                Files.createDirectories(to.getParentFile().toPath());
                long length = from.length();
                if (from.equals(rom) && BuildInput.encrypted(context, original, extension)) {
                    ConsoleBuilder.decryptCardImport(context, rom, to, appFiles);
                    if (from.length() != length) throw new IOException("The original game changed during decryption");
                } else {
                    Files.copy(from.toPath(), to.toPath());
                    if (to.length() != length || from.length() != length) {
                        throw new IOException("The copy of " + name + " is incomplete");
                    }
                }
            }
            if (!title.equals(GameLibrary.titleId(new File(incoming, "game.3ds")))) {
                throw new IOException("The original game's title ID changed");
            }
            boolean added = Launcher.settle(context, incoming, games);
            if (added) context.getContentResolver().notifyChange(GamesProvider.GAMES, null);
            return added;
        } finally {
            Launcher.clearImport(incoming);
        }
    }
}
