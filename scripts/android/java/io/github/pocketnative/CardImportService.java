package io.github.pocketnative;

import android.app.IntentService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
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
    private static final String[] BUILD_FILES = {"game.3ds", "title.so", "icon.png", "name.txt",
            "title.hints", "shaders.txt", "sysdata/shared_font.bin", "sysdata/CFL_Res.dat",
            "sysdata/CFL_Res.placeholder.dat", "vertex/vertex.txt", "data/shaders.txt"};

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
        File games = new File(appFiles, "games");
        for (File folder : folders) {
            try {
                File rom = new File(folder, "game.3ds");
                File library = new File(folder, "title.so");
                if (!rom.isFile() || !library.isFile()) continue;
                String title = GameLibrary.titleId(rom);
                if (GameLibrary.find(this, title) != null) continue;
                GameLibrary.checkCode(library);
                if (appFiles.getUsableSpace() < rom.length() + library.length()) {
                    Log.w("PocketNative", "Not enough space to import " + title);
                    continue;
                }
                publish(folder, games, title);
            } catch (IOException | SecurityException failure) {
                Log.w("PocketNative", "A card build could not be imported", failure);
            }
        }
    }

    private void publish(File source, File games, String title) throws IOException {
        File incoming = new File(games, ".card-import-" + title);
        clear(incoming);
        Files.createDirectories(incoming.toPath());
        try {
            for (String name : BUILD_FILES) {
                File from = new File(source, name);
                if (Files.isSymbolicLink(from.toPath()) || !from.isFile()) continue;
                File to = new File(incoming, name);
                Files.createDirectories(to.getParentFile().toPath());
                Files.copy(from.toPath(), to.toPath());
            }
            if (Launcher.settle(this, incoming, games)) {
                getContentResolver().notifyChange(GamesProvider.GAMES, null);
            }
        } finally {
            clear(incoming);
        }
    }

    private static void clear(File incoming) {
        for (String name : BUILD_FILES) new File(incoming, name).delete();
        for (String name : new String[] {"data", "sysdata", "vertex"}) new File(incoming, name).delete();
        incoming.delete();
    }
}
