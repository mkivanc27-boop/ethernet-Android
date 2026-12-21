package net.kdt.pojavlaunch.utils;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.util.Log;

import net.kdt.pojavlaunch.R;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Experimental: when the phone has both Wi-Fi and mobile data, sends the game over whichever reaches
 * the player's server faster.
 *
 * Android uses Wi-Fi whenever it is connected, even when the route over mobile data is shorter, and it
 * keeps the mobile network switched off in the background. This asks for the mobile network, measures
 * the TCP connect time to the server over both, and, only when mobile data is clearly faster, binds the
 * whole process to it. The binding ends with the process (the launcher kills it when the game closes)
 * or when that network is lost. Mobile data may count against the player's plan, so this stays off
 * unless it is switched on, and every failure leaves the connection exactly as it was.
 * Needs the CHANGE_NETWORK_STATE permission.
 */
public final class NetworkPicker {
    private static final String TAG = "NetworkPicker";
    private static final int PROBES = 3;
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final long WAKE_MOBILE_TIMEOUT_S = 4;
    /** Mobile data has to win by at least this many milliseconds... */
    static final long MIN_GAIN_MS = 8;
    /** ...and by at least this share of the Wi-Fi time, or it is not worth the data use. */
    static final int MIN_GAIN_PERCENT = 15;

    public enum Choice { KEEP, MOBILE }

    /** What the picker decided, for the toast the player sees. */
    public static final class Result {
        public final String message;
        public final boolean usingMobile;
        /** Ping in milliseconds over the network that carries the game. */
        public final long pingMs;

        Result(String message, boolean usingMobile, long pingMs) {
            this.message = message;
            this.usingMobile = usingMobile;
            this.pingMs = pingMs;
        }
    }

    /** Keeps the mobile network request open while the process is bound to it. */
    private static ConnectivityManager.NetworkCallback sHolder;
    /** Read from the connectivity thread, written from the launch thread. */
    private static volatile Network sBound;

    private NetworkPicker() {}

    /**
     * Decides from the two measured times (milliseconds, -1 when the server did not answer).
     * Mobile data is chosen when Wi-Fi cannot reach the server but mobile can, or when it is clearly faster.
     */
    static Choice choose(long wifiMs, long mobileMs) {
        if (mobileMs < 0) return Choice.KEEP;
        if (wifiMs < 0) return Choice.MOBILE;
        long needed = Math.max(MIN_GAIN_MS, wifiMs * MIN_GAIN_PERCENT / 100);
        return wifiMs - mobileMs >= needed ? Choice.MOBILE : Choice.KEEP;
    }

    /**
     * Measures Wi-Fi and mobile data and binds the process to the mobile network when it is clearly faster.
     * Blocks for a few seconds, so call it from a background thread.
     * @return what happened, or null when there was nothing to compare or something went wrong
     */
    @SuppressWarnings("deprecation")
    public static synchronized Result pickAndBind(Context ctx, String host, int port) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null;
        final ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        MobileCallback callback = null;
        boolean keepCallback = false;
        try {
            Network wifi = findWifi(cm);
            if (wifi == null) return null; // not on Wi-Fi: mobile data is already what the game uses

            // Android keeps the mobile network down while Wi-Fi works, so it has to be requested
            MobileCallback request = new MobileCallback(cm);
            cm.requestNetwork(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), request);
            callback = request; // from here on the request is open and must be released
            if (!callback.ready.await(WAKE_MOBILE_TIMEOUT_S, TimeUnit.SECONDS) || callback.network == null) {
                return null; // mobile data is off or has no signal
            }
            Network mobile = callback.network;

            long wifiMs = measure(wifi, host, port);
            long mobileMs = measure(mobile, host, port);
            Log.i(TAG, "Wi-Fi " + wifiMs + " ms, mobile " + mobileMs + " ms");
            if (wifiMs < 0 && mobileMs < 0) return null;

            if (choose(wifiMs, mobileMs) == Choice.MOBILE) {
                cm.bindProcessToNetwork(mobile);
                sBound = mobile;
                sHolder = callback;
                keepCallback = true; // the request has to stay open or Android drops the mobile network
                return new Result(wifiMs < 0
                        ? ctx.getString(R.string.net_picker_mobile_only, mobileMs)
                        : ctx.getString(R.string.net_picker_mobile, mobileMs, wifiMs), true, mobileMs);
            }
            return new Result(mobileMs < 0
                    ? ctx.getString(R.string.net_picker_wifi_only, wifiMs)
                    : ctx.getString(R.string.net_picker_wifi, wifiMs, mobileMs), false, wifiMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (RuntimeException e) {
            // SecurityException (permission missing) and anything the vendor's firmware throws
            Log.w(TAG, "Network picking failed, connection left as it was", e);
            return null;
        } finally {
            if (callback != null && !keepCallback) {
                try {
                    cm.unregisterNetworkCallback(callback);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not release the mobile network request", e);
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static Network findWifi(ConnectivityManager cm) {
        Network[] networks = cm.getAllNetworks();
        if (networks == null) return null;
        for (Network network : networks) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null) continue;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                return network;
            }
        }
        return null;
    }

    /** Median TCP connect time to the server over one specific network, or -1. */
    private static long measure(Network network, String host, int port) {
        final InetAddress address;
        try {
            address = network.getAllByName(host)[0];
        } catch (Exception e) {
            return -1;
        }
        long[] times = new long[PROBES];
        int ok = 0;
        for (int i = 0; i < PROBES; i++) {
            try (Socket socket = network.getSocketFactory().createSocket()) {
                long start = System.nanoTime();
                socket.connect(new InetSocketAddress(address, port), CONNECT_TIMEOUT_MS);
                times[ok++] = (System.nanoTime() - start) / 1_000_000L;
            } catch (Exception e) {
                Log.d(TAG, "Probe failed: " + e);
            }
        }
        if (ok == 0) return -1;
        Arrays.sort(times, 0, ok);
        return times[ok / 2];
    }

    /** Holds the mobile network request and gives the process back to the system if that network goes away. */
    private static final class MobileCallback extends ConnectivityManager.NetworkCallback {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile Network network;
        private final ConnectivityManager manager;

        MobileCallback(ConnectivityManager manager) {
            this.manager = manager;
        }

        @Override
        public void onAvailable(Network available) {
            network = available;
            ready.countDown();
        }

        @Override
        public void onLost(Network lost) {
            try {
                if (lost.equals(sBound)) {
                    manager.bindProcessToNetwork(null);
                    sBound = null;
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not undo the network binding", e);
            }
        }
    }
}
