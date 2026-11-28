package rs.m11.iptv.player;

import android.content.Context;
import android.os.Handler;

import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

import java.util.ArrayList;

/**
 * Renderer-i playera sa jednom izmenom: video dekoder se ne koristi ponovo preko promene rezolucije
 * (granica kvaliteta LOW/MEDIUM/HIGH u baferu). Dekoder emulatora pri ponovnoj upotrebi zadržava isečak prethodne
 * rezolucije (npr. 1280×720 iz 1920×1080 kadra), pa slika izgleda uvećano; novi dekoder dobija ispravne dimenzije.
 */
@UnstableApi
final class M11RenderersFactory extends DefaultRenderersFactory {
    M11RenderersFactory(Context context) {
        super(context);
    }

    @Override
    protected void buildVideoRenderers(Context context, int extensionRendererMode, MediaCodecSelector selector,
                                       boolean enableDecoderFallback, Handler eventHandler,
                                       VideoRendererEventListener eventListener, long allowedVideoJoiningTimeMs,
                                       ArrayList<Renderer> out) {
        out.add(new NoResizeReuseVideoRenderer(context, selector, allowedVideoJoiningTimeMs, eventHandler,
                eventListener));
    }

    static final class NoResizeReuseVideoRenderer extends MediaCodecVideoRenderer {
        @SuppressWarnings("deprecation")
        NoResizeReuseVideoRenderer(Context context, MediaCodecSelector selector, long joiningTimeMs, Handler handler,
                                   VideoRendererEventListener listener) {
            super(context, selector, joiningTimeMs, handler, listener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
        }

        @Override
        protected DecoderReuseEvaluation canReuseCodec(MediaCodecInfo codecInfo, Format oldFormat, Format newFormat,
                                                       boolean isNewFormatDecodeOnly) {
            if (oldFormat.width != newFormat.width || oldFormat.height != newFormat.height) {
                return new DecoderReuseEvaluation(codecInfo.name, oldFormat, newFormat,
                        DecoderReuseEvaluation.REUSE_RESULT_NO, DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE);
            }
            return super.canReuseCodec(codecInfo, oldFormat, newFormat, isNewFormatDecodeOnly);
        }
    }
}
