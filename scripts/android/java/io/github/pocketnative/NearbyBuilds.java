package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Bridges platform-signed Yasaburō and Console Link's private transfer files. */
final class NearbyBuilds {
    static final String AUTHORITY = "org.andr36oid.pocketnative.nearby";
    static final String KIND = "pocket_build";
    static final String REMOTE = "org.andr36oid.remotecontrol";
    static final String LAUNCHER = "org.andr36oid.yasaburo";
    private static final String INCOMING_AUTHORITY = REMOTE + ".link.files";
    private static final String ROM = "game.3ds", CODE = "title.so", PARTIAL = "partial.txt";
    private static final int MAX_FILES = 1024;
    private static final long OFFER_MS = 2L * 60 * 60 * 1000;

    private NearbyBuilds() {}

    static boolean platformSigned(Context context, String name) {
        return name != null && context.getPackageManager().checkSignatures("android", name) ==
                PackageManager.SIGNATURE_MATCH;
    }

    static void offer(Context context, String id, Bundle result) throws IOException {
        File game = GameLibrary.find(context, id);
        if (game == null || Files.isSymbolicLink(game.toPath())) {
            throw new IOException("This game has no Pocket Native build");
        }
        List<String> names = new ArrayList<>();
        List<Long> lengths = new ArrayList<>();
        List<String> candidates = Launcher.buildFiles(game);
        candidates.add(PARTIAL);
        Set<String> seen = new HashSet<>();
        for (String name : candidates) {
            long maximum = fileLimit(name);
            if (maximum == 0 || !seen.add(name.toLowerCase(Locale.ROOT))) continue;
            File source = file(context, game, name);
            if (source != null && source.length() > 0 && source.length() <= maximum) {
                names.add(name);
                lengths.add(source.length());
            }
        }
        if (names.size() > MAX_FILES || !names.contains(ROM) || !names.contains(CODE)) throw new IOException();
        File nameFile = file(context, game, "name.txt");
        String title = id;
        if (nameFile != null && nameFile.length() <= fileLimit("name.txt")) {
            try {
                String name = new String(Files.readAllBytes(nameFile.toPath()), java.nio.charset.StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", " ").trim();
                if (!name.isEmpty()) title = name.substring(0, Math.min(120, name.length()));
            } catch (IOException ignored) {
                // The build's title ID is enough to identify an offer.
            }
        }

        String ticket = (SystemClock.elapsedRealtime() + OFFER_MS) + "-" +
                UUID.randomUUID().toString().replace("-", "");
        ArrayList<Uri> uris = new ArrayList<>();
        try {
            for (String name : names) {
                Uri uri = new Uri.Builder().scheme("content").authority(AUTHORITY)
                        .appendPath(ticket).appendPath(id).appendPath(name).build();
                context.grantUriPermission(LAUNCHER, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                uris.add(uri);
            }
        } catch (RuntimeException failure) {
            for (Uri uri : uris) context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            throw failure;
        }
        result.putString("kind", KIND);
        result.putString("title_id", id);
        result.putString("title", title);
        result.putStringArray("names", names.toArray(new String[0]));
        result.putLongArray("sizes", lengths.stream().mapToLong(Long::longValue).toArray());
        result.putParcelableArrayList("uris", uris);
    }

    static File exportedFile(Context context, Uri uri) throws IOException {
        List<String> path = uri.getPathSegments();
        if (!"content".equals(uri.getScheme()) || !AUTHORITY.equals(uri.getAuthority()) || path.size() != 3 ||
                !path.get(0).matches("[0-9]{1,15}-[0-9a-f]{32}") ||
                Long.parseLong(path.get(0).split("-", 2)[0]) < SystemClock.elapsedRealtime() ||
                !path.get(1).equals(GameLibrary.normalize(path.get(1))) || fileLimit(path.get(2)) == 0) {
            throw new IOException();
        }
        File folder = GameLibrary.find(context, path.get(1));
        File source = folder == null || Files.isSymbolicLink(folder.toPath())
                ? null : file(context, folder, path.get(2));
        if (source == null) throw new IOException();
        return source;
    }

    static void receive(Context context, String id, Bundle extras) throws IOException {
        if (extras == null || !KIND.equals(extras.getString("kind")) ||
                !id.equals(GameLibrary.normalize(extras.getString("title_id")))) throw new IOException();
        String[] names = extras.getStringArray("names");
        long[] sizes = extras.getLongArray("sizes");
        ArrayList<Uri> uris = extras.getParcelableArrayList("uris");
        if (names == null || names.length < 2 || names.length > MAX_FILES ||
                sizes == null || uris == null || names.length != sizes.length || names.length != uris.size() ||
                !platformSigned(context, REMOTE)) throw new IOException();

        Map<String, Integer> files = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        long total = 0;
        for (int i = 0; i < names.length; i++) {
            if (sizes[i] <= 0 || sizes[i] > fileLimit(names[i]) ||
                    !seen.add(names[i].toLowerCase(Locale.ROOT)) ||
                    !transferUri(context, uris.get(i))) throw new IOException();
            files.put(names[i], i);
            total += sizes[i];
        }
        if (!files.containsKey(ROM) || !files.containsKey(CODE)) throw new IOException();
        long code = sizes[files.get(CODE)];
        if (context.getFilesDir().getUsableSpace() < code) throw BuildJob.spaceError(code);
        File games = destination(context, id, total, code);
        Files.createDirectories(games.toPath());
        File incoming = Files.createTempDirectory(games.toPath(), ".nearby-").toFile();
        try {
            for (Map.Entry<String, Integer> entry : files.entrySet()) {
                String name = entry.getKey();
                int i = entry.getValue();
                File destination = PARTIAL.equals(name) ? null : new File(incoming, name);
                copy(context, uris.get(i), destination, sizes[i]);
            }
            if (!id.equals(GameLibrary.titleId(new File(incoming, ROM)))) throw new IOException();
            GameLibrary.checkCode(new File(incoming, CODE));
            boolean added = Launcher.settle(context, incoming, games, files.containsKey(PARTIAL) ? "nearby" : null);
            if (!added && GameLibrary.find(context, id) == null) {
                throw new IOException("Could not add the built game to the library");
            }
            if (added) context.getContentResolver().notifyChange(GamesProvider.GAMES, null);
        } finally {
            Launcher.clearImport(incoming);
        }
    }

    private static boolean transferUri(Context context, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !INCOMING_AUTHORITY.equals(uri.getAuthority())) {
            return false;
        }
        ProviderInfo provider = context.getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
        return provider != null && REMOTE.equals(provider.packageName);
    }

    private static File destination(Context context, String id, long bytes, long code) throws IOException {
        File best = null;
        for (File volume : GameLibrary.volumes(context)) {
            File games = new File(volume, "games");
            if (new File(games, id).exists()) {
                if (volume.getUsableSpace() < bytes * 2 + code) throw BuildJob.spaceError(bytes * 2 + code);
                return games;
            }
            if (best == null && volume.getUsableSpace() >= bytes + code) best = games;
        }
        if (best == null) throw BuildJob.spaceError(bytes + code);
        return best;
    }

    private static void copy(Context context, Uri from, File to, long length) throws IOException {
        if (to != null) Files.createDirectories(to.getParentFile().toPath());
        try (InputStream input = context.getContentResolver().openInputStream(from);
             FileOutputStream output = to == null ? null : new FileOutputStream(to)) {
            if (input == null) throw new IOException();
            byte[] buffer = new byte[(int) Math.min(length, 1024 * 1024)];
            while (length > 0) {
                int count = input.read(buffer, 0, (int) Math.min(buffer.length, length));
                if (count <= 0) throw new IOException();
                if (output != null) output.write(buffer, 0, count);
                length -= count;
            }
            if (input.read() != -1) throw new IOException();
            if (output != null) output.getFD().sync();
        }
    }

    private static File file(Context context, File folder, String name) throws IOException {
        File code = GameLibrary.code(context, folder);
        File base = CODE.equals(name) || PARTIAL.equals(name) ? code.getParentFile() : folder;
        File source = CODE.equals(name) ? code : PARTIAL.equals(name)
                ? GameLibrary.previewMarker(context, folder) : new File(folder, name);
        return source.isFile() && !Files.isSymbolicLink(source.toPath()) &&
                source.getCanonicalFile().toPath().startsWith(base.getCanonicalFile().toPath()) ? source : null;
    }

    private static long fileLimit(String name) {
        if (name == null) return 0;
        switch (name) {
            case ROM: return 8L << 30;
            case CODE: return 512L << 20;
            case PARTIAL: return 128;
            case "name.txt": return 16 << 10;
            case "icon.png": case "title.hints": case "shaders.txt":
            case "sysdata/shared_font.bin": case "sysdata/CFL_Res.dat": case "sysdata/CFL_Res.placeholder.dat":
                return 64 << 20;
            default:
                return name.matches("vertex/(vertex\\.txt|precache\\.txt|[0-9A-Fa-f]{1,175}\\.pica)") ? 64 << 20 : 0;
        }
    }
}
