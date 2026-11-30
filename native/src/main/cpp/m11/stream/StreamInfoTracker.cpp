#include "StreamInfoTracker.h"

namespace m11 {

namespace {
constexpr const char *kTag = "PSI";
}

/**
 * Grana TS-a ka sopstvenom PSI parseru za jednu rutu. Parser radi u niti prijema; rezultati idu u nit petlje.
 * Ruta poseduje ovaj objekat (addOwnedSink), pa on živi koliko i ruta (nema visećeg pokazivača posle promene rute).
 */
class StreamInfoTracker::PsiTap final : public TsSink, public ts::PsiParser::Listener {
public:
    PsiTap(StreamInfoTracker &owner, int64_t routeId, int expectedProgram) : owner_(owner), routeId_(routeId), parser_(*this) {
        parser_.setExpectedProgram(expectedProgram);
    }

    void onTs(int64_t, const uint8_t *ts, int off, int len) override {
        parser_.feed(ts, off, len);
        crcErrors = parser_.crcErrors();
    }

    void onPat(const std::shared_ptr<const ts::PatTable> &pat) override {
        StreamInfoTracker *o = &owner_;
        int64_t id = routeId_;
        owner_.loop_.post([o, id, pat] { o->applyPat(id, pat); });
    }

    void onPmt(const std::shared_ptr<const ts::PmtTable> &pmt) override {
        StreamInfoTracker *o = &owner_;
        int64_t id = routeId_;
        owner_.loop_.post([o, id, pmt] { o->applyPmt(id, pmt); });
    }

    void onSectionError(const std::string &reason) override {
        owner_.diag_.w(kTag, "ruta " + std::to_string(routeId_) + ": " + reason);
    }

    std::atomic<int> crcErrors{0};

private:
    StreamInfoTracker &owner_;
    const int64_t routeId_;
    ts::PsiParser parser_;
};

StreamInfoTracker::StreamInfoTracker(EventLoop &loop, Diag &diag, TimeshiftBuffer &buffer, int64_t psiTimeoutMs)
        : loop_(loop), diag_(diag), buffer_(buffer), psiTimeoutMs_(psiTimeoutMs) {}

void StreamInfoTracker::newRoute(const std::shared_ptr<MediaRoute> &route, const Service &service, Quality quality) {
    int64_t id = route->routeId;
    routeId_ = id;
    service_ = service;
    quality_ = quality;
    route_ = route;
    pat_.reset();
    pmt_.reset();
    state_ = PsiState::Waiting;
    tap_ = std::make_shared<PsiTap>(*this, id, service.programNumber);
    route->addOwnedSink(tap_);
    loop_.cancel(timeout_);
    timeout_ = loop_.schedule([this, id] {
        if (routeId_ == id && state_ == PsiState::Waiting) {
            state_ = PsiState::Timeout; // t. 22: čekanje i logovanje se nastavljaju
            diag_.w(kTag, "PAT/PMT nisu primljeni za " + std::to_string(psiTimeoutMs_) + " ms (ruta " + std::to_string(id) + ")");
            if (changed_) changed_();
        }
    }, psiTimeoutMs_);
    if (changed_) changed_();
}

void StreamInfoTracker::applyPat(int64_t routeId, std::shared_ptr<const ts::PatTable> t) {
    if (routeId != routeId_) return;
    pat_ = std::move(t);
    diag_.i(kTag, pat_->toString());
    update();
}

void StreamInfoTracker::applyPmt(int64_t routeId, std::shared_ptr<const ts::PmtTable> t) {
    if (routeId != routeId_) return;
    pmt_ = std::move(t);
    diag_.i(kTag, pmt_->toString());
    if (service_ && service_->programNumber > 0 && pmt_->programNumber != service_->programNumber) {
        // t. 11: reprodukcija se ne prekida; greška konfiguracije se prikazuje u panelu i loguje.
        diag_.e(kTag, "program_number " + std::to_string(pmt_->programNumber) + " ne odgovara katalogu ("
                + std::to_string(service_->programNumber) + ") za " + service_->id);
    }
    update();
}

void StreamInfoTracker::update() {
    if (pat_ && pmt_) {
        if (pat_->pmtPidOf(pmt_->programNumber) < 0) diag_.w(kTag, "FR-040.02: program iz PMT-a nije u PAT-u");
        state_ = PsiState::Received;
    }
    if (changed_) changed_();
}

void StreamInfoTracker::clear() {
    loop_.cancel(timeout_);
    timeout_ = 0;
    routeId_ = -1;
    service_.reset();
    tap_.reset();
    route_.reset();
    pat_.reset();
    pmt_.reset();
}

StreamInfoSnapshot StreamInfoTracker::snapshot() {
    StreamInfoSnapshot s;
    if (!service_) return s;
    s.serviceId = service_->id;
    s.quality = quality_;
    s.psiState = state_;
    s.pat = pat_;
    s.pmt = pmt_;
    s.expectedProgramNumber = service_->programNumber;
    s.crcErrors = tap_ ? tap_->crcErrors.load() : 0;
    if (route_) {
        RtpStats st = route_->receiver().stats();
        s.rtpPackets = st.rtpPackets;
        s.rtpLost = st.lostPackets;
        s.bitrateBps = st.bitrateBps;
    }
    s.bufferedMs = buffer_.window().availableMs();
    s.bufferCapacityMs = buffer_.capacityMs();
    return s;
}

} // namespace m11
