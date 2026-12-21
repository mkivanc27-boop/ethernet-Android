package net.kdt.pojavlaunch.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the extra JVM flags the launcher adds after the player's own arguments.
 * Kept free of Android classes so it can be tested on a plain JVM.
 *
 * Flags the player already wrote in the Java arguments setting are never overridden.
 * Every flag that an older Java runtime might not know is covered by IgnoreUnrecognizedVMOptions,
 * so a runtime that lacks one starts normally instead of refusing to launch.
 */
public final class JvmTuning {
    /** The launcher switches that decide which flags are added. */
    public static final class Options {
        final boolean pvp;
        final boolean cpvp;
        final boolean networkBoost;
        final boolean fastStartup;
        final boolean aggressive;

        public Options(boolean pvp, boolean cpvp, boolean networkBoost, boolean fastStartup, boolean aggressive) {
            this.pvp = pvp;
            this.cpvp = cpvp;
            this.networkBoost = networkBoost;
            this.fastStartup = fastStartup;
            this.aggressive = aggressive;
        }
    }

    private JvmTuning() {}

    /**
     * @param existing the arguments that are already on the command line (the player's own and the
     *                 launcher's), used to leave anything the player set alone
     * @return the flags to append, without duplicates
     */
    public static List<String> extraArgs(Options options, List<String> existing) {
        List<String> out = new ArrayList<>();

        if (options.pvp || options.cpvp) {
            // Later flags win: shorter GC pauses (less stutter mid-fight). Crystal fights spawn many
            // entities and particles per second, so their pause target is tighter.
            out.add(options.cpvp ? "-XX:MaxGCPauseMillis=15" : "-XX:MaxGCPauseMillis=25");
        }
        if (options.pvp || options.cpvp || options.networkBoost) {
            // Java tries IPv6 first on dual-stack hosts; a broken IPv6 route then costs seconds on connect.
            addOnce(out, "-Djava.net.preferIPv4Stack=true");
        }
        if (options.fastStartup || options.aggressive) {
            addOnce(out, "-XX:+IgnoreUnrecognizedVMOptions");
        }
        if (options.fastStartup) {
            // Do not verify the bytecode of Minecraft and mod classes (thousands of classes load at start).
            // BytecodeVerificationRemote is a diagnostic flag: the JVM refuses to start unless it is unlocked.
            addOnce(out, "-XX:+UnlockDiagnosticVMOptions");
            addOnce(out, "-XX:-BytecodeVerificationRemote");
            addOnce(out, "-Xshare:auto");
            // The metaspace threshold starts at about 21 MB, so loading a modpack triggers a string of full
            // collections ("Metadata GC Threshold") while classes load. A higher start avoids them.
            if (!hasPrefix(existing, "-XX:MetaspaceSize")) addOnce(out, "-XX:MetaspaceSize=256m");
        }
        if (options.fastStartup || options.aggressive) {
            // The JVM keeps a statistics file memory-mapped on storage and updates it constantly; on phone
            // flash a slow write can freeze every thread at a safepoint. Nothing on Android reads it.
            if (!hasPrefix(existing, "-XX:+UsePerfData") && !hasPrefix(existing, "-XX:-UsePerfData")) {
                addOnce(out, "-XX:-UsePerfData");
            }
        }
        if (options.aggressive) {
            // Maximum FPS mode: fewer JIT threads so the render thread keeps the fast cores,
            // and duplicate strings are merged to save heap.
            addOnce(out, "-XX:CICompilerCount=2");
            addOnce(out, "-XX:+UseStringDeduplication");
        }
        return out;
    }

    private static void addOnce(List<String> list, String arg) {
        if (!list.contains(arg)) list.add(arg);
    }

    private static boolean hasPrefix(List<String> args, String prefix) {
        if (args == null) return false;
        for (String arg : args) {
            if (arg.startsWith(prefix)) return true;
        }
        return false;
    }
}
