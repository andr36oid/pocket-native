package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.util.Locale;

final class BuildInput {
    private BuildInput() {}

    static BuildJob read(Context context, String input, String title) throws IOException {
        Uri uri = Uri.parse(input == null ? "" : input);
        if (!"content".equals(uri.getScheme()) || !"org.andr36oid.yasaburo.files".equals(uri.getAuthority())) {
            throw new IOException("Choose a 3DS game in Yasaburo");
        }
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String name;
        long size;
        try (Cursor metadata = context.getContentResolver().query(uri, columns, null, null, null)) {
            if (metadata == null || !metadata.moveToFirst() || metadata.isNull(0)) {
                throw new IOException("The original game could not be opened");
            }
            name = metadata.getString(0);
            size = metadata.isNull(1) ? -1 : metadata.getLong(1);
        }
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
        if (!".cia".equals(extension) && !".cci".equals(extension) && !".3ds".equals(extension)) {
            throw new IOException("Choose a .3ds, .cci or .cia game");
        }
        if (!title.equals(title(context, uri, extension))) throw new IOException("The selected game's title ID changed");
        return BuildJob.create(uri, name, extension, size, title);
    }

    static String title(Context context, Uri uri, String extension) throws IOException {
        ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
        if (descriptor == null) throw new IOException("The original game could not be opened");
        try (ParcelFileDescriptor.AutoCloseInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            return ".cia".equals(extension) ? GameLibrary.ciaTitleId(input.getChannel())
                    : GameLibrary.titleId(input.getChannel(), false);
        }
    }

    static void release(Context context, Uri uri) {
        if (!"content".equals(uri.getScheme())) return;
        try {
            context.getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException unavailable) {
            // The grant may already be gone if the source package was removed.
        }
    }
}
