package rs.m11.iptv.player;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;

import java.io.IOException;
import java.io.InterruptedIOException;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.ts.TsPacket;

/**
 * Media3 DataSource nad Timeshift baferom (D7–D8 u Data Path-u): player čita MPEG-TS sa logičke pozicije
 * čitača, a ne sa mreže. WAIT nije kraj toka – čitanje se blokira dok producent (RTP prijem) ne dopiše podatke.
 * EXPIRED se prijavljuje kao {@link BufferExpiredException}. Prvi PES PTS se pamti za preslikavanje pozicije
 * playera na PTS toka (zaostatak i prikazani kvalitet, FR-029/FR-034).
 */
@UnstableApi
final class BufferDataSource extends BaseDataSource {
    interface FirstPtsListener {
        void onFirstPts(long pts);
    }

    private final TimeshiftBuffer buffer;
    private final TimeshiftBuffer.Reader reader;
    private final FirstPtsListener firstPts;
    private Uri uri;
    private volatile boolean closed;
    private boolean ptsFound;
    /** Broj započetih video i audio PES paketa predatih playeru (dijagnostika: da li audio stiže do playera). */
    volatile long videoPes, audioPes;
    private final byte[] scan = new byte[TsPacket.SIZE * 2];
    private int scanFill;

    BufferDataSource(TimeshiftBuffer buffer, TimeshiftBuffer.Reader reader, FirstPtsListener firstPts) {
        super(false);
        this.buffer = buffer;
        this.reader = reader;
        this.firstPts = firstPts;
    }

    @Override
    public long open(DataSpec dataSpec) {
        uri = dataSpec.uri;
        transferInitializing(dataSpec);
        transferStarted(dataSpec);
        return C.LENGTH_UNSET; // LIVE: dužina nepoznata
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        if (length == 0) return 0;
        while (true) {
            if (closed) return C.RESULT_END_OF_INPUT;
            int n;
            try {
                n = buffer.read(reader, target, offset, length, 200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            if (n > 0) {
                scan(target, offset, n);
                bytesTransferred(n);
                return n;
            }
            if (n == TimeshiftBuffer.READ_EXPIRED) throw new BufferExpiredException();
            if (n == TimeshiftBuffer.READ_CLOSED) return C.RESULT_END_OF_INPUT;
            // READ_WAIT: nema još novih podataka, upis se nastavlja – čeka se dalje
        }
    }

    private void scan(byte[] b, int off, int n) {
        int i = off;
        while (i < off + n) {
            int take = Math.min(TsPacket.SIZE - scanFill, off + n - i);
            System.arraycopy(b, i, scan, scanFill, take);
            scanFill += take;
            i += take;
            if (scanFill == TsPacket.SIZE) {
                long pts = TsPacket.sync(scan, 0) ? TsPacket.anyPesPts(scan, 0) : -1;
                scanFill = 0;
                if (pts >= 0) {
                    if (TsPacket.videoPesPts(scan, 0) >= 0) videoPes++; else audioPes++;
                    if (!ptsFound) {
                        ptsFound = true;
                        firstPts.onFirstPts(pts);
                    }
                }
            }
        }
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() {
        if (uri != null) transferEnded();
        uri = null;
    }

    void shutdown() {
        closed = true;
    }
}
