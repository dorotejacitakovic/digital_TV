package m11.core.api;

import m11.core.model.ErrorCode;
import m11.core.model.Notice;
import m11.core.model.PlaybackStatus;
import m11.core.model.Service;
import m11.core.model.StreamInfo;

import java.util.List;

/**
 * Povratni događaji IPTV API-ja (API 9.2). Pozivaju se iz niti middleware-a; aplikacija ih prenosi u UI nit.
 * Model (APP-03) se menja samo na osnovu ovih potvrđenih podataka (TR-007, TR-008).
 */
public interface IptvListener {
    /** Tačno jednom za svaki prihvaćeni RequestId (SC-01). */
    default void operationFinished(long requestId, IptvApi.Command command, Outcome outcome, ErrorCode error) { }

    default void statusChanged(PlaybackStatus status) { }

    default void servicesChanged(List<Service> services) { }

    default void epgChanged() { }

    default void streamInfoChanged(StreamInfo info) { }

    /** active=true prikazuje obaveštenje; active=false uklanja trajno obaveštenje (npr. NO_SIGNAL, FR-044.02). */
    default void notice(Notice notice, boolean active) { }
}
