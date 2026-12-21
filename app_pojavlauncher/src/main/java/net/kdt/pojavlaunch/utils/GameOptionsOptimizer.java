package net.kdt.pojavlaunch.utils;

import android.content.Context;
import android.util.Log;

import net.kdt.pojavlaunch.prefs.DeviceProfile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lowers costly Minecraft video options in a game folder's options.txt, once per folder.
 *
 * Safety rules:
 * - an option is only changed if it is missing or still has a stock value
 *   (a value the player picked on purpose is never touched);
 * - after the first run a marker file is written, so the player's later changes are never reverted;
 * - unknown lines in options.txt are preserved as they are.
 */
public final class GameOptionsOptimizer {
    private static final String TAG = "GameOptionsOptimizer";
    private static final String MARKER_NAME = ".launcher_options_optimized";

    static final class Rule {
        final String key;
        /** Value per tier: LOW, MID, HIGH. A null entry means "do not touch on this tier". */
        final String[] valueByTier;
        /** Values that count as "player never touched this", besides a missing key. */
        final String[] stockValues;

        Rule(String key, String[] valueByTier, String... stockValues) {
            this.key = key;
            this.valueByTier = valueByTier;
            this.stockValues = stockValues;
        }
    }

    private static final Rule[] RULES = new Rule[] {
            // 12 is vanilla, 2 comes from the options.txt bundled with the launcher
            new Rule("renderDistance",         new String[]{"4", "6", "7"}, "12", "2"),
            new Rule("simulationDistance",     new String[]{"4", "5", "6"}, "12"),
            // 0 = fast, 1 = fancy (1.16+), old versions use fancyGraphics instead
            new Rule("graphicsMode",           new String[]{"0", "0", null}, "1"),
            new Rule("fancyGraphics",          new String[]{"false", "false", null}, "true"),
            // 0 = all, 1 = decreased, 2 = minimal
            new Rule("particles",              new String[]{"2", "1", null}, "0"),
            new Rule("entityShadows",          new String[]{"false", "false", null}, "true"),
            new Rule("biomeBlendRadius",       new String[]{"0", "1", null}, "2"),
            new Rule("mipmapLevels",           new String[]{"0", "2", null}, "4"),
            new Rule("entityDistanceScaling",  new String[]{"0.5", "0.75", null}, "1.0"),
            // 1.16+ stores a quoted value ("true", "fast", "false"); older versions read it as a boolean,
            // where "fast" simply turns clouds off, which is still the cheaper choice
            new Rule("renderClouds",           new String[]{"\"false\"", "\"fast\"", null}, "\"true\"", "true"),
            // 1.21.5+: opaque leaves are much cheaper than the cutout ones
            new Rule("cutoutLeaves",           new String[]{"false", null, null}, "true"),
            // fewer screens and clicks between tapping Play and being in a world
            // (unknown keys are ignored by versions that do not have them)
            new Rule("skipMultiplayerWarning", new String[]{"true", "true", "true"}, "false"),
            new Rule("onboardAccessibility",   new String[]{"false", "false", "false"}, "true"),
            new Rule("joinedFirstServer",      new String[]{"true", "true", "true"}, "false"),
            new Rule("tutorialStep",           new String[]{"none", "none", "none"}, "movement"),
            // smooth lighting is one of the costliest settings on mobile GPUs
            // (1.16+ stores true/false; older versions read the same words as a boolean too)
            new Rule("ao",                     new String[]{"false", null, null}, "true", "2"),
            // 1.21.5+: fewer weather particles, no chunk fade-in animation
            new Rule("weatherRadius",          new String[]{"3", "5", null}, "10"),
            new Rule("chunkSectionFadeInTime", new String[]{"0.0", "0.0", null}, "0.75"),
            // full screen vignette overlay every frame
            new Rule("vignette",               new String[]{"false", "false", null}, "true"),
            // 1.21.2+ blurs the menu background every frame
            new Rule("menuBackgroundBlurriness", new String[]{"0", "0", null}, "5"),
            // OpenGL debug output makes the driver check and report every call; nothing on a phone reads it.
            // 0 turns the callback off (versions without the option ignore the line). Vanilla writes 1 or 3
            // depending on the version, and the option is not in the video menu, so both count as untouched.
            new Rule("glDebugVerbosity",       new String[]{"0", "0", "0"}, "1", "3"),
    };

