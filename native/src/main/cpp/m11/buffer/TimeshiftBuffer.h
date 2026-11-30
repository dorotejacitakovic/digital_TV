// MW-08 Timeshift bafer – lokalni bafer aktivnog servisa (HLR-023, HLR-030, HLR-032). C++ port
// m11.core.buffer.TimeshiftBuffer, sa istim ponašanjem:
//
// Producer–consumer (TR-010): RTP prijemnik upisuje kompletan MPEG-TS pozivom onTs; Playback Adapter čita preko
// Reader-a nezavisno od upisa. Upis teče i dok je reprodukcija pauzirana (FR-023.01–03). Čitanje vraća broj
// bajtova, kReadWait, kReadExpired ili kReadClosed.
//
// Kapacitet u medijskom vremenu (TR-011): vremenska osa se gradi iz PCR-a, nezavisno od bitrate-a; najstariji
// sadržaj se odbacuje kad interval pređe kapacitet (FR-023.07).
//
// Pozicije: logički pomeraji u bajtovima monotono rastu kroz ceo život bafera. Reproduktivne pozicije su početci
// ključnih kadrova (RAI + video PES) (FR-023.08/09).
//
// Promena kvaliteta (FR-032): kandidat se prima u pripremnu zonu dok stara ruta upisuje (make-before-break);
// granica G je na ključnom kadru K, bez preskoka i ponavljanja (FR-032.05). Neuspeh kandidata ne menja bafer
// (FR-037.03).
#pragma once

#include "PointIndex.h"
#include "m11/model/Quality.h"
#include "m11/platform/Diag.h"
#include "m11/rtp/TsSink.h"

#include <algorithm>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

namespace m11 {

/** Blok sadržaja bafera (interno; definisan u TimeshiftBuffer.cpp). */
struct TimeshiftChunk;

/**
 * Neprekidan deo bafera primljen jednom rutom, tj. u jednom kvalitetu (FR-032.03/04). Granica G je startOffset.
 * pat/pmt su poslednji PAT/PMT paketi rute (menja ih samo bafer, pod svojim zaključavanjem).
 */
struct Segment {
    int64_t startOffset;
    int64_t routeId;
    Quality quality;
    std::vector<uint8_t> pat;
    std::vector<uint8_t> pmt;

    std::string toString() const;
};

/** Snimak dostupnog intervala bafera (API 9.8 BufferWindow). */
struct BufferWindow {
    int64_t sessionId = -1;
    int64_t oldestOffset = 0;
    int64_t writeOffset = 0;
    /** Najstarija i najnovija reproduktivna pozicija (-1 ako još nema ključnog kadra). */
    int64_t oldestPlayable = -1;
    int64_t newestPlayable = -1;
    /** Medijsko vreme (ms) LIVE ivice i najstarije reproduktivne pozicije. */
    int64_t liveTimeMs = 0;
    int64_t oldestPlayableTimeMs = 0;
    int64_t bytes = 0;
    int segments = 0;
    std::optional<Quality> writingQuality;

    /** Dužina raspoloživog reproduktivnog intervala u ms (popunjenost bafera). */
    int64_t availableMs() const {
        return oldestPlayable < 0 ? 0 : std::max<int64_t>(0, liveTimeMs - oldestPlayableTimeMs);
    }
};

class TimeshiftBuffer final : public TsSink {
public:
    static constexpr int kReadWait = 0;
    static constexpr int kReadClosed = -1;
    static constexpr int kReadExpired = -2;

    /** Granica kvaliteta je upisana; poziva se van zaključavanja bafera. */
    using Listener = std::function<void(int64_t routeId, Quality quality, int64_t boundaryOffset)>;

    /** Čitač sa logičke pozicije; na početku vraća PAT/PMT segmenta da bi player mogao da krene. */
    class Reader {
        friend class TimeshiftBuffer;
        int64_t pos_ = 0;
        std::vector<uint8_t> prefix_;
        size_t prefixPos_ = 0;
        bool closed_ = false;
        std::shared_ptr<TimeshiftChunk> cur_;
    };

    /**
     * @param capacityMs kapacitet u medijskom vremenu (podrazumevano 60 000)
     * @param maxBytes   zaštitna granica memorije, nezavisna od vremenskog kapaciteta
     */
    TimeshiftBuffer(int64_t capacityMs, int64_t maxBytes, Diag &diag);
    ~TimeshiftBuffer() override;

    void setListener(Listener l);
    void setCapacityMs(int64_t ms);
    int64_t capacityMs() const;

    // ---------------------------------------------------------------- upravljanje (Session Manager)
    /** Nova sesija servisa (FR-030.01/02): briše sadržaj, zatvara čitače, postavlja aktivnu rutu. */
    void reset(int64_t newSessionId, int64_t routeId, Quality quality);
    /** Početak pripreme drugog kvaliteta istog servisa. */
    void beginCandidate(int64_t routeId, Quality quality);
    /** Kandidat je spreman kad isporučuje PAT, PMT i bar jedan ključni kadar (FR-031.04). */
    bool candidateReady();
    /** Potvrda prelaza: granica na ključnom kadru K posle poslednjeg upisanog kadra stare rute. */
    bool requestCommit();
    /** Prelaz bez čekanja stare rute (stara ruta više ne upisuje). */
    bool commitCandidateNow();
    /** Nastavak iste sesije novom rutom posle prekida prijema: sadržaj se ne briše, počinje novi segment. */
    void continueWithRoute(int64_t routeId, Quality quality);
    int64_t activeRoute();
    /** Odbacuje kandidata (FR-037.03); bafer ostaje netaknut. */
    void abortCandidate();
    bool hasCandidate();
    /** Oslobađa bafer na kraju sesije. */
    void release();

