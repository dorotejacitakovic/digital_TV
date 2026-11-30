package rs.m11.iptv.tif;

import android.content.Context;
import android.media.tv.TvInputManager;
import android.media.tv.TvInputService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.media3.common.util.UnstableApi;

import m11.core.api.Ack;
import m11.core.api.IptvListener;
import m11.core.model.PlaybackStatus;
import rs.m11.iptv.Middleware;

/**
 * TIF-01 TV Input / Session (HLR-047): prevodi standardne TIF pozive u domenske operacije IPTV API-ja.
 * onTune → tune(serviceId) (FR-047.03), onSetSurface → izlaz playera (FR-047.04), onSetStreamVolume → jačina
 * (FR-047.06), onRelease → oslobađanje (FR-047.07). notifyVideoAvailable se šalje tek posle stvarnog prikaza
 * prvog kadra (FR-047.05, T5), a ne posle uspešnog poziva onTune.
 */
@UnstableApi
public class M11TvInputService extends TvInputService {
    private int openSessions;

    /** Middleware iza ovog TV ulaza; drugi TV ulaz (nativni) vraća svoj, a sesija ostaje ista. */
    protected Middleware middleware() {
        return Middleware.get(this);
    }

    @Override
    public Session onCreateSession(String inputId) {
        Middleware mw = middleware();
        mw.diag.i("TIF-01", "nova TIF sesija za " + inputId);
        openSessions++;
        return new M11Session(this, mw);
    }

    final class M11Session extends Session implements IptvListener {
        private final Middleware mw;
        private final Handler main = new Handler(Looper.getMainLooper());
        private String tunedServiceId;
        private boolean videoReported;

        M11Session(Context context, Middleware mw) {
            super(context);
            this.mw = mw;
            mw.api.subscribe(this);
        }

        @Override
        public boolean onTune(Uri channelUri) {
            String serviceId = mw.provider.serviceIdFor(channelUri);
            mw.diag.i("TIF-01", "onTune " + channelUri + " → " + serviceId);
            if (serviceId == null) {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN);
                return false;
            }
            boolean same = serviceId.equals(tunedServiceId);
            tunedServiceId = serviceId;
            if (!same) {
                videoReported = false;
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING);
            }
            Ack ack = mw.api.tune(serviceId);
            if (!ack.accepted) mw.diag.w("TIF-01", "tune odbijen: " + ack.reason);
            return true;
        }

        @Override
        public boolean onSetSurface(Surface surface) {
            mw.player.setSurface(surface);
            return true;
        }

        @Override
        public void onSetStreamVolume(float volume) {
            mw.player.setVolumeDirect(volume);
        }

        @Override
        public void onSetCaptionEnabled(boolean enabled) {
            // titlovi nisu deo M11
        }

        @Override
        public void onRelease() {
            mw.api.unsubscribe(this);
            if (--openSessions == 0) {
                mw.player.setSurface(null);
                mw.api.endTvSession();
            }
            mw.diag.i("TIF-01", "TIF sesija oslobođena");
        }

        /** Potvrđeno stanje iz middleware-a → TIF obaveštenja o dostupnosti videa. */
        @Override
        public void statusChanged(PlaybackStatus s) {
            main.post(() -> {
                if (tunedServiceId == null || !tunedServiceId.equals(s.serviceId)) return;
                if (s.videoAvailable && !s.signalLost && !videoReported) {
                    videoReported = true;
                    notifyVideoAvailable();
                } else if (videoReported && s.signalLost) {
                    videoReported = false;
                    notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL);
                } else if (videoReported && !s.videoAvailable) {
                    videoReported = false;
                    notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING);
                }
            });
        }
    }
}
