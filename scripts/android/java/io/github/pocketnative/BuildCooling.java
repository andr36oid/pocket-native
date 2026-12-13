package io.github.pocketnative;

import android.os.PowerManager;

/** A conservative limit for the measured console workloads, without changing device settings. */
final class BuildCooling {
    static final long RETRY_MS = 15_000;

    private BuildCooling() {}

    static boolean hot(int thermalStatus, int batteryTemperature) {
        return thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE || batteryTemperature >= 450;
    }

    static boolean cooled(int thermalStatus, int batteryTemperature) {
        return thermalStatus <= PowerManager.THERMAL_STATUS_LIGHT && batteryTemperature < 430;
    }

    static int slots(int thermalStatus, int batteryTemperature, long totalMemory, long availableMemory) {
        boolean warm = thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE || batteryTemperature >= 420;
        return !warm && totalMemory >= (3L << 30) && availableMemory >= (1536L << 20) ? 2 : 1;
    }
}
