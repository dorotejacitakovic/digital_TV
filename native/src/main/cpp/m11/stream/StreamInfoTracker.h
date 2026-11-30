// MW-12 Stream Info: povezuje rezultate sopstvenog PSI parsera (MW-11) sa identitetom aktivnog servisa i priprema
// podatke za tehnički panel (HLR-040, HLR-041). Za svaku rutu se pravi novi parser koji dobija kopiju TS-a iz niti
// prijema (metadata putanja); rezultati se predaju niti petlje i primenjuju samo ako pripadaju aktuelnoj ruti
// (FR-040.04/05). Ne upravlja dekoderom. C++ port m11.core.stream.StreamInfoTracker.
#pragma once

#include "m11/buffer/TimeshiftBuffer.h"
#include "m11/platform/Diag.h"
#include "m11/platform/EventLoop.h"
#include "m11/service/Services.h"
#include "m11/session/MediaRoute.h"
#include "m11/ts/PsiParser.h"

#include <atomic>
#include <functional>
#include <memory>
#include <optional>
#include <string>

namespace m11 {

enum class PsiState { Waiting, Received, Timeout };

/** Snimak za tehnički panel (API 9.8 StreamInfo); serviceId prazan = nema aktivnog toka. */
struct StreamInfoSnapshot {
    std::string serviceId;
    Quality quality = Quality::Medium;
    PsiState psiState = PsiState::Waiting;
    std::shared_ptr<const ts::PatTable> pat;
    std::shared_ptr<const ts::PmtTable> pmt;
    int expectedProgramNumber = -1;
    int crcErrors = 0;
    int64_t rtpPackets = 0;
    int64_t rtpLost = 0;
    int64_t bitrateBps = 0;
    int64_t bufferedMs = 0;
    int64_t bufferCapacityMs = 0;
};

class StreamInfoTracker {
public:
    StreamInfoTracker(EventLoop &loop, Diag &diag, TimeshiftBuffer &buffer, int64_t psiTimeoutMs);

    void setChangeListener(std::function<void()> l) { changed_ = std::move(l); }

    /** Nova ruta (servis ili kvalitet): stari podaci se brišu odmah, novi se prikazuju po prvoj validnoj PAT+PMT. */
    void newRoute(const std::shared_ptr<MediaRoute> &route, const Service &service, Quality quality);
    void clear();
    /** Snimak; serviceId prazan ako nema aktivne rute (NOT_AVAILABLE). Samo iz niti petlje. */
    StreamInfoSnapshot snapshot();

private:
    class PsiTap;
    void applyPat(int64_t routeId, std::shared_ptr<const ts::PatTable> t);
    void applyPmt(int64_t routeId, std::shared_ptr<const ts::PmtTable> t);
    void update();

    EventLoop &loop_;
    Diag &diag_;
    TimeshiftBuffer &buffer_;
    const int64_t psiTimeoutMs_;
    std::function<void()> changed_;

    int64_t routeId_ = -1;
    std::optional<Service> service_;
    Quality quality_ = Quality::Medium;
    std::shared_ptr<PsiTap> tap_;
    std::shared_ptr<MediaRoute> route_;
    std::shared_ptr<const ts::PatTable> pat_;
    std::shared_ptr<const ts::PmtTable> pmt_;
    PsiState state_ = PsiState::Waiting;
    uint64_t timeout_ = 0;
};

} // namespace m11
