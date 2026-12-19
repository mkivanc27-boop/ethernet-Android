package net.kdt.pojavlaunch.modloaders.modpacks.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Downloads a curated set of performance mods from Modrinth into a Fabric game folder.
 *
 * It never deletes anything: if a mod that looks like the same one is already present in the
 * mods folder, that mod is skipped so two versions are never loaded together.
 * Needs network access, so it must be called from a background thread.
 */
public final class OptimizationModInstaller {
    /** Fabric/Quilt: Modrinth project slugs, ordered by how much FPS they usually bring on weak GPUs. */
    public static final String[] DEFAULT_PROJECTS = {
            "sodium",         // renderer rewrite
            "lithium",        // game logic / tick optimizations
            "ferrite-core",   // lower memory use
            "modernfix",      // faster loading, less memory
            "entityculling",  // skips drawing hidden entities
            "immediatelyfast" // faster immediate-mode rendering
    };

    /** Fabric/Quilt: extra mods installed on top of the defaults (missing ones are just skipped). */
    public static final String[] EXTRA_FABRIC_PROJECTS = {
            "sodium-extra",     // fine grained toggles (animations, particles, fog...)
            "moreculling",      // culls more hidden block faces and entities
            "badoptimizations", // many small client side optimizations
            "scalablelux",      // much faster light engine
            "noisium",          // faster world generation
            "cull-less-leaves", // cheaper leaves
            "memoryleakfix"     // fixes known memory leaks, less GC pressure
    };

    /** Fabric/Quilt: heavy multi-threaded mods, only worth it on strong devices or aggressive mode. */
    public static final String[] HEAVY_FABRIC_PROJECTS = {
            "c2me-fabric"       // multi-threaded chunk loading and generation
    };

    /**
     * Fabric/Quilt, PvP mode: legit client side quality of life that most servers allow.
     * AxolotlClient brings a CPS counter, keystrokes, armor/potion HUD, low fire and hit color.
     */
    public static final String[] PVP_FABRIC_PROJECTS = {
            "axolotlclient",
            "better-ping-display-fabric",
            "zoomify",          // adjustable zoom for spotting players at range (allowed on most servers)
            "appleskin",        // shows food/saturation values on the hunger bar
            "modmenu"           // one place to see and configure all installed mods
    };

    /**
     * Fabric/Quilt, crystal PvP mode: client side HUD only. Inventory HUD+ shows how many totems,
     * crystals and obsidian you carry without opening the inventory. It automates nothing.
     */
    public static final String[] CPVP_FABRIC_PROJECTS = {
            "inventory-hud-plus"
    };

    /**
     * Fabric/Quilt, Maximum FPS mode: extra client side savers (missing ones are just skipped).
     * Exordium caches the HUD so it is not redrawn every frame, Krypton speeds up networking,
     * Smooth Boot lowers the priority of loading threads, FastQuit leaves worlds instantly.
     */
    public static final String[] AGGRESSIVE_FABRIC_PROJECTS = {
            "exordium",
            "krypton",
            "smoothboot-reloaded",
            "fastquit"
    };

    /** Forge and NeoForge: Embeddium is the Sodium port. */
    public static final String[] FORGE_PROJECTS = {
            "embeddium",
            "ferrite-core",
            "modernfix",
            "entityculling",
            "immediatelyfast"
    };

    private static final String API_BASE = "https://api.modrinth.com/v2";

    /** Describes which mod loader and Minecraft version a profile uses. */
    public static final class Target {
        /** Modrinth loader name: fabric, forge or neoforge. */
        public final String loader;
        public final String mcVersion;

        Target(String loader, String mcVersion) {
            this.loader = loader;
            this.mcVersion = mcVersion;
        }
    }

    public static final class Result {
        public final List<String> installed = new ArrayList<>();
        public final List<String> skipped = new ArrayList<>();
    }

    private OptimizationModInstaller() {}

    /**
     * Reads a Fabric version id such as "fabric-loader-0.16.9-1.21.1".
     * @return the target, or null for vanilla and other loaders
     */
    @Nullable
    public static Target parseTarget(@Nullable String versionId) {
        return parseTarget(versionId, null);
    }

