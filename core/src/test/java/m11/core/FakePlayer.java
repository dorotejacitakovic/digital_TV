package m11.core;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.playback.PlayerPort;
import m11.core.ts.TsPacket;

/**
 * Simulirani player za testove jezgra (zamena za Media3 ExoPlayer na Androidu): čita bafer kroz Reader i
 * „prikazuje“ video kadrove u realnom vremenu prema PTS-u; u pauzi stoji, a prijem se nastavlja.
 */
public final class FakePlayer implements PlayerPort {
    private volatile Events events;
    private volatile Thread thread;
    private volatile boolean playing;
    private volatile long currentPts = -1;
    public volatile float volume = 1f;
    public volatile int prepares = 0;
    private volatile long lastToken;

    /** Simulira ExoPlayer koji je u pauzi učitao unapred deo koji je zatim prepisan (EXPIRED). */
    public void simulateReadAheadExpired() {
        events.onReadExpired(lastToken);
    }

    @Override
    public void setEvents(Events e) {
        events = e;
    }

    @Override
    public synchronized void prepare(long token, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady) {
        stop();
        prepares++;
        lastToken = token;
        playing = playWhenReady;
        currentPts = -1;
        TimeshiftBuffer.Reader r = buffer.openReader(startOffset);
        if (r == null) {
            events.onReadExpired(token);
            return;
        }
        Thread t = new Thread(() -> loop(token, buffer, r), "fake-player");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    private void loop(long token, TimeshiftBuffer buffer, TimeshiftBuffer.Reader r) {
        byte[] buf = new byte[TsPacket.SIZE * 64];
        byte[] pkt = new byte[TsPacket.SIZE];
        int carry = 0;
        long basePts = -1;
        double playedMs = 0;
        long lastWall = System.nanoTime();
        boolean first = true;
        try {
            while (Thread.currentThread() == thread) {
                int n = buffer.read(r, buf, carry, buf.length - carry, 200);
                if (n == TimeshiftBuffer.READ_EXPIRED) {
                    events.onReadExpired(token);
                    return;
                }
                if (n == TimeshiftBuffer.READ_CLOSED) return;
                if (n <= 0) continue;
                int len = carry + n;
                int whole = (len / TsPacket.SIZE) * TsPacket.SIZE;
                for (int o = 0; o < whole; o += TsPacket.SIZE) {
                    System.arraycopy(buf, o, pkt, 0, TsPacket.SIZE);
                    long pts = TsPacket.videoPesPts(pkt, 0);
                    if (pts < 0) continue;
                    if (basePts < 0) basePts = pts;
                    // čekaj dok medijski sat ne dostigne kadar (pauza zaustavlja sat)
                    while (Thread.currentThread() == thread) {
                        long now = System.nanoTime();
                        if (playing) playedMs += (now - lastWall) / 1e6;
                        lastWall = now;
                        if (first || (pts - basePts) / 90.0 <= playedMs) break;
                        Thread.sleep(5);
                    }
                    if (Thread.currentThread() != thread) return;
                    currentPts = pts;
                    if (first) {
                        first = false;
                        events.onFirstFrame(token);
                    }
                }
                carry = len - whole;
                System.arraycopy(buf, whole, buf, 0, carry);
            }
        } catch (InterruptedException e) {
            // stop()
        }
    }

    @Override
    public void play() {
        playing = true;
    }

    @Override
    public void pause() {
        playing = false;
    }

    @Override
    public long currentPts() {
        return currentPts;
    }

    @Override
    public void setVolume(float v) {
        volume = v;
    }

    @Override
    public synchronized void stop() {
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }
}
