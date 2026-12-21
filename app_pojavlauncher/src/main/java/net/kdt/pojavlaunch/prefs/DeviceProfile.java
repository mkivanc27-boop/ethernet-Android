package net.kdt.pojavlaunch.prefs;

import static android.os.Build.VERSION.SDK_INT;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import net.kdt.pojavlaunch.Architecture;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.Locale;

/**
 * Detects how strong the current device is and picks safe, performance oriented
 * first-run defaults (render resolution scale and JVM arguments).
 *
 * Only keys that the user has never touched are written, and only once, so every value
 * stays visible and editable in the normal settings screens.
 */
public final class DeviceProfile {
    private static final String TAG = "DeviceProfile";
    private static final String KEY_APPLIED = "deviceProfileApplied";
    /** Second stage: defaults of settings that were added after the first release, applied once. */
    private static final String KEY_APPLIED_V3 = "deviceProfileAppliedV3";

    public enum GpuFamily { MALI, ADRENO, UNKNOWN }

    public enum Tier {
        /** Old or very small devices: aggressive savings. */
        LOW(540),
        /** Typical mid-range phones (for example Helio G96 + Mali-G57): 720p class rendering. */
        MID(720),
        /** Flagship class devices: keep the full 1080p class. */
        HIGH(1080);

        /** Target length (in pixels) of the shortest screen side that the game renders at. */
        public final int targetShortSide;

        Tier(int targetShortSide) {
            this.targetShortSide = targetShortSide;
        }
    }

    /**
     * Shared G1 tuning for short pauses. AlwaysPreTouch is deliberately left out
     * because it commits the whole heap at start, which is bad on phones with 6 GB or less.
     */
    private static final String JVM_ARGS_BALANCED =
            "-XX:+UnlockExperimentalVMOptions "
            + "-XX:+UseG1GC "
            + "-XX:+ParallelRefProcEnabled "
            + "-XX:MaxGCPauseMillis=50 "
            + "-XX:+DisableExplicitGC "
            + "-XX:G1NewSizePercent=20 "
            + "-XX:G1MaxNewSizePercent=30 "
            + "-XX:G1ReservePercent=15 "
            + "-XX:InitiatingHeapOccupancyPercent=15";

    /** Render height used on weak GPUs: 648 is 60% of a 1080p panel. */
    static final int WEAK_GPU_SHORT_SIDE = 648;

    private DeviceProfile() {}

    /** Guess the GPU vendor family from SoC information. */
    public static GpuFamily detectGpuFamily() {
        String manufacturer = "";
        if (SDK_INT >= Build.VERSION_CODES.S && Build.SOC_MANUFACTURER != null) {
            manufacturer = Build.SOC_MANUFACTURER.toLowerCase(Locale.ROOT);
        }
        String hardware = (Build.HARDWARE == null ? "" : Build.HARDWARE).toLowerCase(Locale.ROOT);
        String board = (Build.BOARD == null ? "" : Build.BOARD).toLowerCase(Locale.ROOT);

        if (manufacturer.contains("qualcomm") || hardware.equals("qcom")) {
            return GpuFamily.ADRENO;
        }
        if (manufacturer.contains("mediatek") || manufacturer.contains("unisoc")
                || manufacturer.contains("spreadtrum") || manufacturer.contains("hisilicon")
                || hardware.startsWith("mt") || board.startsWith("mt")
                || hardware.startsWith("ums") || hardware.startsWith("kirin")) {
            return GpuFamily.MALI;
        }
        // Samsung and Google ship both Mali and non-Mali GPUs, so they are not guessed.
        return GpuFamily.UNKNOWN;
    }