    /**
     * PvP rules: lower input latency and remove camera effects that disturb aiming.
     * Only vanilla options, nothing a server can object to. Same value on every tier.
     */
    private static final Rule[] PVP_RULES = new Rule[] {
            new Rule("enableVsync",        new String[]{"false", "false", "false"}, "true"),
            new Rule("maxFps",             new String[]{"260", "260", "260"}, "120"),
            // 1.21.2+ hurt cam strength; older versions have no such key, the line is ignored
            new Rule("damageTiltStrength", new String[]{"0.0", "0.0", "0.0"}, "1.0"),
            // sprint/speed FOV change makes crosshair tracking harder
            new Rule("fovEffectScale",     new String[]{"0.0", "0.0", "0.0"}, "1.0"),
            new Rule("bobView",            new String[]{"false", "false", "false"}, "true"),
            new Rule("autoJump",           new String[]{"false", "false", "false"}, "true"),
            new Rule("particles",          new String[]{"2", "2", "2"}, "0"),
            new Rule("entityShadows",      new String[]{"false", "false", "false"}, "true"),
            // lightning flashes and portal/nausea warping blind or distort the screen mid-fight
            new Rule("hideLightningFlashes", new String[]{"true", "true", "true"}, "false"),
            new Rule("screenEffectScale",  new String[]{"0.0", "0.0", "0.0"}, "1.0"),
    };

    private static final String BACKUP_NAME = "options.txt.ethernet-backup";
    private static final String PVP_MARKER_NAME = ".launcher_pvp_optimized";

    private GameOptionsOptimizer() {}

    /** Applies the PvP rules once per game folder. @return changed option count or -1 */
    public static int applyPvpOnce(File gameDir) {
        if (gameDir == null) return -1;
        File marker = new File(gameDir, PVP_MARKER_NAME);
        if (marker.exists()) return -1;
        if (!gameDir.isDirectory() && !gameDir.mkdirs()) return -1;
        try {
            backupOnce(gameDir);
            int changed = apply(new File(gameDir, "options.txt"), PVP_RULES, 0);
            if (!marker.createNewFile()) Log.w(TAG, "Could not create marker " + marker);
            Log.i(TAG, "PvP mode changed " + changed + " option(s) in " + gameDir);
            return changed;
        } catch (IOException e) {
            Log.w(TAG, "Could not apply PvP options", e);
            return -1;
        }
    }

    /**
     * Applies the optimized options to gameDir/options.txt if that folder has not been optimized yet.
     * @return the number of options that were changed, or -1 if nothing was done
     */
    public static int applyOnce(Context ctx, File gameDir) {
        return applyOnce(ctx, gameDir, false);
    }

    /**
     * @param aggressive treat every device as the weakest tier (maximum FPS, lowest quality)
     */
    public static int applyOnce(Context ctx, File gameDir, boolean aggressive) {
        if (gameDir == null) return -1;
        File marker = new File(gameDir, MARKER_NAME);
        if (marker.exists()) return -1;
        if (!gameDir.isDirectory() && !gameDir.mkdirs()) return -1;

        DeviceProfile.Tier tier = aggressive || DeviceProfile.isWeakGpu()
                ? DeviceProfile.Tier.LOW : DeviceProfile.detectTier(ctx);
        int changed;
        try {
            backupOnce(gameDir);
            changed = apply(new File(gameDir, "options.txt"), tier.ordinal());
            if (!marker.createNewFile()) Log.w(TAG, "Could not create marker " + marker);
        } catch (IOException e) {
            Log.w(TAG, "Could not optimize options.txt", e);
            return -1;
        }
        Log.i(TAG, "Optimized " + changed + " option(s) for tier " + tier + " in " + gameDir);
        return changed;
    }

