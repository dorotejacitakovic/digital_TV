// Rezultati parsiranja PAT-a i PMT-a (FR-038.03/04, FR-039.03–06) i nazivi stream_type vrednosti (FR-041.07/08).
// C++ port m11.core.ts.PatTable, PmtTable i StreamTypes.
#pragma once

#include <string>
#include <vector>

namespace m11::ts {

enum class StreamKind { Video, Audio, Other };

/** Naziv stream_type vrednosti (ISO/IEC 13818-1 tabela 2-34), npr. „H.264/AVC“. */
std::string streamTypeName(int streamType);

StreamKind streamTypeKind(int streamType);

const char *streamKindName(StreamKind k);

struct PatProgram {
    int programNumber;
    int pmtPid;
};

struct PatTable {
    int transportStreamId = 0;
    int version = 0;
    /** program_number → program_map_PID, redosledom iz sekcije (program 0 / NIT nije uključen). */
    std::vector<PatProgram> programs;
    int networkPid = -1;

    /** PMT PID programa, ili -1. */
    int pmtPidOf(int programNumber) const {
        for (const auto &p : programs)
            if (p.programNumber == programNumber) return p.pmtPid;
        return -1;
    }

    std::string toString() const;
};

struct PmtStream {
    int streamType;
    int pid;

    std::string typeName() const { return streamTypeName(streamType); }
    StreamKind kind() const { return streamTypeKind(streamType); }
};

struct PmtTable {
    int programNumber = 0;
    int pmtPid = 0;
    int version = 0;
    int pcrPid = 0;
    std::vector<PmtStream> streams;

    std::string toString() const;
};

} // namespace m11::ts
