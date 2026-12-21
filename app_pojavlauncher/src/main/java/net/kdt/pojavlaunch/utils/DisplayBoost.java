package net.kdt.pojavlaunch.utils;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Asks the display for a fixed refresh rate while the game is on screen.
 *
 * Many budget phones have a 90 Hz panel but a GPU that cannot hold 90 fps in Minecraft. Frames then land
 * unevenly between the refreshes and the game feels choppy; 60 Hz paces the same frames evenly.
 * This only sets the window's preferred display mode, which Android treats as a request: a rate forced in
 * the system settings still wins. Needs Android 6 or newer, does nothing on older versions.
 */
public final class DisplayBoost {
    private static final String TAG = "DisplayBoost";
    public static final String AUTO = "auto";
    public static final String MAX = "max";

    private DisplayBoost() {}

    /**
     * Chooses the display mode to request. Only modes with the same resolution as the current one are
     * considered, so the screen never changes size.
     * @param setting "auto", "max" or a rate in Hz such as "60"
     * @return the mode id to request, or -1 to leave the display alone
     */
    static int pickModeId(int[] ids, int[] widths, int[] heights, float[] rates, int currentId, String setting) {
        if (setting == null || AUTO.equals(setting) || ids == null || ids.length == 0) return -1;
        int current = indexOf(ids, currentId);
        if (current < 0) return -1;

        boolean wantMax = MAX.equals(setting);
        int target = 0;
        if (!wantMax) {
            try {
                target = Integer.parseInt(setting.trim());
            } catch (NumberFormatException e) {
                return -1;
            }
            if (target < 20 || target > 480) return -1;
        }

        int best = -1;
        for (int i = 0; i < ids.length; i++) {
            if (widths[i] != widths[current] || heights[i] != heights[current]) continue;
            if (best < 0 || isBetter(Math.round(rates[i]), Math.round(rates[best]), wantMax, target)) best = i;
        }
        return best < 0 ? -1 : ids[best];
    }

    private static boolean isBetter(int candidate, int best, boolean wantMax, int target) {
        if (wantMax) return candidate > best;
        int candidateGap = Math.abs(candidate - target);
        int bestGap = Math.abs(best - target);
        if (candidateGap != bestGap) return candidateGap < bestGap;
        return candidate > best; // equally close: take the higher rate
    }

    private static int indexOf(int[] ids, int id) {
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] == id) return i;
        }
        return -1;
    }

    /** "60, 90 Hz" from a list of refresh rates (duplicates and order do not matter). */
    static String formatRates(float[] rates) {
        List<Integer> distinct = new ArrayList<>();
        for (float rate : rates) {
            int rounded = Math.round(rate);
            if (!distinct.contains(rounded)) distinct.add(rounded);
        }
        Collections.sort(distinct);
        StringBuilder text = new StringBuilder();
        for (int rate : distinct) {
            if (text.length() > 0) text.append(", ");
            text.append(rate);
        }
        return text.append(" Hz").toString();
    }

    /** Requests the refresh rate on the game window. Safe to call from any thread. */
    @SuppressWarnings("deprecation")
    public static void apply(final Activity activity, final String setting) {
        if (activity == null || setting == null || AUTO.equals(setting)) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    Display display = activity.getWindowManager().getDefaultDisplay();
                    if (display == null) return;
                    Display.Mode[] modes = display.getSupportedModes();
                    Display.Mode current = display.getMode();
                    if (modes == null || modes.length == 0 || current == null) return;

                    int[] ids = new int[modes.length];
                    int[] widths = new int[modes.length];
                    int[] heights = new int[modes.length];
                    float[] rates = new float[modes.length];
                    for (int i = 0; i < modes.length; i++) {
                        ids[i] = modes[i].getModeId();
                        widths[i] = modes[i].getPhysicalWidth();
                        heights[i] = modes[i].getPhysicalHeight();
                        rates[i] = modes[i].getRefreshRate();
                    }
                    int id = pickModeId(ids, widths, heights, rates, current.getModeId(), setting);
                    if (id < 0) return;

                    Window window = activity.getWindow();
                    WindowManager.LayoutParams params = window.getAttributes();
                    if (params.preferredDisplayModeId == id) return;
                    params.preferredDisplayModeId = id;
                    window.setAttributes(params);
                    Log.i(TAG, "Asked for display mode " + id + " (setting " + setting + ")");
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not request the refresh rate", e);
                }
            }
        });
    }

    /** The refresh rates this screen supports at its current resolution, e.g. "60, 90 Hz", for the device report. */
    @SuppressWarnings("deprecation")
    public static String describeModes(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return "?";
        try {
            Display display = activity.getWindowManager().getDefaultDisplay();
            Display.Mode[] modes = display.getSupportedModes();
            Display.Mode current = display.getMode();
            if (modes == null || modes.length == 0 || current == null) return "?";
            List<Float> rates = new ArrayList<>();
            for (Display.Mode mode : modes) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()) {
                    rates.add(mode.getRefreshRate());
                }
            }
            float[] array = new float[rates.size()];
            for (int i = 0; i < array.length; i++) array[i] = rates.get(i);
            return formatRates(array);
        } catch (RuntimeException e) {
            return "?";
        }
    }

    /** The refresh rate the screen runs at right now, in Hz; 0 when it cannot be read. */
    @SuppressWarnings("deprecation")
    public static int currentRate(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return 0;
        try {
            Display display = activity.getWindowManager().getDefaultDisplay();
            Display.Mode current = display == null ? null : display.getMode();
            return current == null ? 0 : Math.round(current.getRefreshRate());
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