    /** Copies options.txt once, before the launcher first changes it, so the player can always go back. */
    static void backupOnce(File gameDir) {
        File options = new File(gameDir, "options.txt");
        File backup = new File(gameDir, BACKUP_NAME);
        if (!options.isFile() || backup.exists()) return;
        try {
            copy(options, backup);
        } catch (IOException e) {
            Log.w(TAG, "Could not back up options.txt", e);
        }
    }

    public static boolean hasBackup(File gameDir) {
        return gameDir != null && new File(gameDir, BACKUP_NAME).isFile();
    }

    /** Puts the options.txt from before the launcher's changes back. @return false when there is no backup */
    public static boolean restoreBackup(File gameDir) {
        if (!hasBackup(gameDir)) return false;
        try {
            copy(new File(gameDir, BACKUP_NAME), new File(gameDir, "options.txt"));
            return true;
        } catch (IOException e) {
            Log.w(TAG, "Could not restore options.txt", e);
            return false;
        }
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
    }

    /**
     * Forgets that a game folder was optimized, so the next launch applies the rules again.
     * Options the player changed on purpose are still kept.
     */
    public static boolean resetMarker(File gameDir) {
        if (gameDir == null) return false;
        boolean ok = true;
        for (String name : new String[]{MARKER_NAME, PVP_MARKER_NAME}) {
            File marker = new File(gameDir, name);
            if (marker.exists() && !marker.delete()) ok = false;
        }
        return ok;
    }

    /**
     * Writes the player's chosen FPS cap into options.txt (an explicit choice, so it always applies).
     * @param mode "off" does nothing, "unlimited" writes 260, otherwise the number of frames per second
     */
    public static void applyFpsLimit(File gameDir, String mode) throws IOException {
        if (gameDir == null || mode == null || "off".equals(mode)) return;
        String value = "unlimited".equals(mode) ? "260" : mode;
        try {
            Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return;
        }
        if (!gameDir.isDirectory() && !gameDir.mkdirs()) return;
        backupOnce(gameDir);
        File options = new File(gameDir, "options.txt");
        List<String> lines = readLines(options);
        boolean found = false;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("maxFps:")) {
                lines.set(i, "maxFps:" + value);
                found = true;
            }
        }
        if (!found) lines.add("maxFps:" + value);
        writeLines(options, lines);
    }

    /** Core logic, kept free of Android classes so it can be tested on a plain JVM. */
    static int apply(File optionsFile, int tierIndex) throws IOException {
        return apply(optionsFile, RULES, tierIndex);
    }

    static int apply(File optionsFile, Rule[] rules, int tierIndex) throws IOException {
        List<String> lines = readLines(optionsFile);
        Map<String, Integer> indexByKey = new HashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            int colon = lines.get(i).indexOf(':');
            if (colon > 0) indexByKey.put(lines.get(i).substring(0, colon), i);
        }

        int changed = 0;
        for (Rule rule : rules) {
            String target = rule.valueByTier[tierIndex];
            if (target == null) continue;

            Integer index = indexByKey.get(rule.key);
            if (index == null) {
                lines.add(rule.key + ":" + target);
                indexByKey.put(rule.key, lines.size() - 1);
                changed++;
                continue;
            }
            String current = lines.get(index).substring(rule.key.length() + 1).trim();
            if (isStock(current, rule.stockValues) && !sameValue(current, target)) {
                lines.set(index, rule.key + ":" + target);
                changed++;
            }
        }

        if (changed > 0) writeLines(optionsFile, lines);
        return changed;
    }

    private static boolean isStock(String current, String[] stockValues) {
        for (String stock : stockValues) {
            if (sameValue(current, stock)) return true;
        }
        return false;
    }

    private static boolean sameValue(String a, String b) {
        if (a.equalsIgnoreCase(b)) return true;
        try {
            return Math.abs(Double.parseDouble(a) - Double.parseDouble(b)) < 1e-6;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static List<String> readLines(File file) throws IOException {
        List<String> lines = new ArrayList<>();
        if (!file.exists()) return lines;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        }
        return lines;
    }

    private static void writeLines(File file, List<String> lines) throws IOException {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            for (String line : lines) writer.write(line + "\n");
        }
    }
}
