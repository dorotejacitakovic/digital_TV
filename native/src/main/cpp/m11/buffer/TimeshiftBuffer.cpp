#include "TimeshiftBuffer.h"

#include "m11/ts/TsPacket.h"

#include <chrono>
#include <cstring>
#include <utility>

namespace m11 {

using ts::kPacketSize;

namespace {
constexpr const char *kTag = "BUF";
constexpr int kChunk = kPacketSize * 256;
constexpr int64_t kPtsMask = (int64_t(1) << 33) - 1;
constexpr int64_t kMaxPcrStep90k = 2 * 90'000;
constexpr size_t kCandidateMax = size_t(32) << 20;
} // namespace

struct TimeshiftChunk {
    TimeshiftChunk(int64_t s, int64_t t) : start(s), firstTime90k(t) {}

    const int64_t start;
    uint8_t data[kChunk];
    int len = 0;
    const int64_t firstTime90k;

    int64_t end() const { return start + len; }
};

/** Kandidat drugog kvaliteta (pripremna zona). */
struct TimeshiftBuffer::Candidate {
    Candidate(int64_t r, Quality q) : routeId(r), quality(q), data(size_t(kPacketSize) * 2048) {}

    const int64_t routeId;
    const Quality quality;
    std::vector<uint8_t> data;
    int len = 0;
    PointIndex keys; // pomeraj u data, -, pts
    std::vector<uint8_t> pat, pmt;
    int pmtPid = -1;
    bool commitRequested = false;
    /** PTS ključnog kadra K na kojem se pravi granica G. */
    int64_t splicePts = -1;
    int64_t spliceDataOffset = -1;
    /** Stara ruta je stigla do K: njeni dalji podaci se odbacuju dok kandidat ne isporuči K. */
    bool activeFrozen = false;

