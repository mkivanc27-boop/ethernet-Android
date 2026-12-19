package net.kdt.pojavlaunch.utils;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.widget.Toast;

import net.kdt.pojavlaunch.PojavApplication;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;

/**
 * Tells the player, before the game starts, about phone states that silently cut FPS
 * (battery saver, a hot phone) and about network quality, and keeps Wi-Fi out of power saving.
 * Never changes game files or settings.
 */
public final class LaunchAdvisor {
    private static final String TAG = "LaunchAdvisor";
    private static final int PING_SAMPLES = 3;
    private static final int PING_TIMEOUT_MS = 2500;
    private static final int HIGH_PING_MS = 150;

    private static WifiManager.WifiLock sWifiLock;

    private LaunchAdvisor() {}

    public static void warnIfThrottled(Context ctx) {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        if (pm.isPowerSaveMode()) {
            show(ctx, R.string.advisor_power_save);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) {
            show(ctx, R.string.advisor_thermal);
        }
    }

    /**
     * Network helpers for online play:
     * - holds a low latency Wi-Fi lock so the radio does not nap between packets (ping spikes);
     * - if a quick-join server is set, measures its approximate ping and tells the player.
     */
    public static void optimizeNetwork(Context ctx) {
        if (!LauncherPreferences.PREF_NETWORK_BOOST) return;
        acquireWifiLock(ctx.getApplicationContext());
        final String[] endpoint = QuickJoinUtils.parseEndpoint(LauncherPreferences.PREF_QUICK_JOIN_SERVER);
        if (endpoint == null) return;
        PojavApplication.sExecutorService.execute(() -> {
            long ping = measurePing(endpoint[0], Integer.parseInt(endpoint[1]));
            if (ping < 0) show(ctx, R.string.advisor_ping_failed);
            else if (ping >= HIGH_PING_MS) showText(ctx, ctx.getString(R.string.advisor_ping_high, ping));
            else showText(ctx, ctx.getString(R.string.advisor_ping, ping));
        });
    }

    private static synchronized void acquireWifiLock(Context appContext) {
        if (sWifiLock != null && sWifiLock.isHeld()) return;
        try {
            WifiManager wifi = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) return;
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            sWifiLock = wifi.createWifiLock(mode, "EthernetLauncher:game");
            sWifiLock.setReferenceCounted(false);
            sWifiLock.acquire();
        } catch (SecurityException e) {
            // WAKE_LOCK permission missing from the manifest: the game still works, only the lock is skipped
            Log.w(TAG, "Could not hold the Wi-Fi lock", e);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not hold the Wi-Fi lock", e);
        }
    }

    /**
     * Median TCP connect time to host:port in milliseconds. This is close to the real round trip,
     * but it is not the in-game ping, so the UI says "about".
     * @return the time, or -1 when the server could not be reached
     */
    public static long measurePing(String host, int port) {
        long[] times = new long[PING_SAMPLES];
        int ok = 0;
        // resolve the name once, outside the timed part, so DNS never inflates the result
        final InetAddress resolved;
        try {
            resolved = InetAddress.getByName(host);
        } catch (Exception e) {
            Log.d(TAG, "Could not resolve " + host + ": " + e);
            return -1;
        }
        for (int i = 0; i < PING_SAMPLES; i++) {
            try (Socket socket = new Socket()) {
                long start = System.nanoTime();
                socket.connect(new InetSocketAddress(resolved, port), PING_TIMEOUT_MS);
                times[ok++] = (System.nanoTime() - start) / 1_000_000L;
            } catch (Exception e) {
                Log.d(TAG, "Ping sample failed: " + e);
            }
        }
        if (ok == 0) return -1;
        Arrays.sort(times, 0, ok);
        return times[ok / 2];
    }

    private static void show(Context ctx, int message) {
        Tools.runOnUiThread(() -> Toast.makeText(ctx, message, Toast.LENGTH_LONG).show());
    }

    private static void showText(Context ctx, String message) {
        Tools.runOnUiThread(() -> Toast.makeText(ctx, message, Toast.LENGTH_LONG).show());
    }
}
