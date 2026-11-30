package m11.core.ts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Rezultat parsiranja PAT-a (FR-038.03/04): program_number → PMT PID. */
public final class PatTable {
    public final int transportStreamId;
    public final int version;
    /** program_number → program_map_PID (program 0 / NIT nije uključen). */
    public final Map<Integer, Integer> programs;
    public final int networkPid;

    public PatTable(int tsid, int version, Map<Integer, Integer> programs, int networkPid) {
        this.transportStreamId = tsid;
        this.version = version;
        this.programs = Collections.unmodifiableMap(new LinkedHashMap<>(programs));
        this.networkPid = networkPid;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("PAT v" + version + " tsid=" + transportStreamId);
        for (Map.Entry<Integer, Integer> e : programs.entrySet()) {
            sb.append(String.format(" [program %d → PMT PID 0x%04X]", e.getKey(), e.getValue()));
        }
        return sb.toString();
    }
}
