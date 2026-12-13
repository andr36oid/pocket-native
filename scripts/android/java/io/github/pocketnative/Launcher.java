package io.github.pocketnative;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.StateListDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pocket Native's launcher: the games added to it, Add game for one the PC kit
 * built (its folder, or a pack file), and Device for how games show.
 * A game plays in Game, in a process of its own.
 *
 * Each game is a folder named after its title id in games/, in the app's
 * folder on a removable card when there is one, else on shared storage:
 * game.3ds, sysdata/ and data/ (saves, its log), with name.txt and icon.png
 * from the game's own banner. Its recompiled code goes in code/ in the app's
 * own storage, read only, where Android lets an app load code from.
 */
public class Launcher extends Activity {
    private static final int GREY = 0xFF3A3A3A;
    private static final int BLUE = 0xFF2F6FE0;
    private static final int ADD_FOLDER = 1;
    private static final int ADD_PACK = 2;
    static final String PLAY_GAME = "org.andr36oid.pocketnative.PLAY";
    static final String TITLE_ID = "title_id";
    private static long gameStartingUntil;

    private final List<File> games = new ArrayList<>();
    private GameList list;
    private TextView empty;
    /** the game list, and the Device page in its place while Device is lit. */
    private View gamesPage;
    private ScrollView devicePage;
    private Button deviceButton;
    private ListView gameView;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!(this instanceof Restart) && !PLAY_GAME.equals(getIntent().getAction())) {
            finish();
            return;
        }
        try {
            unpackProfiles(this);
        } catch (IOException ignored) {
            // Stock settings are available even if profiles cannot be unpacked.
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.addView(button("Add card games", v -> addCardGames()), weight());
        bar.addView(button("Choose files", v -> addGame()), weight());
        deviceButton = button("Device", v -> showDevice(devicePage.getVisibility() != View.VISIBLE));
        bar.addView(deviceButton, weight());
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout body = new FrameLayout(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        gamesPage = page;
        body.addView(page);
        devicePage = new ScrollView(this);
        devicePage.setVisibility(View.GONE);
        body.addView(devicePage);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        empty = new TextView(this);
        empty.setText("Choose a 3DS game in Yasaburo to build it. " + BuildMemory.importHelp());
        empty.setTextColor(0xFFBBBBBB);
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        empty.setPadding(dp(16), dp(24), dp(16), dp(16));
        page.addView(empty);

        ListView view = new ListView(this);
        gameView = view;
        view.setDivider(new ColorDrawable(0xFF202020));
        view.setDividerHeight(1);
        view.setSelector(highlight(Color.TRANSPARENT));
        list = new GameList();
        view.setAdapter(list);
        view.setOnItemClickListener((parent, row, position, id) -> play(games.get(position)));
        view.setOnItemLongClickListener((parent, row, position, id) -> {
            pin(games.get(position));
            return true;
        });
        page.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        openById(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        createCardFolders();
        refresh();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openById(intent);
    }

    void openById(Intent intent) {
        if (!PLAY_GAME.equals(intent.getAction())) {
            finish();
            return;
        }
        setIntent(new Intent());
        File folder = GameLibrary.find(this, intent.getStringExtra(TITLE_ID));
        if (folder == null) {
            Toast.makeText(this, "This game has no Pocket Native build", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        play(folder);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) {
            return super.dispatchKeyEvent(remap(event, KeyEvent.KEYCODE_DPAD_CENTER));
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                onBackPressed();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    static KeyEvent remap(KeyEvent event, int key) {
        return new KeyEvent(event.getDownTime(), event.getEventTime(), event.getAction(), key,
                event.getRepeatCount(), event.getMetaState(), event.getDeviceId(), event.getScanCode(),
                event.getFlags(), event.getSource());
    }

    static AlertDialog padDialog(AlertDialog dialog) {
        dialog.setOnKeyListener((window, key, event) -> {
            if (key == KeyEvent.KEYCODE_BUTTON_A) {
                return dialog.dispatchKeyEvent(remap(event, KeyEvent.KEYCODE_DPAD_CENTER));
            }
            if (key == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    dialog.cancel();
                }
                return true;
            }
            return false;
        });
        return dialog;
    }

    /** a game's shortcut, its icon and name, for the home screen. */
    private ShortcutInfo shortcut(File folder) {
        Bitmap icon = BitmapFactory.decodeFile(new File(folder, "icon.png").getPath());
        Intent intent = new Intent(PLAY_GAME).setClass(this, Launcher.class).putExtra(TITLE_ID, folder.getName());
        ShortcutInfo.Builder builder = new ShortcutInfo.Builder(this, folder.getName()).setShortLabel(name(folder)).setIntent(intent);
        if (icon != null) {
            builder.setIcon(Icon.createWithBitmap(Bitmap.createScaledBitmap(icon, 192, 192, false)));
        }
        return builder.build();
    }

    /** asks the home screen, Cocoon or any other, to put a game on it. */
    private void pin(File folder) {
        ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
        if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()) {
            Toast.makeText(this, "This home screen does not take shortcuts", Toast.LENGTH_LONG).show();
            return;
        }
        shortcuts.requestPinShortcut(shortcut(folder), null);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    /** an equal share of a row, a button's height. */
    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
        params.setMargins(dp(3), 0, dp(3), 0);
        return params;
    }

    /** blue when pressed or picked with a pad, the colour given otherwise. */
    private static StateListDrawable highlight(int normal) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(BLUE));
        states.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(BLUE));
        states.addState(new int[] {android.R.attr.state_selected}, new ColorDrawable(BLUE));
        states.addState(new int[] {}, new ColorDrawable(normal));
        return states;
    }

    private Button button(String label, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        // on one line, the text smaller where the button is narrow
        button.setMaxLines(1);
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setAutoSizeTextTypeUniformWithConfiguration(9, 16, 1, TypedValue.COMPLEX_UNIT_SP);
        button.setBackground(highlight(GREY));
        button.setOnClickListener(action);
        return button;
    }

    // ---- the games

    private void refresh() {
        games.clear();
        games.addAll(GameLibrary.games(this).values());
        games.sort((a, b) -> name(a).compareToIgnoreCase(name(b)));
        empty.setVisibility(games.isEmpty() ? View.VISIBLE : View.GONE);
        list.notifyDataSetChanged();
        if (games.isEmpty() && gameView.hasFocus()) {
            deviceButton.requestFocus();
        }
        // the games as the app's shortcuts too, for launchers that list them
        ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
        if (shortcuts != null) {
            List<ShortcutInfo> each = new ArrayList<>();
            for (File folder : games.subList(0, Math.min(games.size(), shortcuts.getMaxShortcutCountPerActivity()))) {
                each.add(shortcut(folder));
            }
            try {
                shortcuts.setDynamicShortcuts(each);
            } catch (RuntimeException ignored) {
                // over the rate limit, the ones before stay
            }
        }
    }

    /** the game's name: its profile's, or the one its banner gives. */
    private String name(File folder) {
        String id = folder.getName();
        File profile = new File(new File(new File(getFilesDir(), "titles"), id), "profile.toml");
        try {
            for (String line : new String(readAll(profile), StandardCharsets.UTF_8).split("\n")) {
                if (line.startsWith("name = \"") && line.trim().endsWith("\"")) {
                    return line.trim().substring(8, line.trim().length() - 1);
                }
            }
        } catch (IOException ignored) {
        }
        try {
            return new String(readAll(new File(folder, "name.txt")), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return id;
        }
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            long size = file.length();
            if (size > 1 << 20) {
                throw new IOException("File is too large");
            }
            byte[] bytes = new byte[(int) size];
            int at = 0;
            while (at < bytes.length) {
                int read = in.read(bytes, at, bytes.length - at);
                if (read < 0) {
                    break;
                }
                at += read;
            }
            return bytes;
        }
    }

    private final class GameList extends BaseAdapter {
        @Override
        public int getCount() {
            return games.size();
        }

        @Override
        public Object getItem(int position) {
            return games.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View reused, ViewGroup parent) {
            File folder = games.get(position);
            LinearLayout row = new LinearLayout(Launcher.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setMinimumHeight(dp(64));
            ImageView icon = new ImageView(Launcher.this);
            Bitmap bitmap = BitmapFactory.decodeFile(new File(folder, "icon.png").getPath());
            if (bitmap != null) {
                icon.setImageBitmap(bitmap);
            }
            row.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
            TextView text = new TextView(Launcher.this);
            text.setText(name(folder));
            text.setTextColor(Color.WHITE);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            text.setPadding(dp(16), 0, 0, 0);
            row.addView(text);
            return row;
        }
    }

    /**
     * a game: the one held in the background brought back, another started
     * once that one is ended, after asking.
     */
    private void play(File folder) {
        play(folder, false);
    }

    private void play(File folder, boolean restarting) {
        if (!restarting && gameStartDelay() > 0) {
            finish();
            return;
        }
        if (ConsoleBuilder.running()) {
            Toast.makeText(this, "Pause the build in Yasaburo before playing", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (!folder.equals(GameLibrary.find(this, folder.getName()))) {
            Toast.makeText(this, "This game has no Pocket Native build", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        int pid = gameProcess(this);
        String running = null;
        try {
            running = pid == 0 ? null : new String(readAll(new File(getFilesDir(), "playing")), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            // a game process that never said which game, ended below
        }
        if (pid == 0) {
            start(folder, true);
            finish();
        } else if (folder.getAbsolutePath().equals(running)) {
            start(folder, false);
            finish();
        } else {
            String other = running == null ? "Another game" : name(new File(running));
            AlertDialog prompt = padDialog(new AlertDialog.Builder(this)
                    .setMessage(other + " is still running. End it and play " + name(folder) + "? Anything not saved in it is lost.")
                    .setPositiveButton("End it", (dialog, which) -> {
                        android.os.Process.killProcess(pid);
                        playAgain(folder);
                    })
                    .setNegativeButton("Cancel", (dialog, which) -> finish())
                    .show());
            prompt.setOnCancelListener(dialog -> finish());
            prompt.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();
        }
    }

    /** the game process's id, 0 when none runs. */
    static int gameProcess(Context context) {
        String process = context.getPackageName() + ":game";
        List<ActivityManager.RunningAppProcessInfo> running =
                context.getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (running == null) return 0;
        for (ActivityManager.RunningAppProcessInfo info : running) {
            if (process.equals(info.processName)) {
                return info.pid;
            }
        }
        return 0;
    }

    static boolean gameBusy(Context context) {
        return gameStartDelay() > 0 || gameProcess(context) != 0;
    }

    static long gameStartDelay() {
        return Math.max(0, gameStartingUntil - SystemClock.elapsedRealtime());
    }

    static void noteGameStart() {
        // The build service and this activity share a main thread. Cover the
        // gap before Android reports the separate game process.
        gameStartingUntil = SystemClock.elapsedRealtime() + 5_000;
    }

    /**
     * the game in a task of its own on the main display, wherever the
     * launcher was opened, its second screen going on the other one: Cocoon
     * opens apps on the Thor's bottom display. Fresh, any task left from a
     * game before is cleared, else the one held in the background comes back.
     */
    private void start(File folder, boolean fresh) {
        Intent intent = new Intent(this, Game.class);
        intent.putExtra("game", folder.getAbsolutePath());
        intent.putExtra("code", GameLibrary.code(this, folder).getAbsolutePath());
        intent.putExtra("orientation", prefs().getString("orientation", "auto"));
        if (fresh) {
            String title = folder.getName();
            int cap = TitleSettings.cap(this, title);
            if (cap != 0) intent.putExtra("launcher_frame_cap", Integer.toString(cap));
            intent.putExtra("launcher_default_frame_cap", Integer.toString(TitleSettings.defaultCap(title)));
            TitleSettings.putLayoutExtras(this, title, intent);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK |
                (fresh ? Intent.FLAG_ACTIVITY_CLEAR_TASK : Intent.FLAG_ACTIVITY_SINGLE_TOP));
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        if (fresh) noteGameStart();
        startActivity(intent, options.toBundle());
    }

    /**
     * a game started fresh once the game process is gone, for Reset in its
     * menu and for one ended to play another: one started first would go
     * into the old process as it ends.
     */
    void playAgain(File folder) {
        new Thread(() -> {
            for (int tries = 0; tries < 40 && gameProcess(this) != 0; tries++) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
            runOnUiThread(() -> {
                if (gameProcess(this) == 0) play(folder, true);
                else finish();
            });
        }).start();
    }

    // ---- adding a game

    private void createCardFolders() {
        for (File volume : GameLibrary.volumes(this)) {
            new File(volume, "Pocket Native").mkdirs();
            new File(volume, "ROMs").mkdirs();
        }
    }

    private void addCardGames() {
        inBackground("Adding card games", progress -> {
            int count = 0;
            for (File volume : GameLibrary.volumes(this)) {
                for (String root : new String[] {"Pocket Native/pocket-native/games", "Pocket Native/games"}) {
                    File[] folders = new File(volume, root).listFiles();
                    if (folders == null) {
                        continue;
                    }
                    for (File folder : folders) {
                        File rom = CardImportService.sourceRom(folder);
                        if (rom == null || !new File(folder, "title.so").isFile()) continue;
                        progress.at("Adding " + folder.getName(), 0, 0);
                        boolean direct = "game.3ds".equals(rom.getName()) &&
                                !BuildInput.encrypted(this, Uri.fromFile(rom), ".3ds");
                        boolean installed = direct ? settle(this, folder, new File(volume, "games")) :
                                CardImportService.importBuild(this, folder, volume);
                        if (installed) count++;
                    }
                }
            }
            return count == 0 ? "No new games in the card's Pocket Native folder" : added(count);
        });
    }

    private void addGame() {
        padDialog(new AlertDialog.Builder(this)
                .setTitle("Choose built games")
                .setItems(new String[] {"Folder from the PC kit", "Game pack file"}, (dialog, which) -> {
                    Intent pick = new Intent(which == 0 ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
                    if (which == 1) {
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        pick.setType("*/*");
                    }
                    try {
                        startActivityForResult(pick, which == 0 ? ADD_FOLDER : ADD_PACK);
                    } catch (ActivityNotFoundException error) {
                        Toast.makeText(this, "File picker unavailable. Use Add card games.", Toast.LENGTH_LONG).show();
                    }
                })
                .show());
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (request == ADD_FOLDER) {
            inBackground("Adding", progress -> added(importFolder(uri, progress)));
        } else if (request == ADD_PACK) {
            inBackground("Adding", progress -> added(importPack(uri, progress)));
        }
    }

    private interface Progress {
        void at(String what, long done, long total);
    }

    private interface Work {
        /** what to tell the person when it is done. */
        String run(Progress progress) throws IOException;
    }

    private static String added(int count) {
        return count == 0 ? "No new games found. A build needs game.3ds and title.so." : count == 1 ? "Added a game" : "Added " + count + " games";
    }

    /** runs work off the main thread with a progress bar, then says how it went. */
    private void inBackground(String title, Work work) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(16));
        TextView label = new TextView(this);
        label.setText("Copying...");
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        box.addView(label);
        box.addView(bar);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(false).show();
        new Thread(() -> {
            String outcome;
            try {
                outcome = work.run((what, done, total) -> runOnUiThread(() -> {
                    label.setText(what);
                    bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
                }));
            } catch (IOException | SecurityException error) {
                outcome = "That did not work - " + error.getMessage();
            }
            String shown = outcome;
            runOnUiThread(() -> {
                dialog.dismiss();
                Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                refresh();
                getContentResolver().notifyChange(GamesProvider.GAMES, null);
            });
        }).start();
    }

    /** a document in a picked tree: its id, name, kind and size. */
    private static final class Document {
        String id;
        String name;
        boolean folder;
        long size;
    }

    private List<Document> children(Uri tree, String parent) {
        List<Document> found = new ArrayList<>();
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        String[] columns = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor cursor = getContentResolver().query(uri, columns, null, null, null)) {
            while (cursor != null && cursor.moveToNext()) {
                Document document = new Document();
                document.id = cursor.getString(0);
                document.name = cursor.getString(1);
                document.folder = DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2));
                document.size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                found.add(document);
            }
        }
        return found;
    }

    /** every game folder in a picked tree, a few levels down: the kit's whole output works too. */
    private int importFolder(Uri tree, Progress progress) throws IOException {
        List<List<Document>> found = new ArrayList<>();
        findGames(tree, DocumentsContract.getTreeDocumentId(tree), 0, found);
        int count = 0;
        for (List<Document> game : found) {
            Document rom = null, code = null, font = null;
            List<Document> mii = new ArrayList<>();
            for (Document document : game) {
                if ("game.3ds".equals(document.name)) {
                    rom = document;
                } else if ("title.so".equals(document.name)) {
                    code = document;
                } else if ("shared_font.bin".equals(document.name)) {
                    font = document;
                } else if (miiParts(document.name)) {
                    mii.add(document);
                }
            }
            File incoming = incoming();
            try {
                copy(open(tree, rom.id), new File(incoming, "game.3ds"), "game.3ds", rom.size, progress);
                copy(open(tree, code.id), new File(incoming, "title.so"), "title.so", code.size, progress);
                if (font != null) {
                    copy(open(tree, font.id), new File(new File(incoming, "sysdata"), "shared_font.bin"), "system font", font.size, progress);
                }
                for (Document document : game) {
                    if (document.name.matches("vertex/(vertex\\.txt|precache\\.txt|[0-9A-Fa-f]+\\.pica)")) {
                        copy(open(tree, document.id), new File(incoming, document.name), "the game's shader list", document.size, progress);
                    }
                }
                for (Document parts : mii) {
                    copy(open(tree, parts.id), new File(new File(incoming, "sysdata"), parts.name), "Mii parts", parts.size, progress);
                }
                if (settle(this, incoming, incoming.getParentFile())) {
                    count++;
                }
            } finally {
                clearImport(incoming);
            }
        }
        return count;
    }

    private void findGames(Uri tree, String parent, int depth, List<List<Document>> found) {
        List<Document> here = children(tree, parent);
        boolean rom = false, code = false;
        for (Document document : here) {
            rom |= "game.3ds".equals(document.name);
            code |= "title.so".equals(document.name);
        }
        if (rom && code) {
            // the system font is in sysdata beside them, the shaders the
            // kit found in the game in vertex
            List<Document> files = new ArrayList<>(here);
            for (Document document : here) {
                if (document.folder && "sysdata".equals(document.name)) {
                    files.addAll(children(tree, document.id));
                } else if (document.folder && "vertex".equals(document.name)) {
                    for (Document shader : children(tree, document.id)) {
                        shader.name = "vertex/" + shader.name;
                        files.add(shader);
                    }
                }
            }
            found.add(files);
            return;
        }
        if (depth < 4) {
            for (Document document : here) {
                if (document.folder) {
                    findGames(tree, document.id, depth + 1, found);
                }
            }
        }
    }

    private InputStream open(Uri tree, String id) throws IOException {
        InputStream in = getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id));
        if (in == null) {
            throw new IOException("could not open it");
        }
        return in;
    }

    /**
     * a pack file: a zip of a game's folder as the kit builds it, game.3ds,
     * title.so, sysdata/shared_font.bin and vertex/, in any folder inside it.
     */
    private int importPack(Uri uri, Progress progress) throws IOException {
        File incoming = incoming();
        try {
            InputStream raw = getContentResolver().openInputStream(uri);
            if (raw == null) {
                throw new IOException("could not open it");
            }
            boolean rom = false, code = false;
            try (ZipInputStream zip = new ZipInputStream(raw)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = new File(entry.getName()).getName();
                    if ("game.3ds".equals(name)) {
                        copy(zip, new File(incoming, name), name, entry.getSize(), progress);
                        rom = true;
                    } else if ("title.so".equals(name)) {
                        copy(zip, new File(incoming, name), name, entry.getSize(), progress);
                        code = true;
                    } else if ("shared_font.bin".equals(name)) {
                        copy(zip, new File(new File(incoming, "sysdata"), name), "system font", entry.getSize(), progress);
                    } else if (entry.getName().contains("/vertex/")
                            && name.matches("vertex\\.txt|precache\\.txt|[0-9A-Fa-f]+\\.pica") && !entry.isDirectory()) {
                        copy(zip, new File(new File(incoming, "vertex"), name), "the game's shader list", entry.getSize(), progress);
                    } else if (miiParts(name)) {
                        copy(zip, new File(new File(incoming, "sysdata"), name), "Mii parts", entry.getSize(), progress);
                    }
                }
            }
            return rom && code && settle(this, incoming, incoming.getParentFile()) ? 1 : 0;
        } finally {
            clearImport(incoming);
        }
    }

    /** the Mii parts the kit puts beside the system font, experimental. */
    private static boolean miiParts(String name) {
        return "CFL_Res.dat".equals(name) || "CFL_Res.placeholder.dat".equals(name);
    }

    /** A fresh temporary folder keeps an interrupted import out of the library. */
    private File incoming() throws IOException {
        List<File> volumes = GameLibrary.volumes(this);
        if (volumes.isEmpty()) {
            throw new IOException("No storage for the game");
        }
        File games = new File(volumes.get(0), "games");
        Files.createDirectories(games.toPath());
        return Files.createTempDirectory(games.toPath(), ".incoming-").toFile();
    }

    static boolean settle(Context context, File incoming, File games) throws IOException {
        return settle(context, incoming, games, null);
    }

    static boolean settle(Context context, File incoming, File games, String previewJob) throws IOException {
        synchronized (GameLibrary.class) {
            File rom = new File(incoming, "game.3ds");
            String id = GameLibrary.titleId(rom);
            File found = GameLibrary.find(context, id);
            if (found != null && (previewJob != null || GameLibrary.previewOwner(context, found) == null)) return false;
            File folder = found == null ? new File(games, id) : found;
            if (!folder.exists()) {
                for (File volume : GameLibrary.volumes(context)) {
                    File previous = new File(new File(volume, "games"), id);
                    if (previous.isDirectory()) {
                        folder = previous;
                        break;
                    }
                }
            }
            if (Files.isSymbolicLink(folder.toPath())) throw new IOException("The game's folder is a link");
            File source = new File(incoming, "title.so");
            GameLibrary.checkCode(source);
            Files.createDirectories(folder.getParentFile().toPath());
            File code = GameLibrary.code(context, folder);
            File marker = GameLibrary.previewMarker(context, folder);
            Files.createDirectories(code.getParentFile().toPath());
            File part = File.createTempFile(id, ".part", code.getParentFile());
            try {
                copy(new FileInputStream(source), part, "title.so", source.length(), null);
                GameLibrary.checkCode(part);
                if (!part.setReadOnly()) throw new IOException("Could not protect the game's code");
                banner(rom, incoming);
                if (previewJob != null) {
                    try (FileOutputStream out = new FileOutputStream(marker)) {
                        out.write(previewJob.getBytes(StandardCharsets.US_ASCII));
                        out.getFD().sync();
                    }
                }
                if (folder.exists()) {
                    if (!folder.isDirectory()) throw new IOException("The game's storage path is occupied");
                    // The existing data directory stays put. Keep the incoming build usable for retry.
                    Files.deleteIfExists(code.toPath());
                    repair(incoming, folder);
                    Files.move(part.toPath(), code.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    if (!part.renameTo(code)) throw new IOException("Could not stage the game's code");
                    if (!incoming.renameTo(folder)) {
                        Files.deleteIfExists(code.toPath());
                        throw new IOException("Could not move the build into the game library");
                    }
                }
                if (previewJob == null) Files.deleteIfExists(marker.toPath());
                return true;
            } finally {
                part.delete();
            }
        }
    }

    static void completePreview(Context context, File folder, File source, String jobId) throws IOException {
        synchronized (GameLibrary.class) {
            File code = GameLibrary.code(context, folder);
            File marker = GameLibrary.previewMarker(context, folder);
            String owner = GameLibrary.previewOwner(context, folder);
            if (owner == null && folder.equals(GameLibrary.find(context, folder.getName()))) return;
            if (!jobId.equals(owner)) throw new IOException("The game's build changed");
            GameLibrary.checkCode(source);
            File part = File.createTempFile(folder.getName(), ".part", code.getParentFile());
            try {
                copy(new FileInputStream(source), part, "title.so", source.length(), null);
                GameLibrary.checkCode(part);
                if (!part.setReadOnly()) throw new IOException("Could not protect the game's code");
                Files.move(part.toPath(), code.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                Files.delete(marker.toPath());
            } finally {
                part.delete();
            }
        }
    }

    private static void repair(File incoming, File folder) throws IOException {
        for (String name : buildFiles(incoming)) {
            if (name.startsWith("data/")) continue;
            File from = new File(incoming, name);
            if (!from.isFile()) continue;
            File to = new File(folder, name);
            Files.createDirectories(to.getParentFile().toPath());
            File part = new File(to.getParentFile(), ".repair-" + to.getName());
            Files.deleteIfExists(part.toPath());
            try {
                copy(new FileInputStream(from), part, name, from.length(), null);
                Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                part.delete();
            }
        }
    }

    static List<String> buildFiles(File folder) {
        List<String> names = new ArrayList<>(Arrays.asList("game.3ds", "title.so", "icon.png", "name.txt",
                "title.hints", "shaders.txt", "sysdata/shared_font.bin", "sysdata/CFL_Res.dat",
                "sysdata/CFL_Res.placeholder.dat", "data/shaders.txt"));
        String[] vertex = new File(folder, "vertex").list((dir, name) ->
                name.matches("vertex\\.txt|precache\\.txt|[0-9A-Fa-f]+\\.pica"));
        if (vertex != null) for (String name : vertex) names.add("vertex/" + name);
        return names;
    }

    static void clearImport(File incoming) {
        for (String name : buildFiles(incoming)) new File(incoming, name).delete();
        for (String name : new String[] {"data", "sysdata", "vertex"}) new File(incoming, name).delete();
        incoming.delete();
    }

    private static void copy(InputStream in, File to, String what, long total, Progress progress) throws IOException {
        to.getParentFile().mkdirs();
        byte[] buffer = new byte[1 << 20];
        long done = 0, shown = 0;
        try (OutputStream out = new FileOutputStream(to)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                done += read;
                if (progress != null && done - shown > (8 << 20)) {
                    progress.at("Copying " + what, done, total);
                    shown = done;
                }
            }
            if (total >= 0 && done != total) throw new IOException("The copy of " + what + " is incomplete");
        } finally {
            if (!(in instanceof ZipInputStream)) {
                in.close();
            }
        }
    }

    /** name.txt and icon.png from the game's banner, its SMDH, when it has one. */
    private static void banner(File rom, File folder) {
        try (RandomAccessFile in = new RandomAccessFile(rom, "r")) {
            long first = u32(in, 0x120) * 0x200;
            byte[] magic = new byte[4];
            in.seek(first + 0x100);
            in.readFully(magic);
            if (!"NCCH".equals(new String(magic, StandardCharsets.US_ASCII))) {
                return;
            }
            long exefs = first + u32(in, first + 0x1A0) * 0x200;
            for (int entry = 0; entry < 10; entry++) {
                byte[] name = new byte[8];
                in.seek(exefs + entry * 16);
                in.readFully(name);
                if (!new String(name, StandardCharsets.US_ASCII).startsWith("icon")) {
                    continue;
                }
                long offset = u32(in, exefs + entry * 16 + 8);
                byte[] smdh = new byte[0x36C0];
                in.seek(exefs + 0x200 + offset);
                in.readFully(smdh);
                if (smdh[0] != 'S' || smdh[1] != 'M' || smdh[2] != 'D' || smdh[3] != 'H') {
                    return;
                }
                for (int language : new int[] {1, 0}) {
                    int at = 0x8 + language * 0x200;
                    String title = new String(smdh, at, 0x80, StandardCharsets.UTF_16LE).split("\0")[0].trim().replaceAll("\\s+", " ");
                    if (!title.isEmpty()) {
                        try (OutputStream out = new FileOutputStream(new File(folder, "name.txt"))) {
                            out.write(title.getBytes(StandardCharsets.UTF_8));
                        }
                        break;
                    }
                }
                // the large icon: 48x48 RGB565, in 8x8 tiles, each in Morton order
                int[] pixels = new int[48 * 48];
                for (int index = 0; index < 48 * 48; index++) {
                    int tile = index / 64, inside = index % 64;
                    int x = (tile % 6) * 8, y = (tile / 6) * 8;
                    for (int bit = 0; bit < 3; bit++) {
                        x += ((inside >> (2 * bit)) & 1) << bit;
                        y += ((inside >> (2 * bit + 1)) & 1) << bit;
                    }
                    int value = (smdh[0x24C0 + index * 2] & 0xFF) | ((smdh[0x24C0 + index * 2 + 1] & 0xFF) << 8);
                    int r = (value >> 11) & 31, g = (value >> 5) & 63, b = value & 31;
                    pixels[y * 48 + x] = Color.rgb((r << 3) | (r >> 2), (g << 2) | (g >> 4), (b << 3) | (b >> 2));
                }
                Bitmap icon = Bitmap.createBitmap(pixels, 48, 48, Bitmap.Config.ARGB_8888);
                try (OutputStream out = new FileOutputStream(new File(folder, "icon.png"))) {
                    icon.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
                return;
            }
        } catch (IOException ignored) {
        }
    }

    private static long u32(RandomAccessFile in, long at) throws IOException {
        in.seek(at);
        byte[] bytes = new byte[4];
        in.readFully(bytes);
        return (bytes[0] & 0xFFL) | ((bytes[1] & 0xFFL) << 8) | ((bytes[2] & 0xFFL) << 16) | ((bytes[3] & 0xFFL) << 24);
    }

    /** the profiles in the app, unpacked into its own storage once a version. */
    static synchronized void unpackProfiles(Context context) throws IOException {
        File titles = new File(context.getFilesDir(), "titles");
        long updated;
        try {
            updated = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            throw new IOException("Could not find the installed profiles", missing);
        }
        String version = Long.toString(updated);
        SharedPreferences prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        if (version.equals(prefs.getString("profiles", "")) && titles.isDirectory()) {
            return;
        }
        unpackAssets(context, "titles", titles);
        prefs.edit().putString("profiles", version).apply();
    }

    /** the assets in path, folders and all, into to. */
    private static void unpackAssets(Context context, String path, File to) throws IOException {
        String[] inside = context.getAssets().list(path);
        if (inside == null || inside.length == 0) {
            try (InputStream in = context.getAssets().open(path)) {
                copy(in, to, path, -1, null);
            }
            return;
        }
        for (String name : inside) {
            unpackAssets(context, path + "/" + name, new File(to, name));
        }
    }

    // ---- the device

    private SharedPreferences prefs() {
        return getSharedPreferences("launcher", Context.MODE_PRIVATE);
    }

    private File oneScreen() {
        return new File(new File(getFilesDir(), "config"), "one-screen");
    }

    /** the Device page in the game list's place, or the list back. */
    private void showDevice(boolean shown) {
        devicePage.setVisibility(shown ? View.VISIBLE : View.GONE);
        gamesPage.setVisibility(shown ? View.GONE : View.VISIBLE);
        deviceButton.setSelected(shown);
        if (!shown) {
            return;
        }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(16));
        String[] orientations = {"auto", "landscape", "portrait"};
        page.addView(choice("Orientation", "How games are held. Auto turns with the device.",
                new String[] {"Auto", "Landscape", "Portrait"},
                indexOf(orientations, prefs().getString("orientation", "auto")), true,
                which -> prefs().edit().putString("orientation", orientations[which]).apply()));
        page.addView(choice("Touch controls", "Buttons and a circle pad on the screen. They hide while a gamepad is used.",
                new String[] {"On", "Off"}, "false".equals(setting("touch_controls", "false")) ? 1 : 0, true,
                which -> putSetting("touch_controls", which == 0 ? "true" : "false")));
        String[] aspects = {"Original", "Integer", "FourThree", "SixteenTen", "SixteenNine", "Stretch"};
        page.addView(choice("Aspect ratio", "The screens' shape: as on the 3DS, scaled by whole pixels, the top one wider or narrower, or both stretched to fill.",
                new String[] {"Original", "Integer scale", "4:3", "16:10", "16:9", "Stretch"},
                indexOf(aspects, setting("aspect", "\"Original\"").replace("\"", "")), true,
                which -> putSetting("aspect", "\"" + aspects[which] + "\"")));
        String[] resolutions = {"Native", "1.25x", "1.5x", "1.75x", "2x", "2.25x", "2.5x", "2.75x", "3x", "3.25x", "3.5x"};
        int resolution = 0;
        try {
            resolution = (int) Math.round((Double.parseDouble(setting("resolution", "1.0")) - 1.0) * 4.0);
        } catch (NumberFormatException ignored) {
        }
        page.addView(choice("Resolution", "How sharp the 3D is drawn, times the 3DS's own. Higher takes more of the GPU.",
                resolutions, Math.max(0, Math.min(resolution, resolutions.length - 1)), true,
                which -> putSetting("resolution", String.valueOf(1.0 + which * 0.25))));
        page.addView(choice("Smooth scaling", "Blends the pixels as the screens are scaled to fit. Off is sharper, with uneven pixels.",
                new String[] {"On", "Off"}, "false".equals(setting("smooth", "true")) ? 1 : 0, true,
                which -> putSetting("smooth", which == 0 ? "true" : "false")));
        boolean second = getSystemService(DisplayManager.class).getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).length > 0;
        page.addView(choice("Screens", second ? "With a second display, the bottom screen can go on it by itself." : "For handhelds with a second display. This one has one.",
                new String[] {"Bottom on the second", "Both on this one"}, oneScreen().exists() ? 1 : 0, second,
                which -> {
                    File flag = oneScreen();
                    if (which == 0) {
                        flag.delete();
                    } else {
                        flag.getParentFile().mkdirs();
                        try {
                            new FileOutputStream(flag).close();
                        } catch (IOException ignored) {
                        }
                    }
                }));
        TextView note = new TextView(this);
        note.setText("Changes take effect the next time a game starts. More settings are in the menu in game, the Menu button or Back, where Edit touch controls moves and sizes them.\n\nPocket Native " + version());
        note.setTextColor(0xFF777777);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        note.setPadding(dp(16), dp(20), dp(16), 0);
        page.addView(button("Copy game logs to Downloads", v -> copyLogs()));
        page.addView(note);
        devicePage.removeAllViews();
        devicePage.addView(page);
    }

    /**
     * the last played game's logs, this run's and the one before, with why
     * Android ended the app's processes lately, into Downloads as
     * pocket-native-logs.txt, to send from there.
     */
    private void copyLogs() {
        new Thread(() -> {
            StringBuilder text = new StringBuilder("Pocket Native " + version() + ", " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n");
            for (android.app.ApplicationExitInfo exit : getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 10)) {
                text.append(exit.getProcessName()).append(" ended ").append(new java.util.Date(exit.getTimestamp())).append(", reason ").append(exit.getReason())
                        .append(", status ").append(exit.getStatus()).append(", ").append(exit.getDescription()).append('\n');
            }
            File last = null;
            for (File volume : GameLibrary.volumes(this)) {
                File[] folders = new File(volume, "games").listFiles();
                for (File folder : folders == null ? new File[0] : folders) {
                    if (new File(folder, "data/log.txt").lastModified() > (last == null ? 0 : new File(last, "data/log.txt").lastModified())) {
                        last = folder;
                    }
                }
            }
            for (String name : new String[] {"data/panic.txt", "data/log.prev.txt", "data/log.txt"}) {
                File file = last == null ? null : new File(last, name);
                if (file == null || !file.isFile()) {
                    continue;
                }
                text.append("\n== ").append(last.getName()).append('/').append(name).append('\n');
                // the end of a long one, where a crash is
                try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                    long start = Math.max(0, in.length() - (1 << 20));
                    byte[] bytes = new byte[(int) (in.length() - start)];
                    in.seek(start);
                    in.readFully(bytes);
                    text.append(new String(bytes, StandardCharsets.UTF_8));
                } catch (IOException e) {
                    text.append(e).append('\n');
                }
            }
            String said;
            try {
                android.content.ContentResolver resolver = getContentResolver();
                Uri downloads = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                try {
                    resolver.delete(downloads, android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[] {"pocket-native-logs.txt"});
                } catch (SecurityException ignored) {
                    // one an earlier install left, which stays beside the new one
                }
                android.content.ContentValues values = new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "pocket-native-logs.txt");
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                Uri copy = resolver.insert(downloads, values);
                if (copy == null) {
                    throw new IOException("Downloads took no new file");
                }
                try (OutputStream out = resolver.openOutputStream(copy)) {
                    out.write(text.toString().getBytes(StandardCharsets.UTF_8));
                }
                said = last == null ? "No game log yet, Android's notes copied to Downloads" : "Logs copied to Downloads as pocket-native-logs.txt";
            } catch (IOException e) {
                said = "Could not copy the logs, " + e.getMessage();
            }
            String shown = said;
            runOnUiThread(() -> Toast.makeText(this, shown, Toast.LENGTH_LONG).show());
        }).start();
    }

    private interface Pick {
        void picked(int which);
    }

    /**
     * a setting: its name, what it does, and a button for each choice, three
     * to a row, the one chosen lit.
     */
    private View choice(String title, String help, String[] labels, int chosen, boolean enabled, Pick pick) {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(dp(16), dp(16), dp(16), 0);
        TextView name = new TextView(this);
        name.setText(title);
        name.setTextColor(Color.WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        section.addView(name);
        TextView about = new TextView(this);
        about.setText(help);
        about.setTextColor(0xFF999999);
        about.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        section.addView(about);
        List<Button> buttons = new ArrayList<>();
        // as many to a row as fit at 110dp each, the rows even
        int fit = Math.max(2, (getResources().getConfiguration().screenWidthDp - 32) / 110);
        int rows = (labels.length + fit - 1) / fit;
        int across = (labels.length + rows - 1) / rows;
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % across == 0) {
                row = new LinearLayout(this);
                row.setPadding(0, dp(8), 0, 0);
                section.addView(row);
            }
            final int which = i;
            Button button = button(labels[i], v -> {
                for (Button other : buttons) {
                    other.setSelected(other == v);
                }
                pick.picked(which);
            });
            button.setSelected(i == chosen);
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : 0.4f);
            buttons.add(button);
            row.addView(button, weight());
        }
        return section;
    }

    private static int indexOf(String[] values, String value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) {
                return i;
            }
        }
        return 0;
    }

    /** the settings every game shares, which the menu in game sets too. */
    private File settingsFile() {
        return new File(new File(getFilesDir(), "config"), "settings.toml");
    }

    /** a setting's value as settings.toml has it, quotes and all. */
    private String setting(String key, String fallback) {
        try {
            for (String line : new String(readAll(settingsFile()), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("=", 2);
                if (parts.length == 2 && parts[0].trim().equals(key)) {
                    return parts[1].trim();
                }
            }
        } catch (IOException ignored) {
        }
        return fallback;
    }

    /** a setting's value into settings.toml, at the top, where no table holds it. */
    private void putSetting(String key, String value) {
        File file = settingsFile();
        List<String> lines = new ArrayList<>();
        try {
            for (String line : new String(readAll(file), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("=", 2);
                if (!line.isEmpty() && !(parts.length == 2 && parts[0].trim().equals(key))) {
                    lines.add(line);
                }
            }
        } catch (IOException ignored) {
            // none yet, the games' defaults hold
        }
        lines.add(0, key + " = " + value);
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            Toast.makeText(this, "Could not save the setting: " + error.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        // turned: the choices laid out again for the new width
        if (devicePage.getVisibility() == View.VISIBLE) {
            showDevice(true);
        }
    }

    @Override
    public void onBackPressed() {
        if (devicePage.getVisibility() == View.VISIBLE) {
            showDevice(false);
            deviceButton.requestFocus();
        } else {
            super.onBackPressed();
        }
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception error) {
            return "0";
        }
    }

}
