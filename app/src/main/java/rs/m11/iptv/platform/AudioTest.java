package rs.m11.iptv.platform;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.content.Context;

import m11.core.platform.Diag;

/**
 * Dijagnostički test zvuka (taster Z): ton 440 Hz u trajanju 1 s direktno kroz AudioTrack, mimo playera i TIF-a.
 * Ako se ton ne čuje, problem je u audio izlazu uređaja/emulatora, a ne u M11 toku ili playeru.
 */
public final class AudioTest {
    private AudioTest() {}

    public static void play(Context context, Diag diag) {
        new Thread(() -> {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            diag.i("AUDIO-TEST", "sistemska jačina (STREAM_MUSIC) " + vol + "/" + max
                    + (vol == 0 ? " – ZVUK SISTEMA JE NA NULI" : ""));
            int rate = 48_000;
            short[] pcm = new short[rate];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (Math.sin(2 * Math.PI * 440 * i / rate) * 12_000);
            AudioTrack t = null;
            try {
                t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(pcm.length * 2)
                        .build();
                t.write(pcm, 0, pcm.length);
                long start = System.nanoTime();
                t.play();
                Thread.sleep(1_100);
                int head = t.getPlaybackHeadPosition();
                long ms = (System.nanoTime() - start) / 1_000_000;
                diag.i("AUDIO-TEST", "AudioTrack odsvirao " + head + " uzoraka za " + ms + " ms (očekivano ~"
                        + rate + "); izlaz: " + t.getRoutedDevice());
            } catch (Exception e) {
                diag.e("AUDIO-TEST", "AudioTrack greška: " + e);
            } finally {
                if (t != null) t.release();
            }
        }, "m11-audio-test").start();
    }
}
