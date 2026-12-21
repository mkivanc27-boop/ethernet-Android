package net.kdt.pojavlaunch.utils;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import net.kdt.pojavlaunch.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Looks at how the phone is connected and says what is likely to hurt ping.
 *
 * The launcher cannot shorten the route to a server, but a few local things add a lot of delay and
 * jitter: a weak or crowded Wi-Fi band, a VPN and mobile roaming. Reading them needs the
 * ACCESS_NETWORK_STATE and ACCESS_WIFI_STATE permissions; when a permission is missing the snapshot is
 * simply null and no advice is given.
 */
public final class NetworkAdvice {
    /** Ping value meaning "there was no server to measure". */
    public static final long PING_UNKNOWN = -2;
    /** Ping value meaning "the server did not answer". */
    public static final long PING_FAILED = -1;
    /** From this ping up the player is told what could be improved. */
    static final long TIP_PING_MS = 70;
    /** Wi-Fi signal (dBm) at or below which the signal is called weak. */
    static final int WEAK_RSSI_DBM = -75;
    /** Without a ping to judge by, only a clearly bad signal is worth mentioning. */
    static final int VERY_WEAK_RSSI_DBM = -80;
    /** Never show more than this many tips at once. */
    static final int MAX_TIPS = 2;

    public enum Tip { VPN, WIFI_WEAK, ROAMING, WIFI_2G }

    /** How the phone is connected right now. Fields are 0 when unknown. */
    public static final class Snapshot {
        public final boolean onWifi;
        public final boolean onCellular;
        public final boolean vpn;
        public final boolean roaming;
        /** Wi-Fi channel frequency in MHz. */
        public final int wifiMhz;
        /** Wi-Fi signal strength in dBm (negative; closer to 0 is stronger). */
        public final int wifiRssi;

        public Snapshot(boolean onWifi, boolean onCellular, boolean vpn, boolean roaming, int wifiMhz, int wifiRssi) {
            this.onWifi = onWifi;
            this.onCellular = onCellular;
            this.vpn = vpn;
            this.roaming = roaming;
            this.wifiMhz = wifiMhz;
            this.wifiRssi = wifiRssi;
        }
    }

    private NetworkAdvice() {}

    /**
     * @param pingMs the measured ping, {@link #PING_FAILED} or {@link #PING_UNKNOWN}
     * @param unstable true when a quality test found jitter or lost packets even though the ping is low
     * @return at most {@link #MAX_TIPS} tips, most useful first
     */
    public static List<Tip> evaluate(Snapshot s, long pingMs, boolean unstable) {
        List<Tip> tips = new ArrayList<>();
        if (s == null) return tips;
        boolean unknown = pingMs == PING_UNKNOWN;
        boolean slow = pingMs == PING_FAILED || pingMs >= TIP_PING_MS || unstable;
        if (!slow && !unknown) return tips; // the connection is fine, say nothing
        int weakLimit = unknown ? VERY_WEAK_RSSI_DBM : WEAK_RSSI_DBM;

        if (s.vpn) tips.add(Tip.VPN);
        if (s.onWifi && s.wifiRssi != 0 && s.wifiRssi <= weakLimit) tips.add(Tip.WIFI_WEAK);
        if (s.onCellular && s.roaming) tips.add(Tip.ROAMING);
        // 2.4 GHz is only blamed when there is a measured problem: plenty of people play fine on it
        if (!unknown && s.onWifi && is24Ghz(s.wifiMhz)) tips.add(Tip.WIFI_2G);

        while (tips.size() > MAX_TIPS) tips.remove(tips.size() - 1);
        return tips;
    }

    static boolean is24Ghz(int mhz) {
        return mhz >= 2400 && mhz < 2500;
    }

    /** "2.4 GHz", "5 GHz" or "6 GHz"; empty when the frequency is unknown. */
    public static String bandLabel(int mhz) {
        if (is24Ghz(mhz)) return "2.4 GHz";
        if (mhz >= 4900 && mhz < 5900) return "5 GHz";
        if (mhz >= 5925 && mhz <= 7125) return "6 GHz";
        return "";
    }

    /** The message that explains a tip. */
    public static int messageFor(Tip tip) {
        switch (tip) {
            case VPN: return R.string.net_tip_vpn;
            case WIFI_WEAK: return R.string.net_tip_wifi_weak;
            case ROAMING: return R.string.net_tip_roaming;
            default: return R.string.net_tip_wifi_2g;
        }
    }

    /**
     * Reads the current connection.
     * @return null when it cannot be read (old Android, or a network permission is missing)
     */
    @SuppressWarnings("deprecation")
    public static Snapshot snapshot(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            Network active = cm.getActiveNetwork();
            if (active == null) return null;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) return null;

            boolean vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            boolean wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            boolean roaming = cellular && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING);

            int mhz = 0;
            int rssi = 0;
            if (wifi) {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm == null ? null : wm.getConnectionInfo();
                if (info != null) {
                    mhz = Math.max(0, info.getFrequency());
                    rssi = info.getRssi();
                    if (rssi <= -127) rssi = 0; // Android's "no signal" value
                }
            }
            return new Snapshot(wifi, cellular, vpn, roaming, mhz, rssi);
        } catch (RuntimeException e) {
            // SecurityException when ACCESS_NETWORK_STATE or ACCESS_WIFI_STATE is missing
            return null;
        }
    }
}
