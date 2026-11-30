package rs.m11.iptv;

import android.app.Application;
import android.util.Log;

import m11.nativecore.NativeLib;

/** Aplikacija M11 IPTV; middleware se pravi pri prvom korišćenju (Activity ili TV ulaz). */
public final class M11App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Nativni middleware (C++) se proverava pri startu; ako biblioteka ne može da se učita, Java ulaz radi dalje.
        try {
            Log.i("M11", "APP: nativni middleware " + NativeLib.version());
        } catch (Throwable t) {
            Log.e("M11", "APP: nativni middleware nije dostupan: " + t);
        }
    }
}
