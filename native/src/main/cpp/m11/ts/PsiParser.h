// MW-11 PSI parser – sopstveno parsiranje PAT i PMT iz primljenog MPEG-TS toka (HLR-038, HLR-039).
// Parser je na metadata putanji i ne upravlja dekoderom: dobija kopiju TS paketa od RTP prijemnika nezavisno od
// reprodukcije. Neispravne sekcije (CRC, sintaksa) se odbacuju i broje. Nije thread-safe; poziva se iz jedne niti.
// C++ port m11.core.ts.PsiParser.
#pragma once

#include "PsiTables.h"
#include "SectionAssembler.h"

#include <cstdint>
#include <memory>
#include <string>

namespace m11::ts {

class PsiParser {
public:
    class Listener {
    public:
        virtual ~Listener() = default;
        virtual void onPat(const std::shared_ptr<const PatTable> &pat) = 0;
        virtual void onPmt(const std::shared_ptr<const PmtTable> &pmt) = 0;
        virtual void onSectionError(const std::string &reason) { (void) reason; }
    };

    explicit PsiParser(Listener &listener);

    /** program_number koji se očekuje prema katalogu (REST); -1 = prvi program iz PAT-a (SPTS). */
    void setExpectedProgram(int programNumber) { expectedProgram_ = programNumber; }

    /** Briše tabele prethodnog toka (FR-040.05); poziva se pri promeni servisa ili kvaliteta. */
    void reset();

    std::shared_ptr<const PatTable> pat() const { return pat_; }
    std::shared_ptr<const PmtTable> pmt() const { return pmt_; }
    int crcErrors() const { return crcErrors_; }
    int syntaxErrors() const { return syntaxErrors_; }
    int ccErrors() const;
    int64_t packetsSeen() const { return packets_; }

    /** Niz celih TS paketa (dužina umnožak 188). Paketi bez sync bajta se preskaču. */
    void feed(const uint8_t *b, int off, int len);

private:
    bool checkSection(const uint8_t *s, int len, int tableId, const char *name);
    void onPatSection(const uint8_t *s, int len);
    void onPmtSection(const uint8_t *s, int len);

    Listener &listener_;
    SectionAssembler patAssembler_;
    std::unique_ptr<SectionAssembler> pmtAssembler_;
    int pmtPid_ = -1;
    int expectedProgram_ = -1;
    std::shared_ptr<const PatTable> pat_;
    std::shared_ptr<const PmtTable> pmt_;
    int crcErrors_ = 0;
    int syntaxErrors_ = 0;
    int64_t packets_ = 0;
};

} // namespace m11::ts
