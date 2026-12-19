package net.kdt.pojavlaunch.utils;

import java.io.File;

/**
 * Frees disk space in a game folder by deleting only things the game recreates by itself:
 * old logs, crash reports and JVM crash dumps. Worlds, mods, configs and resource packs are never touched.
 */
public final class CleanupUtils {
    private CleanupUtils() {}

    /** @return the number of bytes that were deleted */
    public static long cleanGameFolder(File gameDir) {
        if (gameDir == null || !gameDir.isDirectory()) return 0;
        long freed = 0;
        freed += deleteChildren(new File(gameDir, "logs"));
        freed += deleteChildren(new File(gameDir, "crash-reports"));
        File[] dumps = gameDir.listFiles((dir, name) -> name.startsWith("hs_err_pid") && name.endsWith(".log"));
        if (dumps != null) {
            for (File dump : dumps) freed += deleteRecursive(dump);
        }
        return freed;
    }

    private static long deleteChildren(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return 0;
        long freed = 0;
        for (File child : children) freed += deleteRecursive(child);
        return freed;
    }

    private static long deleteRecursive(File file) {
        long size = 0;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) size += deleteRecursive(child);
            }
        } else {
            size = file.length();
        }
        return file.delete() ? size : 0;
    }
}
