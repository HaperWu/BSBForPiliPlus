package io.github.haperwu.bsbforpiliplus;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;

/** Thin logger: always visible in logcat, mirrored to the Xposed log when verbose is on. */
public final class XLog {

    public static final String TAG = "BSBForPiliPlus";

    private XLog() {
    }

    public static void i(String msg) {
        Log.i(TAG, msg);
        if (Prefs.get().verboseLog()) {
            XposedBridge.log(TAG + ": " + msg);
        }
    }

    public static void w(String msg) {
        Log.w(TAG, msg);
        XposedBridge.log(TAG + " W: " + msg);
    }

    public static void e(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        XposedBridge.log(TAG + " E: " + msg + (t == null ? "" : (" / " + t)));
    }
}
