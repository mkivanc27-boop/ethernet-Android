package net.kdt.pojavlaunch.utils;

import android.util.Log;

import net.kdt.pojavlaunch.Logger;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the threads that decide how smooth the game feels ahead of the ones that only do background work.
 *
 * Every pass looks at the threads of this process by their native name (/proc/self/task/<tid>/comm),
 * which the JVM sets from the Java thread name on Java 11+ and Android 8+:
 * - "Render thread" (the frame loop) gets a high priority, so a chunk builder or a JIT burst on the same
 *   core can no longer delay a frame;
 * - the Netty network threads get a raised priority, so the replies to the server's keep-alive packets
 *   are not held back by a busy phone (this is what inflates ping in a lag spike);
 * - background workers (vanilla and Sodium chunk builders) are lowered a little, never to the
 *   background group, so chunks still load;
 * - GC, JIT and every thread this class does not know are left alone.
 *
 * Linux threads inherit the priority of the thread that created them, so a worker started by the
 * boosted render thread would start boosted too. That is why the workers are set explicitly instead of
 * being left at the default. If the JVM does not name its threads (Java 8), nothing matches and nothing
 * changes. Never touches game files.
 */
public final class ThreadBoost {
    private static final String TAG = "ThreadBoost";
    private static final String TASK_DIR = "/proc/self/task";
    /** The pass count after which a missing render thread is reported once in the log (about a minute). */
    private static final int RENDER_WARN_PASS = 20;

    public enum Role { RENDER, SERVER, NETWORK, WORKER, OTHER }

    /** Sets the Linux priority of one thread. Split out so a test can record the calls. */
    interface Applier {
        void set(int tid, int priority);
    }

    /** What one pass over the thread list found. */
    static final class ScanResult {
        int render;
        int server;
        int network;
        int worker;
        /** Threads whose priority was changed in this pass (not already set by an earlier pass). */
        int changed;
    }

    // Same scale as android.os.Process.THREAD_PRIORITY_*: a lower number is scheduled first.
    static final int PRIORITY_RENDER = -8;   // THREAD_PRIORITY_URGENT_DISPLAY
    static final int PRIORITY_NETWORK = -4;  // THREAD_PRIORITY_DISPLAY
    static final int PRIORITY_SERVER = -2;   // THREAD_PRIORITY_FOREGROUND
    /**
     * Workers are only lowered a little. From 10 up Android moves a thread to its background group,
     * which pins it to the slow cores and makes chunks load far too slowly.
     */
    static final int PRIORITY_WORKER = 2;
    static final int PRIORITY_WORKER_AGGRESSIVE = 4;
    /** Returned for threads that are left alone. */
    static final int NO_CHANGE = Integer.MIN_VALUE;

    private static boolean sStarted;

    private ThreadBoost() {}

    /**
     * Maps a native thread name to a role. Native names are cut at 15 characters,
     * so "Netty Client IO #0" arrives as "Netty Client IO".
     */
    static Role classify(String name) {
        if (name == null) return Role.OTHER;
        if (name.equals("Render thread")) return Role.RENDER;
        if (name.equals("Server thread")) return Role.SERVER;
        if (name.startsWith("Netty Client IO") || name.startsWith("Netty Epoll Cli")) return Role.NETWORK;
        if (name.startsWith("Worker-")           // vanilla: Worker-Main-1, Worker-Bootstrap-1
                || name.startsWith("Chunk Render Ta") // Sodium and Embeddium chunk builders
                || name.startsWith("Chunk Batcher")) { // old vanilla chunk builders
            return Role.WORKER;
        }
        return Role.OTHER;
    }

    /** @return the priority for the role, or {@link #NO_CHANGE} for threads that are left alone */
    static int priorityFor(Role role, boolean aggressive) {
        switch (role) {
            case RENDER: return PRIORITY_RENDER;
            case NETWORK: return PRIORITY_NETWORK;
            case SERVER: return PRIORITY_SERVER;
            case WORKER: return aggressive ? PRIORITY_WORKER_AGGRESSIVE : PRIORITY_WORKER;
            default: return NO_CHANGE;
        }
    }

    /** Wait before pass number {@code pass}: quick at first, while the game is still creating its threads. */
    static long nextDelayMs(int pass) {
        if (pass == 0) return 1500;
        return pass < 40 ? 3000 : 15000;
    }

    /**
     * One pass: reads every thread's name and sets the priority of the ones that matter.
     * A thread is only touched once, as long as its name does not change.
     */
    static ScanResult scan(File taskDir, boolean aggressive, Map<Integer, String> applied, Applier applier) {
        ScanResult result = new ScanResult();
        File[] tasks = taskDir.listFiles();
        if (tasks == null) return result;
        Set<Integer> alive = new HashSet<>();
        for (File task : tasks) {
            int tid;
            try {
                tid = Integer.parseInt(task.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            alive.add(tid);
            String name = readName(task);
            Role role = classify(name);
            int priority = priorityFor(role, aggressive);
            if (priority == NO_CHANGE) continue;
            switch (role) {
                case RENDER: result.render++; break;
                case NETWORK: result.network++; break;
                case SERVER: result.server++; break;
                default: result.worker++; break;
            }
            String key = role.name() + ":" + name;
            if (key.equals(applied.get(tid))) continue;
            applier.set(tid, priority);
            applied.put(tid, key);
            result.changed++;
        }
        applied.keySet().retainAll(alive);
        return result;
    }

    private static String readName(File task) {
        try (InputStream in = new FileInputStream(new File(task, "comm"))) {
            byte[] buffer = new byte[32];
            int read = in.read(buffer);
            if (read <= 0) return null;
            return new String(buffer, 0, read, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null; // the thread ended while we were looking
        }
    }

    /**
     * Starts the background watcher once per process. Call it right before the JVM is launched.
     * @param aggressive Maximum FPS mode: background workers are lowered a bit more
     */
    public static synchronized void start(final boolean aggressive) {
        if (sStarted) return;
        sStarted = true;
        Thread watcher = new Thread(new Runnable() {
            @Override
            public void run() {
                watch(aggressive);
            }
        }, "EthernetBoost");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static void watch(boolean aggressive) {
        Map<Integer, String> applied = new HashMap<>();
        File taskDir = new File(TASK_DIR);
        boolean renderSeen = false;
        boolean warned = false;
        for (int pass = 0; ; pass++) {
            try {
                Thread.sleep(nextDelayMs(pass));
            } catch (InterruptedException e) {
                return;
            }
            try {
                ScanResult result = scan(taskDir, aggressive, applied, ANDROID_APPLIER);
                if (result.render > 0) renderSeen = true;
                if (result.changed > 0) {
                    log("render=" + result.render + " network=" + result.network
                            + " server=" + result.server + " workers=" + result.worker);
                }
                if (!renderSeen && !warned && pass >= RENDER_WARN_PASS) {
                    warned = true;
                    log("render thread not found, priorities left alone "
                            + "(the JVM must name its threads: Java 17+ on Android 8+)");
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Thread scan failed", e);
            }
        }
    }

    private static final Applier ANDROID_APPLIER = new Applier() {
        @Override
        public void set(int tid, int priority) {
            try {
                android.os.Process.setThreadPriority(tid, priority);
            } catch (RuntimeException e) {
                // SecurityException or IllegalArgumentException: the thread ended or the system said no
                Log.w(TAG, "Could not set priority " + priority + " on thread " + tid, e);
            }
        }
    };

    private static void log(String message) {
        Log.i(TAG, message);
        Logger.appendToLog("[EthernetBoost] " + message);
    }
}
