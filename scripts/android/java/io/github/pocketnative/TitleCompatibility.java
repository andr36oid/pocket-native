package io.github.pocketnative;

import android.content.Context;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

final class TitleCompatibility {
    private static Map<String, String> labels;

    private TitleCompatibility() {}

    static synchronized String label(Context context, String title) {
        if (labels == null) {
            labels = new HashMap<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    context.getAssets().open("compatibility.tsv"), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    String[] fields = line.split("\t", 3);
                    if (fields.length < 2) continue;
                    if ("well".equals(fields[1])) labels.put(fields[0], "Known to play well");
                    if ("starts".equals(fields[1])) labels.put(fields[0], "Starts, not fully playable");
                }
            } catch (IOException missing) {
                // Builds and settings also work when no compatibility data is available.
            }
        }
        return labels.getOrDefault(title, "Unknown");
    }
}
