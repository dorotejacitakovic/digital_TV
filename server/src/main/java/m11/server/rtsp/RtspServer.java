package m11.server.rtsp;

import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.common.Quality;
import m11.server.media.TsFileIndex;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SRV-02 – RTSP/RTP medijski server. Unicast isporuka MPEG-TS-a preko RTP-a na zahtev klijenta (HLR-003, TR-014).
 * RTSP metode: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER (keep-alive).
 * Transport: RTP/AVP/TCP interleaved (preporučeno za emulator) ili RTP/AVP UDP.
 * URL: rtsp://host:8554/{kanal}/{low|medium|high}
 */
public final class RtspServer {
    private static final String TAG = "RTSP";
    static final long SESSION_TIMEOUT_MS = 60_000;

    final ChannelCatalog catalog;
    final LiveClock clock;
    private final int port;
    private final Map<String, TsFileIndex> indexes = new ConcurrentHashMap<>();
    final Map<String, RtspSession> sessions = new ConcurrentHashMap<>();
    /** Simulirani prekid po kanalu: kraj prekida (ms), za proveru FR-044/045. */
    private final Map<String, Long> outageUntil = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private ServerSocket serverSocket;
    private volatile boolean running;

    public RtspServer(ChannelCatalog catalog, LiveClock clock, int port) {
        this.catalog = catalog;
        this.clock = clock;
        this.port = port;
    }

    /** Indeksira sve fajlove unapred (da prvi zahtev ne čeka). */
    public void preload() throws IOException {
        for (Channel c : catalog.channels()) {
            for (Quality q : Quality.values()) index(c, q);
        }
    }

    /** Sat kanala: zajednički početak programa, a petlja traje koliko i video kanala. */
    LiveClock clockFor(Channel c) {
        long ms = catalog.durationSecOf(c) * 1000L;
        return ms == clock.durationMs ? clock : new LiveClock(clock.epochMs, ms);
    }

    TsFileIndex index(Channel c, Quality q) throws IOException {
        String key = c.id + "/" + q;
        TsFileIndex idx = indexes.get(key);
        if (idx == null) {
            idx = TsFileIndex.build(catalog.fileFor(c, q));
            indexes.put(key, idx);
            Log.i(TAG, "indeksiran " + key + ": " + idx.keyframeCount() + " ključnih kadrova");
        }
        return idx;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        running = true;
        Thread accept = new Thread(this::acceptLoop, "rtsp-accept");
        accept.setDaemon(true);
        accept.start();
        Thread reaper = new Thread(this::reapLoop, "rtsp-reaper");
        reaper.setDaemon(true);
        reaper.start();
        Log.i(TAG, "RTSP server sluša na portu " + port);
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        for (RtspSession s : sessions.values()) s.close();
        sessions.clear();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();
                s.setTcpNoDelay(true);
                new RtspConnection(this, s).start();
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept: " + e.getMessage());
            }
        }
    }

    /** Zatvara UDP sesije bez RTSP aktivnosti duže od SESSION_TIMEOUT_MS. */
    private void reapLoop() {
        while (running) {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.currentTimeMillis();
            for (RtspSession s : new ArrayList<>(sessions.values())) {
                if (!s.interleaved && now - s.lastActivityMs > SESSION_TIMEOUT_MS) {
                    Log.i(TAG, "istekla sesija " + s.label());
                    removeSession(s.id);
                }
            }
        }
    }

    String newSessionId() {
        return Long.toHexString(random.nextLong() & Long.MAX_VALUE).toUpperCase();
    }

    void removeSession(String id) {
        RtspSession s = sessions.remove(id);
        if (s != null) {
            s.close();
            Log.i(TAG, "sesija zatvorena " + s.label());
        }
    }

    /** Uklanja sve sesije čija je interleaved veza zatvorena. */
    void connectionClosed(RtspConnection c) {
        for (RtspSession s : new ArrayList<>(sessions.values())) {
            if (s.owner == c && s.interleaved) removeSession(s.id);
        }
    }

    boolean inOutage(String channelId) {
        Long until = outageUntil.get(channelId);
        if (until == null) until = outageUntil.get("all");
        return until != null && System.currentTimeMillis() < until;
    }

    /** Simulira prekid isporuke kanala (ili "all") u trajanju od seconds sekundi. */
    public void simulateOutage(String channelId, int seconds) {
        outageUntil.put(channelId, System.currentTimeMillis() + seconds * 1000L);
        Log.w(TAG, "SIMULIRAN PREKID isporuke za " + channelId + " u trajanju " + seconds + " s");
    }

    public List<String> describeSessions() {
        List<String> out = new ArrayList<>();
        for (RtspSession s : sessions.values()) {
            TsStreamer st = s.streamer;
            out.add(s.label() + " " + s.sink.describe() + " tsPackets=" + (st == null ? 0 : st.packetsSent()));
        }
        return out;
    }
}
