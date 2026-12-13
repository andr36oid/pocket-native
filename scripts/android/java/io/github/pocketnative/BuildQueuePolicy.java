package io.github.pocketnative;

import java.util.List;

final class BuildQueuePolicy {
    private BuildQueuePolicy() {}

    static boolean lowBattery(boolean charging, int percent) {
        return !charging && percent >= 0 && percent < 20;
    }

    static boolean overnightReady(boolean charging, boolean interactive) {
        return charging && !interactive;
    }

    static boolean terminal(String state) {
        return "complete".equals(state) || "failed".equals(state) || "cancelled".equals(state);
    }

    static int next(List<String> states, boolean charging, int batteryPercent) {
        for (int i = 0; i < states.size(); i++) {
            String state = states.get(i);
            if (terminal(state)) continue;
            if ("cancelling".equals(state)) return i;
            if ("paused".equals(state) || "pausing".equals(state) ||
                    "waiting_for_storage".equals(state) || "waiting_for_overnight".equals(state) ||
                    "waiting_for_cooling".equals(state)) return -1;
            if ("waiting_for_charge".equals(state) && !charging) return -1;
            return lowBattery(charging, batteryPercent) ? -1 : i;
        }
        return -1;
    }

    static int percent(String state, long work, long total) {
        if ("complete".equals(state)) return 100;
        return total <= 0 ? 0 : (int) Math.max(0, Math.min(99, 100.0 * work / total));
    }
}