    /**
     * Budget MediaTek chips with a small Mali GPU (Helio G80/G85/G88/G90/G95/G96 and similar,
     * for example the Redmi Note 11S). They are fine for the CPU side of the game but the GPU
     * is the bottleneck, so they get a lower render resolution and lighter game options.
     */
    public static boolean isWeakGpu() {
        String hardware = (Build.HARDWARE == null ? "" : Build.HARDWARE).toLowerCase(Locale.ROOT);
        String board = (Build.BOARD == null ? "" : Build.BOARD).toLowerCase(Locale.ROOT);
        return isWeakMediatek(hardware) || isWeakMediatek(board);
    }

    static boolean isWeakMediatek(String id) {
        // Helio G-series model numbers: 6769 (G80/G85), 6768 (G70/G88), 6785 (G90/G95),
        // 6781 (G96), 6765/6762 (G35/P22), 6771 (P60). Dimensity chips are not listed.
        String[] weak = {"mt6765", "mt6762", "mt6768", "mt6769", "mt6771", "mt6781", "mt6785"};
        for (String prefix : weak) {
            if (id.startsWith(prefix)) return true;
        }
        return false;
    }

    /** Rate the device from memory, core count, Android version, and GPU family. */
    public static Tier detectTier(Context ctx) {
        int ramMb = Tools.getTotalDeviceMemory(ctx);
        int cores = Runtime.getRuntime().availableProcessors();
        GpuFamily gpu = detectGpuFamily();

        if (SDK_INT < Build.VERSION_CODES.O || ramMb < 4096 || cores < 8) return Tier.LOW;
        // Mid-range Mali parts (Helio, Unisoc, entry Exynos) are the main bottleneck, so cap them.
        if (gpu == GpuFamily.MALI) return Tier.MID;
        if (ramMb >= 7168 && gpu == GpuFamily.ADRENO) return Tier.HIGH;
        return Tier.MID;
    }

