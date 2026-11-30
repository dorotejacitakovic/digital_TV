package rs.m11.iptv.tif;

import androidx.media3.common.util.UnstableApi;

import rs.m11.iptv.Middleware;

/**
 * Drugi TV ulaz „M11 IPTV C++“: ista TIF sesija kao Java ulaz ({@link M11TvInputService}), ali iza nje stoji
 * nativni middleware ({@link Middleware.Kind#NATIVE}). Kanali se objavljuju u TV Provider-u pod ovim ulazom.
 */
@UnstableApi
public final class NativeTvInputService extends M11TvInputService {
    @Override
    protected Middleware middleware() {
        return Middleware.get(this, Middleware.Kind.NATIVE);
    }
}
