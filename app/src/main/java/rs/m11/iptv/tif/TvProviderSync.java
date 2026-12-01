package rs.m11.iptv.tif;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import m11.core.model.EpgEvent;
import m11.core.model.Service;
import m11.core.platform.Diag;

/**
 * TIF-02 TV Provider Sync (HLR-048): objavljuje servise kao kanale sopstvenog TV ulaza i programe kao emisije.
 * Stabilan identitet: TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID = ServiceId iz REST-a (FR-048.01/03), pa
 * ponovna sinhronizacija ažurira postojeći red umesto da pravi duplikat (FR-048.02). Ako TV Provider nije dostupan
 * na image-u (R01), koriste se sopstveni URI-ji kanala {@code m11://service/<id>} i aplikacija radi dalje.
 * Pozivati iz pozadinske niti.
 */
public final class TvProviderSync {
    private static final String TAG = "TIF-02";
    private final Context context;
    private final String inputId;
    private final Diag diag;
    private final Map<String, Uri> channelUris = new ConcurrentHashMap<>();
    private final Map<Long, String> serviceByChannelId = new ConcurrentHashMap<>();
    private volatile boolean providerAvailable = true;

    public TvProviderSync(Context context, String inputId, Diag diag) {
        this.context = context.getApplicationContext();
        this.inputId = inputId;
        this.diag = diag;
    }

    public boolean providerAvailable() {
        return providerAvailable;
    }

    /** URI kanala za TvView.tune(inputId, uri). */
    public Uri channelUri(String serviceId) {
        Uri u = channelUris.get(serviceId);
        return u != null ? u : fallbackUri(serviceId);
    }

    static Uri fallbackUri(String serviceId) {
        return Uri.parse("m11://service/" + serviceId);
    }

    /** ServiceId za URI kanala iz onTune (FR-047.03), ili null. */
    public String serviceIdFor(Uri channelUri) {
        if (channelUri == null) return null;
        if ("m11".equals(channelUri.getScheme())) return channelUri.getLastPathSegment();
        try {
            long id = ContentUris.parseId(channelUri);
            String s = serviceByChannelId.get(id);
            if (s != null) return s;
            try (Cursor c = context.getContentResolver().query(channelUri,
                    new String[]{TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            }
        } catch (RuntimeException e) {
            diag.w(TAG, "URI kanala nije prepoznat: " + channelUri + " – " + e.getMessage());
        }
        return null;
    }

    /** FR-048.01–03: kanali bez duplikata; uklonjeni servisi se brišu iz TV Provider-a. */
    public void syncChannels(List<Service> services) {
        ContentResolver cr = context.getContentResolver();
        Uri channelsUri = TvContract.buildChannelsUriForInput(inputId);
        try {
            Map<String, Long> existing = new HashMap<>();
            try (Cursor c = cr.query(channelsUri, new String[]{TvContract.Channels._ID,
                    TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    String sid = c.getString(1);
                    if (sid == null || existing.containsKey(sid)) {
                        cr.delete(TvContract.buildChannelUri(c.getLong(0)), null, null); // nepoznat ili duplikat
                    } else {
                        existing.put(sid, c.getLong(0));
                    }
                }
            }
            int inserted = 0, updated = 0;
            for (Service s : services) {
                ContentValues v = new ContentValues();
                v.put(TvContract.Channels.COLUMN_INPUT_ID, inputId);
                v.put(TvContract.Channels.COLUMN_DISPLAY_NUMBER, Integer.toString(s.number));
                v.put(TvContract.Channels.COLUMN_DISPLAY_NAME, s.name);
                v.put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, s.id);
                v.put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_OTHER);
                v.put(TvContract.Channels.COLUMN_SERVICE_TYPE, TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO);
                if (s.programNumber > 0) v.put(TvContract.Channels.COLUMN_SERVICE_ID, s.programNumber);
                Long id = existing.remove(s.id);
                Uri uri;
                if (id != null) {
                    uri = TvContract.buildChannelUri(id);
                    cr.update(uri, v, null, null);
                    updated++;
                } else {
                    uri = cr.insert(TvContract.Channels.CONTENT_URI, v);
                    inserted++;
                }
                if (uri != null) {
                    channelUris.put(s.id, uri);
                    serviceByChannelId.put(ContentUris.parseId(uri), s.id);
                }
            }
            for (Map.Entry<String, Long> gone : existing.entrySet()) { // servis uklonjen iz kataloga
                cr.delete(TvContract.buildChannelUri(gone.getValue()), null, null);
                channelUris.remove(gone.getKey());
                serviceByChannelId.remove(gone.getValue());
            }
            providerAvailable = true;
            diag.i(TAG, "kanali u TV Provider-u: novih " + inserted + ", ažuriranih " + updated
                    + ", uklonjenih " + existing.size());
        } catch (RuntimeException e) {
            providerAvailable = false;
            diag.e(TAG, "TV Provider nije dostupan (R01), koriste se m11:// URI-ji: " + e);
        }
    }

    /** FR-048.04: programi povezani sa kanalima; stari programi kanala se zamenjuju. */
    public void syncPrograms(Map<String, List<EpgEvent>> eventsByService) {
        if (!providerAvailable) return;
        ContentResolver cr = context.getContentResolver();
        int total = 0;
        try {
            for (Map.Entry<String, List<EpgEvent>> e : eventsByService.entrySet()) {
                Uri ch = channelUris.get(e.getKey());
                if (ch == null) continue;
                long channelId = ContentUris.parseId(ch);
                cr.delete(TvContract.buildProgramsUriForChannel(channelId), null, null);
                List<ContentValues> rows = new ArrayList<>();
                for (EpgEvent ev : e.getValue()) {
                    ContentValues v = new ContentValues();
                    v.put(TvContract.Programs.COLUMN_CHANNEL_ID, channelId);
                    v.put(TvContract.Programs.COLUMN_TITLE, ev.title);
                    if (ev.description != null) v.put(TvContract.Programs.COLUMN_SHORT_DESCRIPTION, ev.description);
                    if (ev.imageUrl != null) { // slika emisije u TV vodiču sistema (Live Channels)
                        v.put(TvContract.Programs.COLUMN_POSTER_ART_URI, ev.imageUrl);
                        v.put(TvContract.Programs.COLUMN_THUMBNAIL_URI, ev.imageUrl);
                    }
                    v.put(TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, ev.startUtcMs);
                    v.put(TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, ev.endUtcMs);
                    rows.add(v);
                }
                total += cr.bulkInsert(TvContract.Programs.CONTENT_URI, rows.toArray(new ContentValues[0]));
            }
            diag.i(TAG, "programi u TV Provider-u: " + total);
        } catch (RuntimeException ex) {
            diag.w(TAG, "programi nisu upisani u TV Provider: " + ex);
        }
    }
}
