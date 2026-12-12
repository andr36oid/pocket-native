package io.github.pocketnative;

import android.content.Intent;
import java.io.File;

/** Restarts a game after its old native process exits, for the in-game Reset action. */
public final class Restart extends Launcher {
    @Override
    void openById(Intent intent) {
        File folder = GameLibrary.find(this, intent.getStringExtra(TITLE_ID));
        if (folder == null) {
            finish();
        } else {
            playAgain(folder);
        }
    }
}
