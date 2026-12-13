package io.github.pocketnative;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class TitleSettings {
    private static final Set<String> LAYOUTS = Set.of("auto", "big_top", "swapped", "top_only",
            "bottom_only", "side_by_side", "big_beside", "original");
    // Add a title here after three full-speed gameplay runs with the cap at 60.
    private static final Set<String> MEASURED_AT_60 = Set.of(
            "0004000000030800", // Mario Kart 7
            "0004000000033600", // Ocarina of Time 3D
            "0004000000054000", // Super Mario 3D Land
            "0004000000055D00", // Pokémon X
            "00040000000EC300", // The Legend of Zelda: A Link Between Worlds
            "000400000010BF00"  // Kirby: Triple Deluxe
    );

    private TitleSettings() {}

    static boolean validCap(int cap) {
        return cap == 0 || cap == 20 || cap == 30 || cap == 60;
    }

    static boolean validLayout(String layout) {
        return layout != null && LAYOUTS.contains(layout);
    }

    static int defaultCap(String title) {
        return MEASURED_AT_60.contains(title) ? 60 : 30;
    }

    private static SharedPreferences file(Context context) {
        return context.getSharedPreferences("yasaburo-title-settings", Context.MODE_PRIVATE);
    }

    static int cap(Context context, String title) {
        return file(context).getInt(title + ".cap", 0);
    }

    static int effectiveCap(Context context, String title) {
        int selected = cap(context, title);
        return selected == 0 ? defaultCap(title) : selected;
    }

    static String layout(Context context, String title) {
        return file(context).getString(title + ".layout", "auto");
    }

    static void putLayoutExtras(Context context, String title, Intent intent) {
        Map<String, ?> values = file(context).getAll();
        Object layout = values.get(title + ".layout");
        Object request = values.get(title + ".layout_request");
        intent.putExtra("launcher_screen_layout", layout instanceof String ? (String) layout : "auto");
        intent.putExtra("launcher_layout_request", request instanceof String ? (String) request : "legacy");
    }

    static boolean set(Context context, String title, Bundle values) {
        if (values == null || (!values.containsKey("frame_cap") && !values.containsKey("screen_layout"))) {
            throw new IllegalArgumentException("Choose a frame cap or screen layout");
        }
        SharedPreferences.Editor edit = file(context).edit();
        if (values.containsKey("frame_cap")) {
            int cap = values.getInt("frame_cap", -1);
            if (!validCap(cap)) throw new IllegalArgumentException("Invalid frame cap");
            edit.putInt(title + ".cap", cap);
        }
        if (values.containsKey("screen_layout")) {
            String layout = values.getString("screen_layout");
            if (!validLayout(layout)) throw new IllegalArgumentException("Invalid screen layout");
            edit.putString(title + ".layout", layout);
            edit.putString(title + ".layout_request", UUID.randomUUID().toString());
        }
        return edit.commit();
    }
}
