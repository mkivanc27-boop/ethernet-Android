package net.kdt.pojavlaunch.prefs.screens;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.SwitchPreference;
import androidx.preference.SwitchPreferenceCompat;

import net.kdt.pojavlaunch.PojavApplication;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.modloaders.modpacks.api.OptimizationModInstaller;
import net.kdt.pojavlaunch.prefs.CustomSeekBarPreference;
import net.kdt.pojavlaunch.prefs.DeviceProfile;
import net.kdt.pojavlaunch.utils.CleanupUtils;
import net.kdt.pojavlaunch.utils.DisplayBoost;
import net.kdt.pojavlaunch.utils.GameOptionsOptimizer;
import net.kdt.pojavlaunch.utils.LaunchAdvisor;
import net.kdt.pojavlaunch.utils.NetworkAdvice;
import net.kdt.pojavlaunch.utils.NetworkQuality;
import net.kdt.pojavlaunch.utils.QuickJoinUtils;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;
import net.kdt.pojavlaunch.value.launcherprofiles.LauncherProfiles;
import net.kdt.pojavlaunch.value.launcherprofiles.MinecraftProfile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Fragment for any settings video related
 */
public class LauncherPreferenceVideoFragment extends LauncherPreferenceFragment {
    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_video);
        int resolution = (int) (LauncherPreferences.PREF_SCALE_FACTOR_SAVED * 100);

        //Disable notch checking behavior on android 8.1 and below.
        requirePreference("ignoreNotch").setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && LauncherPreferences.PREF_NOTCH_SIZE > 0);

        CustomSeekBarPreference resolutionSeekbar = requirePreference("resolutionRatio",
                CustomSeekBarPreference.class);
        resolutionSeekbar.setSuffix(" %");

        // #724 bug fix
        if (resolution < 25) {
            resolutionSeekbar.setValue(100);
        } else {
            resolutionSeekbar.setValue(resolution);
        }

        // Sustained performance is only available since Nougat
        SwitchPreference sustainedPerfSwitch = requirePreference("sustainedPerformance",
                SwitchPreference.class);
        sustainedPerfSwitch.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N);
        sustainedPerfSwitch.setChecked(LauncherPreferences.PREF_SUSTAINED_PERFORMANCE_SAVED);

        requirePreference("alternate_surface", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_USE_ALTERNATE_SURFACE);
        requirePreference("force_vsync", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_FORCE_VSYNC);

        requirePreference("install_optimization_mods").setOnPreferenceClickListener(preference -> {
            installOptimizationMods();
            return true;
        });
        requirePreference("reapply_game_options").setOnPreferenceClickListener(preference -> {
            reapplyGameOptions();
            return true;
        });

        refreshFavoriteServers();
        ListPreference pickFavorite = requirePreference("pickFavoriteServer", ListPreference.class);
        pickFavorite.setOnPreferenceChangeListener((preference, value) -> {
            // The list itself keeps no selection, it only copies the choice into "Join a server on start"
            selectJoinServer(String.valueOf(value));
            return false;
        });

        ListPreference quickProfile = requirePreference("quickProfile", ListPreference.class);
        quickProfile.setEntries(new CharSequence[]{
                getString(R.string.profile_balanced), getString(R.string.profile_max_fps),
                getString(R.string.profile_pvp), getString(R.string.profile_cpvp)});
        quickProfile.setEntryValues(new CharSequence[]{"balanced", "max_fps", "pvp", "cpvp"});
        quickProfile.setOnPreferenceChangeListener((preference, value) -> {
            applyQuickProfile(String.valueOf(value));
            return false;
        });

        ListPreference refreshRate = requirePreference("refreshRate", ListPreference.class);
        refreshRate.setEntries(new CharSequence[]{
                getString(R.string.refresh_rate_auto), "60 Hz", "90 Hz", "120 Hz",
                getString(R.string.refresh_rate_max)});
        refreshRate.setEntryValues(new CharSequence[]{DisplayBoost.AUTO, "60", "90", "120", DisplayBoost.MAX});

        requirePreference("restore_game_options").setOnPreferenceClickListener(preference -> {
            restoreGameOptions();
            return true;
        });
        requirePreference("cleanup_game_folder").setOnPreferenceClickListener(preference -> {
            cleanGameFolder();
            return true;
        });
        requirePreference("ping_favorites").setOnPreferenceClickListener(preference -> {
            pingFavorites();
            return true;
        });
        requirePreference("find_region").setOnPreferenceClickListener(preference -> {
            findBestRegion();
            return true;
        });
        requirePreference("network_test").setOnPreferenceClickListener(preference -> {
            runNetworkTest();
            return true;
        });
        requirePreference("device_report").setOnPreferenceClickListener(preference -> {
            showDeviceReport();
            return true;
        });

        computeVisibility();
    }

    /** The valid favorite server addresses the player typed (comma/space separated, 8 max). */
    private List<String> readFavoriteServers() {
        String raw = getPreferenceManager().getSharedPreferences().getString("favoriteServers", "");
        List<String> valid = new ArrayList<>();
        if (raw != null) {
            for (String part : raw.split("[,;\\s]+")) {
                if (valid.size() >= 8) break;
                if (QuickJoinUtils.parseEndpoint(part) != null && !valid.contains(part.trim())) valid.add(part.trim());
            }
        }
        return valid;
    }

    /** Fills the favorite picker from the player's favorite list. */
    private void refreshFavoriteServers() {
        List<String> valid = readFavoriteServers();
        ListPreference pick = requirePreference("pickFavoriteServer", ListPreference.class);
        CharSequence[] items = valid.toArray(new CharSequence[0]);
        pick.setEntries(items);
        pick.setEntryValues(items);
        pick.setEnabled(!valid.isEmpty());
        requirePreference("ping_favorites").setEnabled(!valid.isEmpty());
    }

    /** Copies a server address into "Join a server on start". */
    private void selectJoinServer(String address) {
        requirePreference("quickJoinServer", EditTextPreference.class).setText(address);
        LauncherPreferences.PREF_QUICK_JOIN_SERVER = address;
        Toast.makeText(requireContext().getApplicationContext(),
                getString(R.string.favorite_server_selected, address), Toast.LENGTH_SHORT).show();
    }

    /** One tap presets: they only flip the existing switches, every value stays editable below. */
    private void applyQuickProfile(String id) {
        setSwitch("aggressiveFps", "max_fps".equals(id));
        setSwitch("pvpMode", "pvp".equals(id));
        setSwitch("cpvpMode", "cpvp".equals(id));
        setSwitch("fastStartup", true);
        setSwitch("networkBoost", true);
        setSwitch("threadBoost", true);
        MinecraftProfile profile = LauncherProfiles.getCurrentProfile();
        // let the options optimizer run again so the new profile reaches options.txt on the next start
        if (profile != null) GameOptionsOptimizer.resetMarker(Tools.getGameDirPath(profile));
        Toast.makeText(requireContext().getApplicationContext(), R.string.profile_applied, Toast.LENGTH_LONG).show();
    }

    private void setSwitch(String key, boolean on) {
        requirePreference(key, SwitchPreferenceCompat.class).setChecked(on);
    }

    private void restoreGameOptions() {
        final Context appContext = requireContext().getApplicationContext();
        MinecraftProfile profile = LauncherProfiles.getCurrentProfile();
        if (profile == null) return;
        File gameDir = Tools.getGameDirPath(profile);
        boolean ok = GameOptionsOptimizer.restoreBackup(gameDir);
        Toast.makeText(appContext, ok ? R.string.restore_options_done : R.string.restore_options_none,
                Toast.LENGTH_LONG).show();
    }

    private void cleanGameFolder() {
        final Context appContext = requireContext().getApplicationContext();
        MinecraftProfile profile = LauncherProfiles.getCurrentProfile();
        if (profile == null) return;
        final File gameDir = Tools.getGameDirPath(profile);
        PojavApplication.sExecutorService.execute(() -> {
            long freed = CleanupUtils.cleanGameFolder(gameDir);
            String megabytes = String.format(java.util.Locale.US, "%.1f", freed / 1048576.0);
            Tools.runOnUiThread(() -> Toast.makeText(appContext,
                    appContext.getString(R.string.cleanup_done, megabytes), Toast.LENGTH_LONG).show());
        });
    }

    /** Measures every favorite server and offers to join the fastest one. */
    private void pingFavorites() {
        final List<String> favorites = readFavoriteServers();
        final Context uiContext = requireContext();
        final Context appContext = uiContext.getApplicationContext();
        if (favorites.isEmpty()) {
            Toast.makeText(appContext, R.string.ping_favorites_none, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(appContext, R.string.ping_favorites_started, Toast.LENGTH_SHORT).show();
        PojavApplication.sExecutorService.execute(() -> {
            StringBuilder report = new StringBuilder();
            String best = null;
            long bestPing = Long.MAX_VALUE;
            for (String address : favorites) {
                String[] endpoint = QuickJoinUtils.parseEndpoint(address);
                if (endpoint == null) continue;
                long ping = LaunchAdvisor.measurePing(endpoint[0], Integer.parseInt(endpoint[1]));
                report.append(address).append("  ->  ");
                if (ping < 0) {
                    report.append(appContext.getString(R.string.ping_favorites_unreachable));
                } else {
                    report.append(ping).append(" ms");
                    if (ping < bestPing) {
                        bestPing = ping;
                        best = address;
                    }
                }
                report.append('\n');
            }
            final String message = report.toString();
            final String fastest = best;
            Tools.runOnUiThread(() -> {
                if (!isAdded()) return;
                AlertDialog.Builder builder = new AlertDialog.Builder(uiContext)
                        .setTitle(R.string.ping_favorites_title)
                        .setMessage(message)
                        .setNegativeButton(android.R.string.cancel, null);
                if (fastest != null) {
                    builder.setPositiveButton(R.string.ping_favorites_use_fastest,
                            (dialog, which) -> selectJoinServer(fastest));
                }
                builder.show();
            });
        });
    }

    /**
     * The server the player joins on start as {host, port}, or their first favorite when none is set.
     * @return null when there is no valid server address anywhere
     */
    private String[] joinTarget() {
        String[] endpoint = QuickJoinUtils.parseEndpoint(LauncherPreferences.PREF_QUICK_JOIN_SERVER);
        if (endpoint != null) return endpoint;
        List<String> favorites = readFavoriteServers();
        return favorites.isEmpty() ? null : QuickJoinUtils.parseEndpoint(favorites.get(0));
    }

    /**
     * Servers often publish regional addresses (eu.example.com, na.example.com ...). The distance to the
     * server is what decides ping, so this tests each one of them in parallel and offers the fastest.
     */
    private void findBestRegion() {
        final Context uiContext = requireContext();
        final Context appContext = uiContext.getApplicationContext();
        String[] endpoint = joinTarget();
        if (endpoint == null) {
            Toast.makeText(appContext, R.string.find_region_none, Toast.LENGTH_LONG).show();
            return;
        }
        final int port = Integer.parseInt(endpoint[1]);
        final List<String> hosts = QuickJoinUtils.regionCandidates(endpoint[0]);
        Toast.makeText(appContext, R.string.ping_favorites_started, Toast.LENGTH_SHORT).show();

        PojavApplication.sExecutorService.execute(() -> {
            final List<String[]> results = new ArrayList<>(); // {address, ping}
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Callable<Long>> jobs = new ArrayList<>();
                for (String host : hosts) jobs.add(() -> LaunchAdvisor.measurePing(host, port));
                // a name that resolves but never answers would cost 3 x 2.5 s, so the whole search is capped
                List<Future<Long>> futures = pool.invokeAll(jobs, 30, TimeUnit.SECONDS);
                for (int i = 0; i < hosts.size(); i++) {
                    long ping;
                    try {
                        ping = futures.get(i).get();
                    } catch (Exception e) {
                        ping = -1;
                    }
                    if (ping < 0) continue;
                    String address = port == 25565 ? hosts.get(i) : hosts.get(i) + ":" + port;
                    results.add(new String[]{address, Long.toString(ping)});
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                pool.shutdownNow();
            }
            Collections.sort(results, (a, b) -> Long.compare(Long.parseLong(a[1]), Long.parseLong(b[1])));

            Tools.runOnUiThread(() -> {
                if (!isAdded()) return;
                if (results.isEmpty()) {
                    Toast.makeText(appContext, R.string.find_region_nothing, Toast.LENGTH_LONG).show();
                    return;
                }
                StringBuilder report = new StringBuilder();
                for (String[] row : results) report.append(row[0]).append("  ->  ").append(row[1]).append(" ms\n");
                final String fastest = results.get(0)[0];
                new AlertDialog.Builder(uiContext)
                        .setTitle(R.string.find_region_title_result)
                        .setMessage(report.toString())
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.ping_favorites_use_fastest,
                                (dialog, which) -> selectJoinServer(fastest))
                        .show();
            });
        });
    }

    /**
     * Probes the join server about 20 times and shows the average ping, the jitter (how much it jumps
     * around), the packets that got no answer, and what on the phone's side could be improved.
     */
    private void runNetworkTest() {
        final Context uiContext = requireContext();
        final Context appContext = uiContext.getApplicationContext();
        final String[] endpoint = joinTarget();
        if (endpoint == null) {
            Toast.makeText(appContext, R.string.find_region_none, Toast.LENGTH_LONG).show();
            return;
        }
        final String host = endpoint[0];
        final int port = Integer.parseInt(endpoint[1]);
        final String address = port == 25565 ? host : host + ":" + port;
        Toast.makeText(appContext, R.string.net_test_running, Toast.LENGTH_LONG).show();

        PojavApplication.sExecutorService.execute(() -> {
            long[] samples = LaunchAdvisor.sampleLatency(host, port,
                    NetworkQuality.TEST_PROBES, NetworkQuality.TEST_INTERVAL_MS);
            final NetworkQuality.Summary summary = NetworkQuality.summarize(samples);
            final NetworkAdvice.Snapshot link = NetworkAdvice.snapshot(appContext);

            Tools.runOnUiThread(() -> {
                if (!isAdded()) return;
                StringBuilder text = new StringBuilder();
                if (summary.unreachable()) {
                    text.append(getString(R.string.net_test_unreachable, address));
                } else {
                    text.append(getString(R.string.net_test_result_body, address, summary.avg, summary.min,
                            summary.max, summary.jitter, summary.lost, summary.sent,
                            getString(ratingText(summary.rating)), describeLink(appContext, link)));
                }
                long measured = summary.unreachable() ? NetworkAdvice.PING_FAILED : summary.avg;
                boolean first = true;
                for (NetworkAdvice.Tip tip : NetworkAdvice.evaluate(link, measured, NetworkQuality.isUnstable(summary))) {
                    text.append(first ? "\n\n" : "\n").append("\u2022 ")
                            .append(getString(NetworkAdvice.messageFor(tip)));
                    first = false;
                }
                new AlertDialog.Builder(uiContext)
                        .setTitle(R.string.net_test_result_title)
                        .setMessage(text.toString())
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private static int ratingText(NetworkQuality.Rating rating) {
        switch (rating) {
            case GREAT: return R.string.net_rating_great;
            case GOOD: return R.string.net_rating_good;
            case OKAY: return R.string.net_rating_okay;
            default: return R.string.net_rating_bad;
        }
    }

    /** How the phone is connected, in a few words, e.g. "Wi-Fi 5 GHz, signal -52 dBm". */
    private static String describeLink(Context ctx, NetworkAdvice.Snapshot link) {
        if (link == null) return "?";
        if (link.vpn) return ctx.getString(R.string.net_link_vpn);
        if (link.onWifi) {
            String band = NetworkAdvice.bandLabel(link.wifiMhz);
            if (link.wifiRssi == 0 || band.isEmpty()) return ctx.getString(R.string.net_link_wifi);
            return ctx.getString(R.string.net_link_wifi_detail, band, link.wifiRssi);
        }
        if (link.onCellular) return ctx.getString(link.roaming ? R.string.net_link_roaming : R.string.net_link_mobile);
        return "?";
    }

    /** The refresh-rate setting in the player's language ("Automatic", "highest the screen supports", "60 Hz"). */
    private static String refreshRateLabel(Context ctx, String setting) {
        if (setting == null || DisplayBoost.AUTO.equals(setting)) return ctx.getString(R.string.refresh_rate_auto);
        if (DisplayBoost.MAX.equals(setting)) return ctx.getString(R.string.refresh_rate_max);
        return setting + " Hz";
    }

    /** "60, 90 Hz (now 90 Hz)" in the player's language; just the supported rates when the current one is unknown. */
    private String describeScreen() {
        String rates = DisplayBoost.describeModes(requireActivity());
        int now = DisplayBoost.currentRate(requireActivity());
        return now > 0 ? getString(R.string.device_report_screen, rates, now) : rates;
    }

    /** Shows what the launcher knows about this phone, handy when asking for help. */
    private void showDeviceReport() {
        Context ctx = requireContext();
        Context appContext = ctx.getApplicationContext();
        DeviceProfile.Tier tier = DeviceProfile.detectTier(ctx);
        String body = getString(R.string.device_report_body,
                Build.MANUFACTURER + " " + Build.MODEL,
                String.valueOf(Build.HARDWARE),
                Tools.getTotalDeviceMemory(ctx),
                Runtime.getRuntime().availableProcessors(),
                tier.name(),
                DeviceProfile.detectGpuFamily().name(),
                getString(DeviceProfile.isWeakGpu() ? R.string.device_report_yes : R.string.device_report_no),
                LauncherPreferences.PREF_RAM_ALLOCATION,
                (int) (LauncherPreferences.PREF_SCALE_FACTOR_SAVED * 100),
                describeScreen(),
                refreshRateLabel(appContext, LauncherPreferences.PREF_REFRESH_RATE),
                getString(LauncherPreferences.PREF_THREAD_BOOST ? R.string.device_report_yes : R.string.device_report_no),
                describeLink(appContext, NetworkAdvice.snapshot(appContext)));
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.device_report_title)
                .setMessage(body)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** Lets the options optimizer run again for the selected profile's game folder. */
    private void reapplyGameOptions() {
        final Context appContext = requireContext().getApplicationContext();
        MinecraftProfile profile = LauncherProfiles.getCurrentProfile();
        if (profile == null) return;
        GameOptionsOptimizer.resetMarker(Tools.getGameDirPath(profile));
        Toast.makeText(appContext, R.string.opt_options_reapply_done, Toast.LENGTH_LONG).show();
    }

    /** Reads "inheritsFrom" (the vanilla version) from a version json, or null if there is none. */
    private static String readInheritsFrom(String versionId) {
        try {
            File json = new File(Tools.DIR_HOME_VERSION + "/" + versionId + "/" + versionId + ".json");
            if (!json.isFile()) return null;
            JsonObject root = Tools.GLOBAL_GSON.fromJson(Tools.read(json), JsonObject.class);
            JsonElement inherits = root == null ? null : root.get("inheritsFrom");
            return inherits != null && inherits.isJsonPrimitive() ? inherits.getAsString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Downloads the performance mods for the selected profile's loader on a background thread. */
    private void installOptimizationMods() {
        final Context appContext = requireContext().getApplicationContext();
        MinecraftProfile profile = LauncherProfiles.getCurrentProfile();
        if (profile == null || profile.lastVersionId == null) {
            Toast.makeText(appContext, R.string.opt_mods_need_fabric, Toast.LENGTH_LONG).show();
            return;
        }
        OptimizationModInstaller.Target target = OptimizationModInstaller.parseTarget(
                profile.lastVersionId, readInheritsFrom(profile.lastVersionId));
        if (target == null) {
            Toast.makeText(appContext, R.string.opt_mods_need_fabric, Toast.LENGTH_LONG).show();
            return;
        }
        final File gameDir = Tools.getGameDirPath(profile);
        // Heavy multi-threaded mods only on devices that can afford them (not on budget chips)
        final boolean heavy = DeviceProfile.detectTier(appContext) != DeviceProfile.Tier.LOW
                && !DeviceProfile.isWeakGpu();
        final boolean pvp = LauncherPreferences.PREF_PVP_MODE;
        final boolean cpvp = LauncherPreferences.PREF_CPVP_MODE;
        final boolean aggressive = LauncherPreferences.PREF_AGGRESSIVE_FPS;
        Toast.makeText(appContext, R.string.opt_mods_started, Toast.LENGTH_SHORT).show();

        PojavApplication.sExecutorService.execute(() -> {
            String message;
            try {
                OptimizationModInstaller.Result result = OptimizationModInstaller.install(gameDir, target, heavy, pvp, cpvp, aggressive);
                message = appContext.getString(R.string.opt_mods_done,
                        result.installed.size(), result.skipped.size());
            } catch (Exception e) {
                message = appContext.getString(R.string.opt_mods_failed, String.valueOf(e.getMessage()));
            }
            final String finalMessage = message;
            Tools.runOnUiThread(() -> Toast.makeText(appContext, finalMessage, Toast.LENGTH_LONG).show());
        });
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String s) {
        super.onSharedPreferenceChanged(p, s);
        if ("favoriteServers".equals(s)) refreshFavoriteServers();
        computeVisibility();
    }

    private void computeVisibility(){
        requirePreference("force_vsync", SwitchPreferenceCompat.class)
                .setVisible(LauncherPreferences.PREF_USE_ALTERNATE_SURFACE);
    }
}
