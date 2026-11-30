package m11.core.api;

import m11.core.model.EpgEvent;
import m11.core.model.NowNext;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.playback.PlaybackController;

import java.util.List;

/**
 * Ugovor IPTV API-ja prema aplikaciji i TV ulazu (API 9.2). Implementiraju ga Java middleware ({@link IptvApi},
 * modul :core) i nativni middleware (C++, modul :native), pa korisnički interfejs i TIF sesija rade isto nad oba.
 *
 * <p>Komande odmah vraćaju {@link Ack}; ishod stiže kasnije kroz {@link IptvListener#operationFinished} (tačno
 * jednom po prihvaćenom zahtevu). Upiti vraćaju poslednje potvrđeno stanje bez čekanja na mrežu.
 */
public interface Iptv {

    // ------------------------------------------------------------------ slušaoci i upiti
    void subscribe(IptvListener l);

    void unsubscribe(IptvListener l);

    IptvApi.State state();

    PlaybackStatus getStatus();

    List<Service> getServices();

    /** null ako nema aktivnog toka. */
    StreamInfo getStreamInfo();

    NowNext getNowNext(String serviceId);

    List<EpgEvent> getEpg(String serviceId, long fromUtcMs, long toUtcMs);

    /** Susedni servis kružno od zadatog (ili od poslednjeg traženog), bez promene stanja. */
    Service adjacentService(String fromServiceId, int direction);

    Service serviceByNumber(int number);

    void reportInvalidNumber();

    boolean isEpgStale();

    /** Izlaz jačine (na Androidu: TvView → TIF sesija → player). */
    void setVolumeOutput(PlaybackController.VolumeOutput out);

    // ------------------------------------------------------------------ životni ciklus
    Ack initialize();

    /** Poslednji TV ulaz je zatvoren; katalog i API ostaju dostupni za sledeći onTune. */
    void endTvSession();

    Ack release();

    // ------------------------------------------------------------------ servisi i EPG
    Ack refreshServices();

    Ack refreshEpg();

    Ack ensureEpgFresh();

    // ------------------------------------------------------------------ izbor servisa
    Ack tuneDefault();

    Ack tune(String serviceId);

    Ack tuneNumber(int number);

    Ack zap(int direction);

    // ------------------------------------------------------------------ lokalna reprodukcija i kvalitet
    Ack pause();

    Ack resume();

    Ack goLive();

    Ack setQuality(Quality q);

    // ------------------------------------------------------------------ zvuk
    Ack volumeStep(int direction);

    Ack setVolume(int level);

    Ack setMuted(boolean muted);

    Ack toggleMute();
}