    /**
     * Works out the loader and Minecraft version of a profile.
     * @param versionId the profile's version id, for example "fabric-loader-0.16.9-1.21.1",
     *                  "quilt-loader-0.26.0-1.21.1", "neoforge-21.1.77" or "1.20.1-forge-47.2.0"
     * @param inheritsFrom the vanilla version from the version json ("inheritsFrom"), or null.
     *                     Needed for Forge and NeoForge because their ids do not hold it reliably.
     * @return the target, or null for vanilla and unsupported loaders
     */
    @Nullable
    public static Target parseTarget(@Nullable String versionId, @Nullable String inheritsFrom) {
        if (versionId == null) return null;
        String lower = versionId.toLowerCase(Locale.ROOT);
        String loader;
        if (lower.startsWith("fabric-loader-") || lower.startsWith("quilt-loader-")) {
            // Quilt runs Fabric mods
            loader = "fabric";
            String rest = versionId.substring(versionId.indexOf("loader-") + "loader-".length());
            int dash = rest.indexOf('-');
            if (dash >= 0 && dash < rest.length() - 1) {
                return new Target(loader, rest.substring(dash + 1));
            }
        } else if (lower.contains("neoforge")) {
            loader = "neoforge";
        } else if (lower.contains("forge")) {
            loader = "forge";
        } else {
            return null;
        }
        if (inheritsFrom == null || inheritsFrom.trim().isEmpty()) return null;
        return new Target(loader, inheritsFrom.trim());
    }

    /**
     * Picks the project list for a target.
     * @param heavy include the heavy multi-threaded mods (strong devices only)
     * @param pvp include the PvP quality of life mods (Fabric and Quilt only)
     */
    @NonNull
    public static String[] projectsFor(@NonNull Target target, boolean heavy, boolean pvp) {
        return projectsFor(target, heavy, pvp, false);
    }

    /** @param cpvp include the crystal PvP HUD mods too (implies the PvP mods) */
    @NonNull
    public static String[] projectsFor(@NonNull Target target, boolean heavy, boolean pvp, boolean cpvp) {
        return projectsFor(target, heavy, pvp, cpvp, false);
    }

    /** @param aggressive include the Maximum FPS mode extras (Fabric and Quilt only) */
    @NonNull
    public static String[] projectsFor(@NonNull Target target, boolean heavy, boolean pvp, boolean cpvp, boolean aggressive) {
        pvp = pvp || cpvp;
        if (!"fabric".equals(target.loader)) return FORGE_PROJECTS;
        List<String> projects = new ArrayList<>();
        Collections.addAll(projects, DEFAULT_PROJECTS);
        Collections.addAll(projects, EXTRA_FABRIC_PROJECTS);
        if (heavy) Collections.addAll(projects, HEAVY_FABRIC_PROJECTS);
        if (pvp) Collections.addAll(projects, PVP_FABRIC_PROJECTS);
        if (cpvp) Collections.addAll(projects, CPVP_FABRIC_PROJECTS);
        if (aggressive) Collections.addAll(projects, AGGRESSIVE_FABRIC_PROJECTS);
        return projects.toArray(new String[0]);
    }

    /** Installs the performance mods (and their required dependencies) for the target's loader. */
    @NonNull
    public static Result install(@NonNull File gameDir, @NonNull Target target, boolean heavy, boolean pvp) throws IOException {
        return install(gameDir, target, heavy, pvp, false);
    }

    @NonNull
    public static Result install(@NonNull File gameDir, @NonNull Target target, boolean heavy, boolean pvp, boolean cpvp) throws IOException {
        return install(gameDir, target, heavy, pvp, cpvp, false);
    }

    @NonNull
    public static Result install(@NonNull File gameDir, @NonNull Target target, boolean heavy, boolean pvp, boolean cpvp, boolean aggressive) throws IOException {
        return install(gameDir, target, projectsFor(target, heavy, pvp, cpvp, aggressive), new ApiHandler(API_BASE));
    }

    @NonNull
    static Result install(File gameDir, Target target, String[] projects, ApiHandler api) throws IOException {
        File modsDir = new File(gameDir, "mods");
        if (!modsDir.isDirectory() && !modsDir.mkdirs()) {
            throw new IOException("Cannot create " + modsDir);
        }
        Set<String> existingKeys = existingModKeys(modsDir);

        Result result = new Result();
        ArrayDeque<String> pending = new ArrayDeque<>();
        for (String project : projects) pending.add(project);
        Set<String> seenProjects = new HashSet<>();
        ModDownloader downloader = new ModDownloader(modsDir);
        int queued = 0;

        while (!pending.isEmpty()) {
            String projectRef = pending.poll();
            JsonObject version = findVersion(api, projectRef, target);
            if (version == null) {
                result.skipped.add(projectRef + " (no compatible version)");
                continue;
            }
            String projectId = stringOf(version.get("project_id"));
            if (projectId != null && !seenProjects.add(projectId)) continue;

            JsonObject file = primaryFile(version);
            if (file == null) {
                result.skipped.add(projectRef + " (no file)");
                continue;
            }
            String rawName = stringOf(file.get("filename"));
            String url = stringOf(file.get("url"));
            String fileName = rawName == null ? "" : new File(rawName).getName();
            if (url == null || fileName.isEmpty()) {
                result.skipped.add(projectRef + " (bad file info)");
                continue;
            }

            // Required dependencies are resolved even when this mod itself is skipped
            queueRequiredDependencies(version, pending);

            String key = modKey(fileName);
            if (!key.isEmpty() && !new File(modsDir, fileName).exists() && existingKeys.contains(key)) {
                result.skipped.add(projectRef + " (already installed)");
                continue;
            }
            if (!key.isEmpty()) existingKeys.add(key);

            String sha1 = null;
            JsonElement hashes = file.get("hashes");
            if (hashes != null && hashes.isJsonObject()) sha1 = stringOf(hashes.getAsJsonObject().get("sha1"));
            JsonElement size = file.get("size");
            downloader.submitDownload(size != null && size.isJsonPrimitive() ? size.getAsInt() : 0,
                    fileName, sha1, url);
            result.installed.add(fileName);
            queued++;
        }

        if (queued > 0) downloader.awaitFinish((curr, max) -> {});
        return result;
    }

