package net.kdt.pojavlaunch.utils;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tells the player, before the game starts, about phone states that silently cut FPS
 * (battery saver, a hot phone, a low battery) and about network quality, and keeps Wi-Fi out of
 * power saving. Never changes game files or settings.
 */
public final class LaunchAdvisor {
    private static final String TAG = "LaunchAdvisor";
    private static final int PING_SAMPLES = 3;
    private static final int PING_TIMEOUT_MS = 2500;
    private static final int HIGH_PING_MS = 150;
    /** A latency test gives up when this many probes in a row found nobody home. */
    private static final int EARLY_STOP_PROBES = 3;
    /** Battery percentage at or under which many phones slow their CPU down. */
    private static final int LOW_BATTERY_PERCENT = 15;

    private static WifiManager.WifiLock sWifiLock;

    private LaunchAdvisor() {}

    /** Warns, in a single message, about phone states that silently cut FPS. */
    public static void warnIfThrottled(Context ctx) {
        List<String> lines = new ArrayList<>();
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            if (pm.isPowerSaveMode()) {
                lines.add(ctx.getString(R.string.advisor_power_save));
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) {
                lines.add(ctx.getString(R.string.advisor_thermal));
            }
        }
        if (isBatteryLow(ctx)) {
            lines.add(ctx.getString(R.string.advisor_battery_low));
        }
        if (!lines.isEmpty()) showText(ctx, joinLines(lines));
    }

    static boolean isLow(int level, int scale, int plugged) {
        if (level < 0 || scale <= 0) return false;
        return plugged == 0 && level * 100 / scale <= LOW_BATTERY_PERCENT;
    }

    private static boolean isBatteryLow(Context ctx) {
        try {
            Intent battery = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return false;
            return isLow(battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                    battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Network helpers for online play:
     * - holds a low latency Wi-Fi lock so the radio does not nap between packets (ping spikes);
     * - if a quick-join server is set, measures its approximate ping, optionally picks the faster of
     *   Wi-Fi and mobile data for it, and tells the player what could be improved.
     */
    public static void optimizeNetwork(Context ctx) {
        if (!LauncherPreferences.PREF_NETWORK_BOOST) return;
        final Context app = ctx.getApplicationContext();
        acquireWifiLock(app);
        final NetworkAdvice.Snapshot link = NetworkAdvice.snapshot(app);
        final String[] endpoint = QuickJoinUtils.parseEndpoint(LauncherPreferences.PREF_QUICK_JOIN_SERVER);
        if (endpoint == null) {
            // no server to measure: only things that hurt ping to any server are worth a message
            showText(ctx, withTips(app, null, link, NetworkAdvice.PING_UNKNOWN));
            return;
        }
        final String host = endpoint[0];
        final int port = Integer.parseInt(endpoint[1]);
        PojavApplication.sExecutorService.execute(() -> {
            if (LauncherPreferences.PREF_NETWORK_PICKER) {
                NetworkPicker.Result picked = NetworkPicker.pickAndBind(app, host, port);
                if (picked != null) {
                    // the picker already measured the ping on the network it chose
                    showText(ctx, picked.usingMobile
                            ? picked.message
                            : withTips(app, picked.message, link, picked.pingMs));
                    return;
                }
            }
            long ping = measurePing(host, port);
            final String headline;
            if (ping < 0) headline = app.getString(R.string.advisor_ping_failed);
            else if (ping >= HIGH_PING_MS) headline = app.getString(R.string.advisor_ping_high, ping);
            else headline = app.getString(R.string.advisor_ping, ping);
            showText(ctx, withTips(app, headline, link, ping < 0 ? NetworkAdvice.PING_FAILED : ping));
        });
    }

    /** The headline (may be null) followed by the tips that apply to this connection; null if both are empty. */
    private static String withTips(Context ctx, String headline, NetworkAdvice.Snapshot link, long pingMs) {
        List<String> lines = new ArrayList<>();
        if (headline != null) lines.add(headline);
        for (NetworkAdvice.Tip tip : NetworkAdvice.evaluate(link, pingMs, false)) {
            lines.add(ctx.getString(NetworkAdvice.messageFor(tip)));
        }
        return lines.isEmpty() ? null : joinLines(lines);
    }

    private static String joinLines(List<String> lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() > 0) text.append('\n');
            text.append(line);
        }
        return text.toString();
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

    /**
     * Connects to host:port over and over and records how long each connect took, for the
     * connection quality test. Gives up early when the first probes all fail.
     * @return one entry per probe: the time in milliseconds, or -1 when that probe failed
     */
    public static long[] sampleLatency(String host, int port, int count, long intervalMs) {
        long[] samples = new long[count];
        Arrays.fill(samples, -1);
        final InetAddress resolved;
        try {
            resolved = InetAddress.getByName(host);
        } catch (Exception e) {
            Log.d(TAG, "Could not resolve " + host + ": " + e);
            return samples;
        }
        int answered = 0;
        for (int i = 0; i < count; i++) {
            long start = System.nanoTime();
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(resolved, port), PING_TIMEOUT_MS);
                samples[i] = (System.nanoTime() - start) / 1_000_000L;
                answered++;
            } catch (Exception e) {
                Log.d(TAG, "Probe failed: " + e);
            }
            if (i + 1 == EARLY_STOP_PROBES && answered == 0) break; // nobody is home, do not make the player wait
            long wait = intervalMs - (System.nanoTime() - start) / 1_000_000L;
            if (wait > 0 && i < count - 1) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return samples;
    }

    private static void showText(Context ctx, String message) {
        if (message == null || message.isEmpty()) return;
        Tools.runOnUiThread(() -> Toast.makeText(ctx, message, Toast.LENGTH_LONG).show());
    }
}
