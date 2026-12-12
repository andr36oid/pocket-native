package io.github.pocketnative;

/** Minimum total memory for the console compiler and Android together. */
final class BuildMemory {
    static final long MINIMUM_BYTES = 896L * 1024 * 1024;
    static final String MESSAGE = "This console does not have enough memory to build games. " +
            "Build with the official Pocket Native app on a supported phone with at least 4 GB of memory, " +
            "or use the Pocket Native kit on a PC.\n\n" + importHelp();

    static String importHelp() {
        return "Copy the Pocket Native folder to the top level of the games card. The console imports it when the card mounts. " +
                "For a phone build, put its games folder inside Pocket Native first.";
    }

    private BuildMemory() {}

    static boolean sufficient(long totalBytes) {
        return totalBytes >= MINIMUM_BYTES;
    }
}
