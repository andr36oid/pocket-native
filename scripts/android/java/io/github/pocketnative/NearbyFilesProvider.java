package io.github.pocketnative;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Serves only the build files named by individual Console Link URI grants. */
public final class NearbyFilesProvider extends ContentProvider {
    @Override public boolean onCreate() {
        return true;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String caller = getCallingPackage();
        if ((!NearbyBuilds.LAUNCHER.equals(caller) && !NearbyBuilds.REMOTE.equals(caller)) ||
                !NearbyBuilds.platformSigned(getContext(), caller)) throw new SecurityException();
        if (!"r".equals(mode)) throw new FileNotFoundException();
        try {
            return ParcelFileDescriptor.open(NearbyBuilds.exportedFile(getContext(), uri),
                    ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException failure) {
            FileNotFoundException missing = new FileNotFoundException();
            missing.initCause(failure);
            throw missing;
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override public String getType(Uri uri) {
        return "application/octet-stream";
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
