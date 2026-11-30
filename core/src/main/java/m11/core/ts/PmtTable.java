package m11.core.ts;

import java.util.Collections;
import java.util.List;

/** Rezultat parsiranja PMT-a (FR-039.03–06): program, PCR PID i elementarni tokovi. */
public final class PmtTable {
    public static final class Stream {
        public final int streamType;
        public final int pid;

        public Stream(int streamType, int pid) {
            this.streamType = streamType;
            this.pid = pid;
        }

        public String typeName() {
            return StreamTypes.name(streamType);
        }

        public StreamTypes.Kind kind() {
            return StreamTypes.kind(streamType);
        }

        @Override
        public String toString() {
            return String.format("PID 0x%04X %s (stream_type 0x%02X, %s)", pid, kind(), streamType, typeName());
        }
    }

    public final int programNumber;
    public final int pmtPid;
    public final int version;
    public final int pcrPid;
    public final List<Stream> streams;

    public PmtTable(int programNumber, int pmtPid, int version, int pcrPid, List<Stream> streams) {
        this.programNumber = programNumber;
        this.pmtPid = pmtPid;
        this.version = version;
        this.pcrPid = pcrPid;
        this.streams = Collections.unmodifiableList(streams);
    }

    @Override
    public String toString() {
        return String.format("PMT v%d program=%d PMT PID 0x%04X PCR PID 0x%04X %s",
                version, programNumber, pmtPid, pcrPid, streams);
    }
}
