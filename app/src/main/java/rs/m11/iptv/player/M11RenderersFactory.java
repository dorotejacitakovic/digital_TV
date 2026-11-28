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
import java.util.List;

import m11.core.platform.Diag;

/**
 * Renderer-i playera prilagođeni promeni rezolucije na granici kvaliteta (LOW 640×360 / MEDIUM 1280×720 /
 * HIGH 1920×1080) u istom toku:
 * <ul>
 *   <li>Za video se bira softverski dekoder platforme (c2.android.*) ispred „goldfish“ dekodera emulatora, koji crta
 *       na hostu i ostaje zaključan na rezoluciji sa kojom je počeo (HIGH izgleda uvećano, LOW se crta u uglu).</li>
 *   <li>Dekoder se ne koristi ponovo preko promene rezolucije – novi dekoder dobija ispravne dimenzije.</li>
 * </ul>
 */
@UnstableApi
final class M11RenderersFactory extends DefaultRenderersFactory {
    private final Diag diag;

    M11RenderersFactory(Context context, Diag diag) {
        super(context);
        this.diag = diag;
    }

    /** Redosled dekodera: najpre oni koji nisu dekoderi emulatora (goldfish/ranchu), uz zadržan redosled ostalih. */
    private MediaCodecSelector videoSelector(MediaCodecSelector base) {
        return (mimeType, secure, tunneling) -> {
            List<MediaCodecInfo> all = base.getDecoderInfos(mimeType, secure, tunneling);
            List<MediaCodecInfo> preferred = new ArrayList<>(), emulator = new ArrayList<>();
            for (MediaCodecInfo i : all) {
                String n = i.name.toLowerCase(java.util.Locale.ROOT);
                if (n.contains("goldfish") || n.contains("ranchu")) emulator.add(i); else preferred.add(i);
            }
            preferred.addAll(emulator);
            StringBuilder sb = new StringBuilder();
            for (MediaCodecInfo i : preferred) sb.append(i.name).append(' ');
            diag.i("PLAYER", "dekoderi za " + mimeType + " (redosled): " + sb.toString().trim());
            return preferred;
        };
    }

    @Override
    protected void buildVideoRenderers(Context context, int extensionRendererMode, MediaCodecSelector selector,
                                       boolean enableDecoderFallback, Handler eventHandler,
                                       VideoRendererEventListener eventListener, long allowedVideoJoiningTimeMs,
                                       ArrayList<Renderer> out) {
        out.add(new NoResizeReuseVideoRenderer(context, videoSelector(selector), allowedVideoJoiningTimeMs,
                eventHandler, eventListener));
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
