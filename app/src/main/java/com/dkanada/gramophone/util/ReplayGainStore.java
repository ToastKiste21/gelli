package com.dkanada.gramophone.util;

import android.text.TextUtils;
import android.util.Log;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.database.SongGain;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.network.JellyfinAuth;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Remembers how loud the server measured each track, so playback never has to ask.
 *
 * <p>The figure is already inside the item responses this app makes anyway - the server attaches
 * it to every audio item without being asked - but the api client this app is built on predates
 * the field and drops it. So it is read back in bulk, a hundred tracks per request, and kept in
 * a table of its own. After the first pass a track's loudness is known before it starts, which
 * is the only way to apply it without a jump, and known offline, which is the only way
 * downloads get normalized at all.
 */
public final class ReplayGainStore {
    private static final String TAG = ReplayGainStore.class.getSimpleName();

    /** the server takes a long id list, but one failed request should not cost the whole queue */
    private static final int BATCH_SIZE = 100;

    /** told when a figure arrives late, so a track already playing can still be corrected */
    public interface Listener {
        void onGainResolved(String id);
    }

    /** read from the playback thread, written from the executors */
    private static final Map<String, Float> trackGains = new ConcurrentHashMap<>();
    private static final Map<String, Float> albumGains = new ConcurrentHashMap<>();

    /**
     * Everything the server has already answered for, including tracks it had no figure for.
     * Without that second kind, an unmeasured library would be asked about again on every
     * queue for ever.
     */
    private static final Set<String> answered = Collections.newSetFromMap(new ConcurrentHashMap<>());

    /** what is playing comes first: a sweep of the whole library must not get in front of it */
    private static final ExecutorService queueExecutor = Executors.newSingleThreadExecutor();
    private static final ExecutorService sweepExecutor = Executors.newSingleThreadExecutor();

    private static volatile Listener listener;
    private static volatile boolean loaded;

    private ReplayGainStore() {
    }

    public static void setListener(Listener value) {
        listener = value;
    }

    /**
     * @return the track's gain in dB, or null when the server has no figure for it or has not
     *         been asked yet. The listener is what tells those two apart, after the fact.
     */
    public static Float gainOf(String id) {
        return id == null ? null : trackGains.get(id);
    }

    /**
     * @return the gain measured across the track's album, or null when there is none
     */
    public static Float albumGainOf(String id) {
        return id == null ? null : albumGains.get(id);
    }

    /**
     * Learns the loudness of everything in the list. Returns at once: only the first time a
     * track is seen is there anything to wait for, and the listener covers that case.
     */
    public static void ensure(List<Song> songs) {
        if (songs == null || songs.isEmpty()) return;

        List<String> ids = new ArrayList<>(songs.size());
        for (Song song : songs) {
            if (song != null && song.id != null) ids.add(song.id);
        }

        if (ids.isEmpty()) return;

        queueExecutor.execute(() -> {
            load();
            request(missing(ids));
        });
    }

    /**
     * Asks about the downloads, which were fetched before any of this existed. Without it a
     * library already on the phone stays unnormalized offline until every one of its tracks has
     * been played once with a connection.
     */
    public static void sweepDownloads() {
        sweepExecutor.execute(() -> {
            load();

            List<String> missing = missing(App.getDatabase().gainDao().getCachedIdsWithoutGain());
            if (missing.isEmpty()) return;

            Log.i(TAG, String.format("asking the server how loud %d downloaded songs are", missing.size()));
            request(missing);
        });
    }

    /** reads the table once, so that every later lookup is a lookup and not a query */
    private static synchronized void load() {
        if (loaded) return;

        for (SongGain row : App.getDatabase().gainDao().getGains()) {
            answered.add(row.id);

            if (row.track != null) trackGains.put(row.id, row.track);
            if (row.album != null) albumGains.put(row.id, row.album);
        }

        loaded = true;
    }

    private static List<String> missing(List<String> ids) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();

        for (String id : ids) {
            if (id == null || answered.contains(id) || !seen.add(id)) continue;

            out.add(id);
        }

        return out;
    }

    private static void request(List<String> ids) {
        for (int i = 0; i < ids.size(); i += BATCH_SIZE) {
            requestChunk(ids.subList(i, Math.min(i + BATCH_SIZE, ids.size())));
        }
    }

    private static void requestChunk(List<String> ids) {
        String userId = App.getApiClient() != null ? App.getApiClient().getCurrentUserId() : null;
        String authorization = JellyfinAuth.header();

        // before a login there is nobody to ask on behalf of. Nothing is recorded as answered,
        // so the next queue after the token arrives asks about these again
        if (userId == null || authorization == null) return;

        HttpURLConnection connection = null;

        try {
            String url = App.getApiClient().getApiUrl()
                    + "/Users/" + userId
                    + "/Items?Ids=" + TextUtils.join(",", ids);

            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty(JellyfinAuth.AUTH_HEADER, authorization);

            int code = connection.getResponseCode();
            if (code != 200) {
                Log.w(TAG, "HTTP " + code + " asking for the loudness of " + ids.size() + " songs");
                return;
            }

            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }

            JSONArray items = new JSONObject(body.toString()).optJSONArray("Items");
            if (items == null) return;

            List<SongGain> rows = new ArrayList<>();
            int measured = 0;

            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;

                String id = item.optString("Id", null);
                if (id == null || id.isEmpty()) continue;

                Float track = number(item, "NormalizationGain");
                Float album = number(item, "AlbumNormalizationGain");

                // a flat zero is what the server sends for an album it never measured whole
                if (album != null && album == 0f) album = null;

                rows.add(new SongGain(id, track, album));
                if (track != null) measured++;
            }

            if (rows.isEmpty()) return;

            // the table first, so nothing is reported as known before it would survive a restart
            App.getDatabase().gainDao().insertGains(rows);

            Listener current = listener;

            for (SongGain row : rows) {
                if (row.track != null) trackGains.put(row.id, row.track);
                if (row.album != null) albumGains.put(row.id, row.album);

                answered.add(row.id);

                if (current != null && row.track != null) current.onGainResolved(row.id);
            }

            Log.i(TAG, String.format("learned the loudness of %d of %d songs", measured, ids.size()));
        } catch (Exception exception) {
            // nothing is recorded, so the next queue holding these asks again
            Log.w(TAG, "could not ask the server how loud these songs are", exception);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static Float number(JSONObject item, String name) {
        if (!item.has(name) || item.isNull(name)) return null;

        double value = item.optDouble(name, Double.NaN);

        // a figure that is not a number would silence or blast the track, so it is no figure
        if (Double.isNaN(value) || Double.isInfinite(value)) return null;

        return (float) value;
    }
}
