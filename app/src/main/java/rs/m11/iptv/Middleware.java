package rs.m11.iptv;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.tv.TvContract;

import androidx.media3.common.util.UnstableApi;

import java.util.EnumMap;
import java.util.Map;

import m11.core.api.Iptv;
import m11.core.api.IptvApi;
import m11.core.model.M11Config;
import m11.core.platform.Diag;
import m11.nativecore.NativeBridge;
import m11.nativecore.NativeIptvApi;
import rs.m11.iptv.platform.AndroidDiag;
import rs.m11.iptv.player.ExoPlayerAdapter;
import rs.m11.iptv.tif.M11TvInputService;
import rs.m11.iptv.tif.NativeTvInputService;
import rs.m11.iptv.tif.TvProviderSync;

/**
 * Jedna instanca DTV middleware-a u procesu aplikacije: IPTV API (MW-01) sa jezgrom iz modula :core, Playback
 * Adapter (MW-10) i TV Provider Sync (TIF-02). Deli je Live TV aplikacija (APP) i TV ulaz (TIF-01), jer su u istom
 * procesu; standardne TIF komande i M11 komande stižu do istog API-ja (jedna domenska putanja).
 * Pravi se u glavnoj niti (ExoPlayer).
 */
@UnstableApi
public final class Middleware {
    /** Koji middleware stoji iza TV ulaza: Java (modul :core) ili nativni (C++, modul :native). */
    public enum Kind { JAVA, NATIVE }

    /** Meta-data ikonice (activity-alias) koja bira nativni middleware: m11.middleware = native. */
    private static final String META_MIDDLEWARE = "m11.middleware";
    private static final Map<Kind, Middleware> instances = new EnumMap<>(Kind.class);

    public final Kind kind;
    public final Diag diag = new AndroidDiag();
    public final M11Config config = new M11Config();
    public final ExoPlayerAdapter player;
    public final Iptv api;
    public final String inputId;
    public final TvProviderSync provider;

    private Middleware(Context context, Kind kind) {
        this.kind = kind;
        Context app = context.getApplicationContext();
        config.restBaseUrl = BuildConfig.REST_BASE_URL;
        player = new ExoPlayerAdapter(app, diag);
        // NATIVE: DTV middleware u C++-u (modul :native), isti ugovor Iptv i isti player (PAL).
        api = kind == Kind.NATIVE ? createNativeApi() : new IptvApi(config, player, diag);
        inputId = TvContract.buildInputId(new ComponentName(app,
                kind == Kind.NATIVE ? NativeTvInputService.class : M11TvInputService.class));
        provider = new TvProviderSync(app, inputId, diag);
        diag.i("APP", "middleware spreman" + (kind == Kind.NATIVE ? " (C++ ulaz)" : "") + "; REST "
                + config.restBaseUrl + ", TV ulaz " + inputId);
    }

    /** Nativni middleware sa istim vrednostima kao M11Config Java middleware-a. */
    private Iptv createNativeApi() {
        NativeBridge.Config nc = new NativeBridge.Config();
        nc.restBaseUrl = config.restBaseUrl;
        nc.restTimeoutMs = config.restTimeoutMs;
        nc.rtspTimeoutMs = config.rtspTimeoutMs;
        nc.tuneTimeoutMs = config.tuneTimeoutMs;
        nc.receiveLossTimeoutMs = config.receiveLossTimeoutMs;
        nc.bufferCapacityMs = config.bufferCapacityMs;
        nc.bufferMaxBytes = config.bufferMaxBytes;
        nc.catalogRetryMs = config.catalogRetryMs;
        nc.volumeStep = config.volumeStep;
        nc.initialVolume = config.initialVolume;
        nc.statusTickMs = config.statusTickMs;
        nc.liveThresholdMs = config.liveThresholdMs;
        nc.qualityTimeoutMs = config.qualityTimeoutMs;
        nc.retryFastMs = config.retryFastMs;
        nc.retryFastWindowMs = config.retryFastWindowMs;
        nc.retrySlowMs = config.retrySlowMs;
        nc.psiTimeoutMs = config.psiTimeoutMs;
        return new NativeIptvApi(nc, player, (token, reader, keyPts, play) ->
                player.prepareSource(token, reader::read, keyPts, play), diag);
    }

    /** Java middleware (prvi TV ulaz). */
    public static Middleware get(Context context) {
        return get(context, Kind.JAVA);
    }

    public static synchronized Middleware get(Context context, Kind kind) {
        Middleware m = instances.get(kind);
        if (m == null) {
            m = new Middleware(context, kind);
            instances.put(kind, m);
        }
        return m;
    }

    /** Naziv ulaza za prikaz na ekranu: „Java“ ili „C++“. */
    public String inputName() {
        return kind == Kind.NATIVE ? "C++" : "Java";
    }

    /** Komponenta Live TV ekrana za dati ulaz (C++ ulaz = activity-alias sa m11.middleware = native). */
    public static ComponentName liveTvComponent(Context context, Kind kind) {
        return new ComponentName(context.getPackageName(),
                kind == Kind.NATIVE ? "rs.m11.iptv.ui.LiveTvNativeActivity" : "rs.m11.iptv.ui.LiveTvActivity");
    }

    /** Middleware koji bira ikonica (komponenta) kojom je aktivnost pokrenuta. */
    public static Kind kindOf(Context context, ComponentName component) {
        if (component == null) return Kind.JAVA;
        try {
            ActivityInfo ai = context.getPackageManager().getActivityInfo(component, PackageManager.GET_META_DATA);
            if (ai.metaData != null && "native".equals(ai.metaData.getString(META_MIDDLEWARE))) return Kind.NATIVE;
        } catch (PackageManager.NameNotFoundException ignored) {
            // nepoznata komponenta – Java ulaz
        }
        return Kind.JAVA;
    }
}