    /** True when the CPU cores do not all share the same maximum frequency (big.LITTLE layouts). */
    public static boolean hasHeterogeneousCores() {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        int cores = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < cores; i++) {
            long freq = readMaxFrequency(i);
            if (freq <= 0) continue; // unreadable on this device
            min = Math.min(min, freq);
            max = Math.max(max, freq);
        }
        return max > min;
    }

    private static long readMaxFrequency(int core) {
        File file = new File("/sys/devices/system/cpu/cpu" + core + "/cpufreq/cpuinfo_max_freq");
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            return line == null ? -1 : Long.parseLong(line.trim());
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
    }

    /** Resolution scale in percent, rounded up to the seekbar step used by the settings screen. */
    public static int recommendedResolutionPercent(Context ctx, Tier tier) {
        DisplayMetrics metrics = ctx.getResources().getDisplayMetrics();
        int shortSide = Math.min(metrics.widthPixels, metrics.heightPixels);
        int target = tier.targetShortSide;
        // A weak GPU cannot keep up with 720p even when the rest of the phone can
        if (isWeakGpu()) target = Math.min(target, WEAK_GPU_SHORT_SIDE);
        if (shortSide <= target) return 100;

        float ratio = 100f * target / shortSide;
        int step = ctx.getResources().getInteger(R.integer.resolution_seekbar_increment);
        int percent = (int) (Math.ceil(ratio / step) * step);
        return Math.max(step, Math.min(100, percent));
    }

    public static String recommendedJavaArgs(Tier tier) {
        return recommendedJavaArgs(tier, Runtime.getRuntime().availableProcessors());
    }

    /**
     * Balanced G1 flags plus GC thread counts. Letting the collector spawn a thread per core
     * puts GC work on the slow cores of big.LITTLE chips and steals time from the render thread.
     */
    static String recommendedJavaArgs(Tier tier, int cores) {
        int parallel = Math.max(2, Math.min(4, cores / 2));
        if (isWeakGpu()) parallel = 2; // these chips have only two fast cores, keep GC off the rest
        int concurrent = Math.max(1, parallel / 2);
        return JVM_ARGS_BALANCED
                + " -XX:ParallelGCThreads=" + parallel
                + " -XX:ConcGCThreads=" + concurrent;
    }

    /**
     * Default heap size in MB. The launcher's stock default is 2 GB even on 12 GB phones,
     * which makes modded worlds stutter from constant garbage collection.
     * @return the recommended size, or 0 to keep the launcher's own default
     */
    static int recommendedRamMb(int totalRamMb, Tier tier, boolean is32Bit) {
        if (is32Bit || tier == Tier.LOW) return 0;
        if (totalRamMb >= 11264) return 4096;
        if (totalRamMb >= 7168) return 3072;
        return 0; // 6 GB phones keep 2 GB, the system needs the rest
    }

    /** MobileGlues shader cache size in MB: a bigger cache avoids recompiling shaders (stutter). */
    static int recommendedShaderCacheMb(Tier tier) {
        return tier == Tier.LOW ? 128 : 512;
    }

    /**
     * Screen refresh rate to ask for: budget chips with a small GPU cannot hold 90 Hz in Minecraft, and
     * frames then land unevenly. A steady 60 Hz paces them evenly. Everything else leaves it to the system.
     */
    static String recommendedRefreshRate(boolean weakGpu) {
        return weakGpu ? "60" : "auto";
    }

    /**
     * Writes the recommended values for settings the user has not set yet.
     * Runs only on the first launch of the preferences. Settings that were added in later releases get
     * their defaults once, on the first launch after the update.
     */
    public static void applyFirstRunDefaults(Context ctx, SharedPreferences prefs) {
        applyBaseDefaults(ctx, prefs);
        applyV3Defaults(prefs);
    }

    private static void applyV3Defaults(SharedPreferences prefs) {
        if (prefs.getBoolean(KEY_APPLIED_V3, false)) return;
        SharedPreferences.Editor editor = prefs.edit();
        if (!prefs.contains("refreshRate")) {
            editor.putString("refreshRate", recommendedRefreshRate(isWeakGpu()));
        }
        editor.putBoolean(KEY_APPLIED_V3, true);
        editor.apply();
    }

    private static void applyBaseDefaults(Context ctx, SharedPreferences prefs) {
        if (prefs.getBoolean(KEY_APPLIED, false)) return;

        Tier tier = detectTier(ctx);
        SharedPreferences.Editor editor = prefs.edit();

        if (!prefs.contains("resolutionRatio")) {
            editor.putInt("resolutionRatio", recommendedResolutionPercent(ctx, tier));
        }
        // Pin the render thread to the fastest core on big.LITTLE chips (for example 2x A76 + 6x A55)
        if (!prefs.contains("bigCoreAffinity") && tier != Tier.LOW && hasHeterogeneousCores()) {
            editor.putBoolean("bigCoreAffinity", true);
        }
        // Budget chips throttle after a few minutes; steady clocks beat short bursts
        if (isWeakGpu() && !prefs.contains("sustainedPerformance")) {
            editor.putBoolean("sustainedPerformance", true);
        }
        int ramMb = recommendedRamMb(Tools.getTotalDeviceMemory(ctx), tier, Architecture.is32BitsDevice());
        if (ramMb > 0 && !prefs.contains("allocation")) {
            editor.putInt("allocation", ramMb);
        }
        if (!prefs.contains("mg_renderer_setting_glsl_cache_size")) {
            editor.putString("mg_renderer_setting_glsl_cache_size",
                    Integer.toString(recommendedShaderCacheMb(tier)));
        }
        String currentArgs = prefs.getString("javaArgs", "");
        if (currentArgs == null || currentArgs.trim().isEmpty()) {
            editor.putString("javaArgs", recommendedJavaArgs(tier));
        }
        editor.putBoolean(KEY_APPLIED, true);
        editor.apply();

        Log.i(TAG, "Applied first-run profile: tier=" + tier + ", gpu=" + detectGpuFamily()
                + ", hardware=" + Build.HARDWARE + ", ramMb=" + Tools.getTotalDeviceMemory(ctx));
    }
}
