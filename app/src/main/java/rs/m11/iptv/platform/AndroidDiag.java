package rs.m11.iptv.platform;

import android.util.Log;

import m11.core.platform.Diag;

/** XC-01 Dijagnostika na Androidu: Logcat, tag „M11“ (filter u Android Studio-u: tag:M11). */
public final class AndroidDiag implements Diag {
    public static final String TAG = "M11";

    @Override
    public void log(char level, String tag, String msg) {
        String m = tag + ": " + msg;
        switch (level) {
            case 'E': Log.e(TAG, m); break;
            case 'W': Log.w(TAG, m); break;
            default: Log.i(TAG, m);
        }
    }
}
