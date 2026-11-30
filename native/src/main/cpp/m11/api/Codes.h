// Kodovi koji prelaze JNI granicu kao ordinal: isti redosled kao Java enumi u modulu :core
// (IptvApi.State, IptvApi.Command, Outcome, ErrorCode, Notice, PlaybackMode). Promena redosleda mora biti ista
// na obe strane.
#pragma once

namespace m11 {

enum class ApiState { New, Initializing, Ready, OperationPending, Releasing, Closed };

enum class Command { Initialize, RefreshServices, RefreshEpg, Tune, Pause, Resume, GoLive, SetQuality, Volume, Release };

enum class Outcome { Success, Failed, Cancelled };

enum class ErrorCode { InvalidService, InvalidState, Busy, NetworkError, Timeout, MediaError, BufferExpired, NotAvailable, Cancelled };

enum class Notice {
    InvalidNumber, ChannelUnavailable, WaitForChannelChange, QualityOnlyInLive, QualityChangeFailed,
    PausePositionExpired, RestUnavailable, EpgStale, NoSignal, SignalUnavailable
};

/** Trajna obaveštenja (prikazuju se dok se stanje ne promeni) – isto kao Notice.persistent u Javi. */
inline bool noticePersistent(Notice n) {
    return n == Notice::RestUnavailable || n == Notice::EpgStale || n == Notice::NoSignal;
}

enum class PlaybackMode { Live, Paused, Delayed };

/** Neposredna potvrda (Ack): requestId > 0 = prihvaćeno, inače odbijeno uz razlog. */
struct Ack {
    long long requestId;
    ErrorCode error;

    static Ack accepted(long long id) { return {id, ErrorCode::InvalidState}; }
    static Ack rejected(ErrorCode e) { return {0, e}; }
    bool ok() const { return requestId > 0; }
};

} // namespace m11
