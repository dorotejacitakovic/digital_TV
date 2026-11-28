package m11.core.playback;

import m11.core.buffer.TimeshiftBuffer;

/**
 * Ugovor prema Playback Adapter-u (MW-10, API 9.4): povezuje Timeshift bafer sa playerom. Na Androidu ga
 * implementira adapter nad Media3 ExoPlayer-om (player radi demux i dekodiranje, D25); u testovima jezgra –
 * simulirani player. Pozivi dolaze iz niti middleware-a; događaji mogu stići iz bilo koje niti.
 */
public interface PlayerPort {
    interface Events {
        /** Prvi kadar posle prepare(token) je stvarno prikazan (TIF notifyVideoAvailable, FR-047.05). */
        void onFirstFrame(long token);

        /** Čitanje je naišlo na prepisanu poziciju (EXPIRED) tokom reprodukcije. */
        void onReadExpired(long token);

        void onPlaybackError(long token, String message);
    }

    void setEvents(Events events);

    /**
     * Pripremi čitanje bafera od reproduktivne pozicije i pokreni reprodukciju (ili ostani pauziran).
     * Svaka priprema ima novi token; događaji sa starim tokenom se zanemaruju (FR-046.04).
     */
    void prepare(long token, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady);

    void play();

    void pause();

    /** PTS (90 kHz) kadra koji se trenutno prikazuje, ili -1 ako još nije poznat. */
    long currentPts();

    /** Jačina izlaza 0.0–1.0 (FR-047.06: zahtev za jačinu iz TIF sesije). */
    void setVolume(float volume);

    /** Zaustavlja čitanje i reprodukciju (nova sesija ili kraj); izlaz (Surface) ostaje povezan. */
    void stop();
}