    bool ready() const { return !pat.empty() && !pmt.empty() && keys.size() > 0; }
};

std::string Segment::toString() const {
    return std::string("Segment[") + qualityName(quality) + " od " + std::to_string(startOffset) + ", ruta "
            + std::to_string(routeId) + "]";
}

TimeshiftBuffer::TimeshiftBuffer(int64_t capacityMs, int64_t maxBytes, Diag &diag)
        : diag_(diag), capacity90k_(capacityMs * 90), maxBytes_(maxBytes) {}

TimeshiftBuffer::~TimeshiftBuffer() = default;

void TimeshiftBuffer::setListener(Listener l) {
    std::lock_guard<std::mutex> g(mutex_);
    listener_ = std::move(l);
}

void TimeshiftBuffer::setCapacityMs(int64_t ms) {
    std::lock_guard<std::mutex> g(mutex_);
    capacity90k_ = ms * 90;
}

int64_t TimeshiftBuffer::capacityMs() const { return capacity90k_ / 90; }

// ------------------------------------------------------------------ upravljanje

void TimeshiftBuffer::reset(int64_t newSessionId, int64_t routeId, Quality quality) {
    std::lock_guard<std::mutex> g(mutex_);
    for (auto &r : readers_) r->closed_ = true;
    readers_.clear();
    chunks_.clear();
    timeIndex_.clear();
    keys_.clear();
    segments_.clear();
    bytes_ = 0;
    oldestOffset_ = writeOffset_;
    released_ = false;
    sessionId_ = newSessionId;
    activeRoute_ = routeId;
    activeSegment_ = std::make_shared<Segment>(Segment{writeOffset_, routeId, quality, {}, {}});
    segments_.push_back(activeSegment_);
    activePmtPid_ = -1;
    lastVideoPts_ = -1;
    lastPcr_ = -1;
    cand_.reset();
    dataAvailable_.notify_all();
    diag_.i(kTag, "reset za sesiju " + std::to_string(newSessionId) + " (ruta " + std::to_string(routeId) + ", "
            + qualityName(quality) + ")");
}

void TimeshiftBuffer::beginCandidate(int64_t routeId, Quality quality) {
    std::lock_guard<std::mutex> g(mutex_);
    cand_ = std::make_unique<Candidate>(routeId, quality);
    diag_.i(kTag, std::string("kandidat ") + qualityName(quality) + " (ruta " + std::to_string(routeId)
            + ") – priprema, postojeći sadržaj se čuva");
}

bool TimeshiftBuffer::candidateReady() {
    std::lock_guard<std::mutex> g(mutex_);
    return cand_ && cand_->ready();
}

bool TimeshiftBuffer::requestCommit() {
    std::optional<Boundary> ev;
    {
        std::lock_guard<std::mutex> g(mutex_);
        if (!cand_ || !cand_->ready()) return false;
        cand_->commitRequested = true;
        cand_->splicePts = chooseSplicePts(*cand_);
        diag_.i(kTag, std::string("prelaz na ") + qualityName(cand_->quality) + " zakazan na ključnom kadru PTS "
                + std::to_string(cand_->splicePts) + " (poslednji upisani " + std::to_string(lastVideoPts_) + ")");
        trySplice();
        ev = takeEvent();
    }
    fire(ev);
    return true;
}

bool TimeshiftBuffer::commitCandidateNow() {
    std::optional<Boundary> ev;
    {
        std::lock_guard<std::mutex> g(mutex_);
        if (!cand_ || !cand_->ready()) return false;
        Candidate &c = *cand_;
        c.commitRequested = true;
        c.activeFrozen = true;
        int k = -1;
        for (int i = 0; i < c.keys.size() && k < 0; i++) {
            if (lastVideoPts_ < 0 || ptsAfter(c.keys.pts(i), lastVideoPts_)) k = i;
        }
        if (k < 0) k = c.keys.size() - 1; // nema novijeg: kratko ponavljanje je bolje od prekida
        c.splicePts = c.keys.pts(k);
        trySplice();
        ev = takeEvent();
    }
    fire(ev);
    return true;
}

int64_t TimeshiftBuffer::chooseSplicePts(const Candidate &c) const {
    for (int i = 0; i < c.keys.size(); i++) { // kandidat već ima noviji ključni kadar
        if (lastVideoPts_ < 0 || ptsAfter(c.keys.pts(i), lastVideoPts_)) return c.keys.pts(i);
    }
    int64_t gop = 90'000;
    if (keys_.size() >= 2) {
        int64_t d = (keys_.pts(keys_.size() - 1) - keys_.pts(keys_.size() - 2)) & kPtsMask;
        if (d > 0 && d <= 10 * 90'000) gop = d;
    }
    int64_t k = c.keys.pts(c.keys.size() - 1);
    if (lastVideoPts_ >= 0) {
        while (!ptsAfter(k, lastVideoPts_)) k = (k + gop) & kPtsMask;
    }
    return k;
}

void TimeshiftBuffer::trySplice() {
    Candidate *c = cand_.get();
    if (c == nullptr || !c->commitRequested || !c->activeFrozen) return;
    for (int i = 0; i < c->keys.size(); i++) {
        if (!ptsAfter(c->splicePts, c->keys.pts(i))) { // pts >= K
            c->spliceDataOffset = c->keys.offset(i);
            if (c->keys.pts(i) != c->splicePts) {
                diag_.w(kTag, "kandidat nema ključni kadar na " + std::to_string(c->splicePts) + ", prelaz na "
                        + std::to_string(c->keys.pts(i)));
            }
            splice();
            return;
        }
    }
}

void TimeshiftBuffer::continueWithRoute(int64_t routeId, Quality quality) {
    std::lock_guard<std::mutex> g(mutex_);
    cand_.reset();
    activeRoute_ = routeId;
    activeSegment_ = std::make_shared<Segment>(Segment{writeOffset_, routeId, quality, {}, {}});
    segments_.push_back(activeSegment_);
    activePmtPid_ = -1;
    lastPcr_ = -1;
    diag_.i(kTag, "nastavak sesije rutom " + std::to_string(routeId) + " (" + qualityName(quality) + ") od "
            + std::to_string(writeOffset_));
}

int64_t TimeshiftBuffer::activeRoute() {
    std::lock_guard<std::mutex> g(mutex_);
    return activeRoute_;
}

void TimeshiftBuffer::abortCandidate() {
    std::lock_guard<std::mutex> g(mutex_);
    if (cand_) diag_.i(kTag, std::string("kandidat ") + qualityName(cand_->quality) + " odbačen");
    cand_.reset();
}

bool TimeshiftBuffer::hasCandidate() {
    std::lock_guard<std::mutex> g(mutex_);
    return cand_ != nullptr;
}

void TimeshiftBuffer::release() {
    std::lock_guard<std::mutex> g(mutex_);
    released_ = true;
    for (auto &r : readers_) r->closed_ = true;
    readers_.clear();
    chunks_.clear();
    timeIndex_.clear();
    keys_.clear();
    segments_.clear();
    cand_.reset();
    bytes_ = 0;
    dataAvailable_.notify_all();
}

// ------------------------------------------------------------------ upis

void TimeshiftBuffer::onTs(int64_t routeId, const uint8_t *b, int off, int len) {
    std::optional<Boundary> ev;
    {
        std::lock_guard<std::mutex> g(mutex_);
        if (released_) return;
        if (cand_ && routeId == cand_->routeId && routeId != activeRoute_) {
            appendCandidate(b, off, len);
            trySplice();
        } else if (routeId != activeRoute_) {
            staleBytesDropped_ += len; // FR-030.04: zakasneli podaci prethodne sesije/rute
            return;
        } else if (cand_ && cand_->activeFrozen) {
            staleBytesDropped_ += len; // stara ruta je stigla do K; čeka se K kandidata
        } else {
            for (int o = off; o + kPacketSize <= off + len; o += kPacketSize) {
                if (!ts::sync(b, o)) continue;
                if (cand_ && cand_->commitRequested) {
                    int64_t pts = ts::videoPesPts(b, o);
                    if (pts >= 0 && !ptsAfter(cand_->splicePts, pts)) { // stara ruta je stigla do K
                        cand_->activeFrozen = true;
                        trySplice();
                        break; // ostatak stare rute se odbacuje
                    }
                }
                writePacket(b, o);
            }
        }
        evict();
        dataAvailable_.notify_all();
        ev = takeEvent();
    }
    fire(ev);
}

void TimeshiftBuffer::writePacket(const uint8_t *b, int o) {
    int pid = ts::pid(b, o);
    if (ts::payloadUnitStart(b, o)) {
        if (pid == ts::kPidPat) {
            activeSegment_->pat.assign(b + o, b + o + kPacketSize);
            activePmtPid_ = firstPmtPid(b, o);
        } else if (pid == activePmtPid_) {
            activeSegment_->pmt.assign(b + o, b + o + kPacketSize);
        }
    }
    if (ts::hasPcr(b, o)) {
        int64_t pcr = ts::pcrBase(b, o);
        if (lastPcr_ >= 0) {
            int64_t d = (pcr - lastPcr_) & kPtsMask;
            if (d <= kMaxPcrStep90k) {
                timeline90k_ += d;
            } else {
                discontinuities_++;
                diag_.w(kTag, std::string("PCR diskontinuitet (") + (d > kPtsMask / 2 ? "unazad" : "skok")
                        + "), vremenska osa nastavlja");
            }
        }
        lastPcr_ = pcr;
        timeIndex_.add(writeOffset_, timeline90k_, -1);
    }
    int64_t pts = ts::videoPesPts(b, o);
    if (pts >= 0) {
        lastVideoPts_ = pts;
        if (ts::randomAccessIndicator(b, o)) keys_.add(writeOffset_, timeline90k_, pts);
    }
    if (chunks_.empty() || chunks_.back()->len == kChunk) {
        chunks_.push_back(std::make_shared<TimeshiftChunk>(writeOffset_, timeline90k_));
    }
    TimeshiftChunk &c = *chunks_.back();
    std::memcpy(c.data + c.len, b + o, kPacketSize);
    c.len += kPacketSize;
    writeOffset_ += kPacketSize;
    bytes_ += kPacketSize;
}

void TimeshiftBuffer::appendCandidate(const uint8_t *b, int off, int len) {
    Candidate &c = *cand_;
    for (int o = off; o + kPacketSize <= off + len; o += kPacketSize) {
        if (!ts::sync(b, o)) continue;
        int pid = ts::pid(b, o);
        if (ts::payloadUnitStart(b, o)) {
            if (pid == ts::kPidPat) {
                c.pat.assign(b + o, b + o + kPacketSize);
                c.pmtPid = firstPmtPid(b, o);
            } else if (pid == c.pmtPid) {
                c.pmt.assign(b + o, b + o + kPacketSize);
            }
        }
        int64_t pts = ts::videoPesPts(b, o);
        if (pts >= 0 && ts::randomAccessIndicator(b, o)) c.keys.add(c.len, 0, pts);
        if (size_t(c.len) + kPacketSize > c.data.size()) {
            if (c.data.size() >= kCandidateMax) trimCandidate(c);
            else c.data.resize(c.data.size() * 2);
        }
        std::memcpy(c.data.data() + c.len, b + o, kPacketSize);
        c.len += kPacketSize;
    }
}

void TimeshiftBuffer::trimCandidate(Candidate &c) {
    if (c.keys.size() == 0) {
        c.len = 0;
        return;
    }
    int from = int(c.keys.offset(c.keys.size() - 1));
    int64_t keepPts = c.keys.pts(c.keys.size() - 1);
    std::memmove(c.data.data(), c.data.data() + from, size_t(c.len - from));
    c.len -= from;
    c.keys.clear();
    c.keys.add(0, 0, keepPts);
}

void TimeshiftBuffer::splice() {
    std::unique_ptr<Candidate> c = std::move(cand_);
    if (!c || c->spliceDataOffset < 0) {
        cand_ = std::move(c);
        return;
    }
    int64_t boundary = writeOffset_;
    activeRoute_ = c->routeId;
    activeSegment_ = std::make_shared<Segment>(Segment{boundary, c->routeId, c->quality, {}, {}});
    segments_.push_back(activeSegment_);
    activePmtPid_ = -1;
    writePacket(c->pat.data(), 0);
    writePacket(c->pmt.data(), 0);
    for (int o = int(c->spliceDataOffset); o + kPacketSize <= c->len; o += kPacketSize) writePacket(c->data.data(), o);
    pendingEvent_ = Boundary{c->routeId, c->quality, boundary};
    diag_.i(kTag, "granica kvaliteta G na " + std::to_string(boundary) + ": " + qualityName(c->quality) + " od PTS "
            + std::to_string(c->splicePts));
}

std::optional<TimeshiftBuffer::Boundary> TimeshiftBuffer::takeEvent() {
    std::optional<Boundary> e = pendingEvent_;
    pendingEvent_.reset();
    return e;
}

void TimeshiftBuffer::fire(const std::optional<Boundary> &ev) {
    if (!ev) return;
    Listener l;
    {
        std::lock_guard<std::mutex> g(mutex_);
        l = listener_;
    }
    if (l) l(ev->routeId, ev->quality, ev->offset);
}

void TimeshiftBuffer::evict() {
    int64_t newOldest = oldestOffset_;
    int64_t cutoff = timeline90k_ - capacity90k_;
    if (cutoff > 0 && timeIndex_.size() > 0) {
        int i = timeIndex_.floorTime(cutoff);
        if (i >= 0 && timeIndex_.time(i) < cutoff) i++;
        if (i >= 0 && i < timeIndex_.size()) newOldest = std::max(newOldest, timeIndex_.offset(i));
    }
    while (bytes_ > maxBytes_ && chunks_.size() > 1) {
        bytes_ -= chunks_.front()->len;
        chunks_.pop_front();
        newOldest = std::max(newOldest, chunks_.front()->start);
    }
    while (chunks_.size() > 1 && chunks_.front()->end() <= newOldest) {
        bytes_ -= chunks_.front()->len;
        chunks_.pop_front();
    }
    if (newOldest != oldestOffset_) {
        oldestOffset_ = newOldest;
        timeIndex_.removeBefore(oldestOffset_);
        keys_.removeBefore(oldestOffset_);
        while (segments_.size() > 1 && segments_[1]->startOffset <= oldestOffset_) segments_.erase(segments_.begin());
    }
}

int TimeshiftBuffer::firstPmtPid(const uint8_t *b, int o) {
    int po = ts::payloadOffset(b, o);
    if (po < 0) return -1;
    int p = o + po;
    p += 1 + b[p];
    if (p + 12 > o + kPacketSize) return -1;
    int sectionLength = ((b[p + 1] & 0x0F) << 8) | b[p + 2];
    int end = std::min(p + 3 + sectionLength - 4, o + kPacketSize);
    for (int q = p + 8; q + 4 <= end; q += 4) {
        int pn = (b[q] << 8) | b[q + 1];
        if (pn != 0) return ((b[q + 2] & 0x1F) << 8) | b[q + 3];
    }
    return -1;
}

bool TimeshiftBuffer::ptsAfter(int64_t a, int64_t b) {
    int64_t d = (a - b) & kPtsMask;
    return d != 0 && d < (int64_t(1) << 32);
}

// ------------------------------------------------------------------ upiti

BufferWindow TimeshiftBuffer::window() {
    std::lock_guard<std::mutex> g(mutex_);
    BufferWindow w;
    w.sessionId = sessionId_;
    w.oldestOffset = oldestOffset_;
    w.writeOffset = writeOffset_;
    w.oldestPlayable = keys_.size() > 0 ? keys_.offset(0) : -1;
    w.newestPlayable = keys_.size() > 0 ? keys_.offset(keys_.size() - 1) : -1;
    w.liveTimeMs = timeline90k_ / 90;
    w.oldestPlayableTimeMs = keys_.size() > 0 ? keys_.time(0) / 90 : timeline90k_ / 90;
    w.bytes = bytes_;
    w.segments = int(segments_.size());
    if (activeSegment_) w.writingQuality = activeSegment_->quality;
    return w;
}

int64_t TimeshiftBuffer::mediaTimeMs(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    int i = timeIndex_.floor(offset);
    return i >= 0 ? timeIndex_.time(i) / 90 : (keys_.size() > 0 ? keys_.time(0) / 90 : 0);
}

int64_t TimeshiftBuffer::lagMs(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    int i = timeIndex_.floor(offset);
    int64_t t = i >= 0 ? timeIndex_.time(i) : 0;
    return std::max<int64_t>(0, (timeline90k_ - t) / 90);
}

bool TimeshiftBuffer::isAvailable(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    return offset >= oldestOffset_ && offset <= writeOffset_;
}

int64_t TimeshiftBuffer::newestPlayable() {
    std::lock_guard<std::mutex> g(mutex_);
    return keys_.size() > 0 ? keys_.offset(keys_.size() - 1) : -1;
}

int64_t TimeshiftBuffer::oldestPlayable() {
    std::lock_guard<std::mutex> g(mutex_);
    return keys_.size() > 0 ? keys_.offset(0) : -1;
}

int64_t TimeshiftBuffer::playableAtOrBefore(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    int i = keys_.floor(offset);
    return i >= 0 ? keys_.offset(i) : -1;
}

int64_t TimeshiftBuffer::playableForPts(int64_t pts) {
    std::lock_guard<std::mutex> g(mutex_);
    int64_t best = -1;
    for (int k = 0; k < keys_.size(); k++) {
        if (!ptsAfter(keys_.pts(k), pts)) best = keys_.offset(k);
    }
    return best;
}

int TimeshiftBuffer::keyForPts(int64_t pts) const {
    int best = -1;
    for (int k = 0; k < keys_.size(); k++) {
        if (!ptsAfter(keys_.pts(k), pts)) best = k;
        else break;
    }
    return best;
}

int64_t TimeshiftBuffer::lagMsForPts(int64_t pts) {
    std::lock_guard<std::mutex> g(mutex_);
    int k = keyForPts(pts);
    if (k < 0) return -1;
    int64_t t = keys_.time(k) + ((pts - keys_.pts(k)) & kPtsMask);
    return std::max<int64_t>(0, (timeline90k_ - t) / 90);
}

std::shared_ptr<const Segment> TimeshiftBuffer::segmentForPts(int64_t pts) {
    std::lock_guard<std::mutex> g(mutex_);
    int k = keyForPts(pts);
    return k < 0 ? nullptr : segmentAtLocked(keys_.offset(k));
}

int64_t TimeshiftBuffer::keyPtsAt(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    int i = keys_.floor(offset);
    return i >= 0 ? keys_.pts(i) : -1;
}

int64_t TimeshiftBuffer::playableForPtsOrOldest(int64_t pts) {
    std::lock_guard<std::mutex> g(mutex_);
    int k = keyForPts(pts);
    return k >= 0 ? keys_.offset(k) : -1;
}

std::shared_ptr<Segment> TimeshiftBuffer::segmentAtLocked(int64_t offset) const {
    std::shared_ptr<Segment> s;
    for (const auto &seg : segments_) {
        if (seg->startOffset <= offset) s = seg;
        else break;
    }
    return s;
}

std::shared_ptr<const Segment> TimeshiftBuffer::segmentAt(int64_t offset) {
    std::lock_guard<std::mutex> g(mutex_);
    return segmentAtLocked(offset);
}

std::vector<std::shared_ptr<const Segment>> TimeshiftBuffer::segments() {
    std::lock_guard<std::mutex> g(mutex_);
    return {segments_.begin(), segments_.end()};
}

std::string TimeshiftBuffer::debugState() {
    std::lock_guard<std::mutex> g(mutex_);
    std::string s = "lastVideoPts=" + std::to_string(lastVideoPts_) + " keys=" + std::to_string(keys_.size());
    if (cand_) {
        s += std::string(" kandidat ") + qualityName(cand_->quality) + " bajtova=" + std::to_string(cand_->len)
                + " pat=" + (cand_->pat.empty() ? "false" : "true") + " pmt=" + (cand_->pmt.empty() ? "false" : "true")
                + " ključnih=" + std::to_string(cand_->keys.size());
        for (int k = 0; k < cand_->keys.size(); k++) s += " " + std::to_string(cand_->keys.pts(k));
    }
    return s;
}

int64_t TimeshiftBuffer::staleBytesDropped() {
    std::lock_guard<std::mutex> g(mutex_);
    return staleBytesDropped_;
}

int64_t TimeshiftBuffer::pcrDiscontinuities() {
    std::lock_guard<std::mutex> g(mutex_);
    return discontinuities_;
}

// ------------------------------------------------------------------ čitanje

std::shared_ptr<TimeshiftBuffer::Reader> TimeshiftBuffer::openReader(int64_t position) {
    std::lock_guard<std::mutex> g(mutex_);
    if (released_ || position < oldestOffset_ || position > writeOffset_) return nullptr;
    auto r = std::make_shared<Reader>();
    setPosition(*r, position);
    readers_.push_back(r);
    return r;
}

bool TimeshiftBuffer::reposition(Reader &r, int64_t position) {
    std::lock_guard<std::mutex> g(mutex_);
    if (r.closed_ || position < oldestOffset_ || position > writeOffset_) return false;
    setPosition(r, position);
    dataAvailable_.notify_all();
    return true;
}

void TimeshiftBuffer::setPosition(Reader &r, int64_t position) {
    r.pos_ = position;
    r.cur_.reset();
    std::shared_ptr<Segment> s = segmentAtLocked(position);
    if (s && !s->pat.empty() && !s->pmt.empty()) {
        r.prefix_ = s->pat;
        r.prefix_.insert(r.prefix_.end(), s->pmt.begin(), s->pmt.end());
    } else {
        r.prefix_.clear();
    }
    r.prefixPos_ = 0;
}

void TimeshiftBuffer::closeReader(const std::shared_ptr<Reader> &r) {
    if (!r) return;
    std::lock_guard<std::mutex> g(mutex_);
    r->closed_ = true;
    for (auto it = readers_.begin(); it != readers_.end(); ++it) {
        if (*it == r) {
            readers_.erase(it);
            break;
        }
    }
    dataAvailable_.notify_all();
}

int64_t TimeshiftBuffer::readerPosition(const Reader &r) {
    std::lock_guard<std::mutex> g(mutex_);
    return r.pos_;
}

int TimeshiftBuffer::read(Reader &r, uint8_t *dst, int off, int len, int64_t timeoutMs) {
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs);
    std::unique_lock<std::mutex> lock(mutex_);
    while (true) {
        if (r.closed_ || released_) return kReadClosed;
        if (r.pos_ < oldestOffset_) return kReadExpired;
        if (!r.prefix_.empty() && r.prefixPos_ < r.prefix_.size()) {
            int n = std::min(len, int(r.prefix_.size() - r.prefixPos_));
            std::memcpy(dst + off, r.prefix_.data() + r.prefixPos_, size_t(n));
            r.prefixPos_ += size_t(n);
            return n;
        }
        if (r.pos_ < writeOffset_) {
            std::shared_ptr<TimeshiftChunk> c = r.cur_;
            if (!c || r.pos_ < c->start || r.pos_ >= c->end() || !chunksContain(*c)) c = findChunk(r.pos_);
            if (!c) return kReadExpired;
            r.cur_ = c;
            int from = int(r.pos_ - c->start);
            int n = std::min(len, c->len - from);
            std::memcpy(dst + off, c->data + from, size_t(n));
            r.pos_ += n;
            return n;
        }
        if (std::chrono::steady_clock::now() >= deadline) return kReadWait;
        dataAvailable_.wait_until(lock, deadline);
    }
}

bool TimeshiftBuffer::chunksContain(const TimeshiftChunk &c) const {
    return !chunks_.empty() && c.start >= chunks_.front()->start;
}

std::shared_ptr<TimeshiftChunk> TimeshiftBuffer::findChunk(int64_t pos) const {
    for (auto it = chunks_.rbegin(); it != chunks_.rend(); ++it) { // čitač je najčešće blizu LIVE ivice
        if ((*it)->start <= pos) return pos < (*it)->end() ? *it : nullptr;
    }
    return nullptr;
}

} // namespace m11