    @Nullable
    private static JsonObject findVersion(ApiHandler api, String projectRef, Target target) {
        HashMap<String, Object> query = new HashMap<>();
        query.put("loaders", "[\"" + target.loader + "\"]");
        query.put("game_versions", "[\"" + target.mcVersion + "\"]");
        JsonArray versions;
        try {
            versions = api.get("project/" + projectRef + "/version", query, JsonArray.class);
        } catch (RuntimeException e) {
            return null;
        }
        if (versions == null || versions.size() == 0) return null;

        // The API lists newest first; prefer the newest stable release
        for (JsonElement element : versions) {
            JsonObject version = element.getAsJsonObject();
            if ("release".equals(stringOf(version.get("version_type")))) return version;
        }
        return versions.get(0).getAsJsonObject();
    }

    @Nullable
    private static JsonObject primaryFile(JsonObject version) {
        JsonElement filesElement = version.get("files");
        if (filesElement == null || !filesElement.isJsonArray()) return null;
        JsonArray files = filesElement.getAsJsonArray();
        if (files.size() == 0) return null;
        for (JsonElement element : files) {
            JsonObject file = element.getAsJsonObject();
            JsonElement primary = file.get("primary");
            if (primary != null && primary.isJsonPrimitive() && primary.getAsBoolean()) return file;
        }
        return files.get(0).getAsJsonObject();
    }

    private static void queueRequiredDependencies(JsonObject version, ArrayDeque<String> pending) {
        JsonElement dependenciesElement = version.get("dependencies");
        if (dependenciesElement == null || !dependenciesElement.isJsonArray()) return;
        for (JsonElement element : dependenciesElement.getAsJsonArray()) {
            JsonObject dependency = element.getAsJsonObject();
            if (!"required".equals(stringOf(dependency.get("dependency_type")))) continue;
            String dependencyProject = stringOf(dependency.get("project_id"));
            if (dependencyProject != null) pending.add(dependencyProject);
        }
    }

    /** Keys of the mods that are already in the folder, used to avoid loading duplicates. */
    private static Set<String> existingModKeys(File modsDir) {
        Set<String> keys = new HashSet<>();
        File[] files = modsDir.listFiles();
        if (files == null) return keys;
        for (File file : files) {
            String name = file.getName().toLowerCase(Locale.ROOT);
            if (name.endsWith(".jar") || name.endsWith(".jar.disabled")) keys.add(modKey(name));
        }
        return keys;
    }

    /**
     * Turns a file name into a loader independent mod name, so "sodium-0.6.0.jar" and
     * "Sodium-Fabric-0.6.1+mc1.21.jar" both become "sodium", while "sodium-extra-..." stays apart.
     * Name parts are read until the first part that looks like a version number.
     */
    static String modKey(String fileName) {
        String name = fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".disabled")) name = name.substring(0, name.length() - ".disabled".length());
        if (name.endsWith(".jar")) name = name.substring(0, name.length() - ".jar".length());
        StringBuilder key = new StringBuilder();
        for (String part : name.split("[-_+ ]+")) {
            if (part.isEmpty()) continue;
            if (Character.isDigit(part.charAt(0))) break;
            if (part.matches("(mc|v)\\d.*")) break;
            if (LOADER_WORDS.contains(part)) continue;
            key.append(part);
        }
        return key.toString().replaceAll("[^a-z0-9]", "");
    }

    private static final Set<String> LOADER_WORDS = new HashSet<>(
            java.util.Arrays.asList("fabric", "forge", "neoforge", "quilt", "mod"));

    @Nullable
    private static String stringOf(@Nullable JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) return null;
        return element.getAsString();
    }
}