    // ---------------------------------------------------------------- upis (producent: RTP prijem)
    void onTs(int64_t routeId, const uint8_t *b, int off, int len) override;

    // ---------------------------------------------------------------- upiti (Playback Controller)
    BufferWindow window();
    int64_t mediaTimeMs(int64_t offset);
    /** Zaostatak pozicije za LIVE ivicom u ms (FR-029.01). */
    int64_t lagMs(int64_t offset);
    /** Da li je pozicija još u baferu (FR-026.01). */
    bool isAvailable(int64_t offset);
    int64_t newestPlayable();
    int64_t oldestPlayable();
    int64_t playableAtOrBefore(int64_t offset);
    int64_t playableForPts(int64_t pts);
    /** Zaostatak za LIVE ivicom za kadar sa datim PTS-om, u ms; -1 ako pts nije u baferu. */
    int64_t lagMsForPts(int64_t pts);
    /** Segment kadra sa datim PTS-om – kvalitet koji se stvarno prikazuje (FR-034.01/02). */
    std::shared_ptr<const Segment> segmentForPts(int64_t pts);
    /** PTS ključnog kadra na reproduktivnoj poziciji (ili poslednjoj pre nje), ili -1. */
    int64_t keyPtsAt(int64_t offset);
    int64_t playableForPtsOrOldest(int64_t pts);
    /** Segment (kvalitet) kojem pripada pozicija, ili nullptr. */
    std::shared_ptr<const Segment> segmentAt(int64_t offset);
    std::vector<std::shared_ptr<const Segment>> segments();
    std::string debugState();
    int64_t staleBytesDropped();
    int64_t pcrDiscontinuities();

    // ---------------------------------------------------------------- čitanje (Playback Adapter)
    /** Čitač, ili nullptr ako pozicija više nije (ili još nije) u baferu. */
    std::shared_ptr<Reader> openReader(int64_t position);
    /** Interno pomeranje čitača (Resume, Go LIVE). @return false ako pozicija nije dostupna */
    bool reposition(Reader &r, int64_t position);
    void closeReader(const std::shared_ptr<Reader> &r);
    int64_t readerPosition(const Reader &r);
    /**
     * Čita do len bajtova sa pozicije čitača, čekajući najviše timeoutMs na nove podatke (0 = ne čekati).
     * @return broj bajtova (> 0), kReadWait, kReadExpired ili kReadClosed
     */
    int read(Reader &r, uint8_t *dst, int off, int len, int64_t timeoutMs);

    /** a je posle b (33-bitni PTS sa prelazom preko nule). */
    static bool ptsAfter(int64_t a, int64_t b);

private:
    struct Candidate;
    struct Boundary {
        int64_t routeId;
        Quality quality;
        int64_t offset;
    };

    int64_t chooseSplicePts(const Candidate &c) const;
    void trySplice();
    void splice();
    void writePacket(const uint8_t *b, int o);
    void appendCandidate(const uint8_t *b, int off, int len);
    static void trimCandidate(Candidate &c);
    void evict();
    std::optional<Boundary> takeEvent();
    void fire(const std::optional<Boundary> &ev);
    std::shared_ptr<Segment> segmentAtLocked(int64_t offset) const;
    int keyForPts(int64_t pts) const;
    void setPosition(Reader &r, int64_t position);
    bool chunksContain(const TimeshiftChunk &c) const;
    std::shared_ptr<TimeshiftChunk> findChunk(int64_t pos) const;
    static int firstPmtPid(const uint8_t *b, int o);

    Diag &diag_;
    std::mutex mutex_;
    std::condition_variable dataAvailable_;
    int64_t capacity90k_;
    const int64_t maxBytes_;
    Listener listener_;

    std::deque<std::shared_ptr<TimeshiftChunk>> chunks_;
    PointIndex timeIndex_; // pomeraj → vreme, na svakom PCR-u
    PointIndex keys_;      // reproduktivne pozicije (ključni kadrovi)
    std::vector<std::shared_ptr<Segment>> segments_;
    std::vector<std::shared_ptr<Reader>> readers_;
    int64_t oldestOffset_ = 0;
    int64_t writeOffset_ = 0;
    int64_t bytes_ = 0;
    int64_t sessionId_ = -1;
    bool released_ = false;

    // Vremenska osa (90 kHz), monotona; diskontinuiteti PCR-a ne pomeraju osu.
    int64_t timeline90k_ = 0;
    int64_t lastPcr_ = -1;

    // Aktivna ruta koja upisuje.
    int64_t activeRoute_ = -1;
    std::shared_ptr<Segment> activeSegment_;
    int activePmtPid_ = -1;
    int64_t lastVideoPts_ = -1;
    int64_t staleBytesDropped_ = 0;
    int64_t discontinuities_ = 0;

    std::unique_ptr<Candidate> cand_;
    std::optional<Boundary> pendingEvent_;
};

} // namespace m11
