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
import java.util.HashSet;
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

    /**
     * How long an answer of "no figure for this track" is believed. A server whose loudness
     * scan has not been run gives that answer for the whole library, and if it were believed
     * for ever the feature would stay dead there even after the admin runs the scan.
     */
    private static final long EMPTY_ANSWER_MILLIS = 7L * 24 * 60 * 60 * 1000;

    /** told when a figure arrives late, so a track already playing can still be corrected */
    public interface Listener {
        void onGainResolved(String id);
    }

    /** read from the playback thread, written from the executors */
    private static final Map<String, Float> trackGains = new ConcurrentHashMap<>();
    private static final Map<String, Float> albumGains = new ConcurrentHashMap<>();

    /**
     * Everything there is a usable answer for, including tracks the server recently had no
     * figure for. Without that second kind, an unmeasured library would be asked about again
     * on every queue.
     */
    private static final Set<String> answered = Collections.newSetFromMap(new ConcurrentHashMap<>());

    /** what is playing comes first: a sweep of the whole library must not get in front of it */
    private static final ExecutorService queueExecutor = Executors.newSingleThreadExecutor();
    private static final ExecutorService sweepExecutor = Executors.newSingleThreadExecutor();

    private static volatile Listener listener;
    private static volatile boolean loaded;

    /** bumped by forget, so a reply that was already in flight is not written back in */
    private static volatile int generation;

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
     * @return the gain measured across the whole album this track belongs to, or null when the
     *         server has none. Most libraries have far fewer of these than track figures.
     */
    public static Float albumGainOf(String id) {
        return id == null ? null : albumGains.get(id);
    }

    /**
     * Learns the loudness of everything in the list, starting at the track about to play.
     * Returns at once: only the first time a track is seen is there anything to wait for, and
     * the listener covers that case.
     *
     * @param position index of the track that is starting, so that it lands in the first
     *                 request rather than the twenty-fifth
     */
    public static void ensure(List<Song> songs, int position) {
        if (songs == null || songs.isEmpty()) return;

        int start = position > 0 && position < songs.size() ? position : 0;

        List<String> ids = new ArrayList<>(songs.size());
        for (int i = 0; i < songs.size(); i++) {
            Song song = songs.get((start + i) % songs.size());
            if (song != null && song.id != null) ids.add(song.id);
        }

        if (ids.isEmpty()) return;

        queueExecutor.execute(() -> {
            load();
            request(missing(ids));
        });
    }

    /** for callers with no notion of a current track, such as a download batch */
    public static void ensure(List<Song> songs) {
        ensure(songs, 0);
    }

    /**
     * Asks about everything the app already holds a row for: the saved queue, the library it
     * has browsed, and above all the downloads, which were fetched before any of this existed.
     * Without it a library already on the phone stays unnormalized offline until every one of
     * its tracks has been played once with a connection. Tracks the server had nothing for a
     * week ago come round again, in case its loudness scan has run since.
     */
    public static void sweep() {
        sweepExecutor.execute(() -> {
            load();

            long since = System.currentTimeMillis() - EMPTY_ANSWER_MILLIS;
            List<String> candidates = App.getDatabase().gainDao().getIdsNeedingGain(since);

            // the query has already applied the freshness rule, so its answer outranks whatever
            // was decided when the table was read at startup
            answered.removeAll(candidates);

            List<String> missing = missing(candidates);
            if (missing.isEmpty()) return;

            Log.i(TAG, String.format("asking the server how loud %d songs are", missing.size()));
            request(missing);
        });
    }

    /**
     * Throws away everything learned and starts over. The one way out of a library that was
     * swept before the server had measured anything, since those tracks are otherwise answered
     * for and never asked about again.
     */
    public static void forget() {
        sweepExecutor.execute(() -> {
            synchronized (ReplayGainStore.class) {
                generation++;

                App.getDatabase().gainDao().deleteGains();

                trackGains.clear();
                albumGains.clear();
                answered.clear();

                // the table is empty now, so there is nothing left to read back
                loaded = true;
            }

            Log.i(TAG, "forgot every stored loudness figure");

            // the sweep covers the queue being played as well, which is the whole point: a
            // refresh that only restored the downloads would silently un-normalize the rest
            sweep();
        });
    }

    /** reads the table once, so that every later lookup is a lookup and not a query */
    private static synchronized void load() {
        if (loaded) return;

        long stale = System.currentTimeMillis() - EMPTY_ANSWER_MILLIS;

        for (SongGain row : App.getDatabase().gainDao().getGains()) {
            if (row.track != null) trackGains.put(row.id, row.track);
            if (row.album != null) albumGains.put(row.id, row.album);

            // an empty answer only counts as an answer while it is still fresh
            if (row.track != null || row.album != null || row.asked > stale) answered.add(row.id);
        }

        loaded = true;
    }

    private static List<String> missing(List<String> ids) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();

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
        int asOf = generation;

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

            long now = System.currentTimeMillis();

            List<SongGain> rows = new ArrayList<>();
            int measured = 0;
            int albums = 0;

            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;

                String id = item.optString("Id", null);
                if (id == null || id.isEmpty()) continue;

                // an album the server never measured whole has the field left out entirely,
                // so a flat zero that does arrive is a real measurement and is kept
                Float track = number(item, "NormalizationGain");
                Float album = number(item, "AlbumNormalizationGain");

                rows.add(new SongGain(id, track, album, now));

                if (track != null) measured++;
                if (album != null) albums++;
            }

            if (rows.isEmpty()) return;

            Listener current = listener;

            synchronized (ReplayGainStore.class) {
                // everything was thrown away while this was in flight, so it is answering a
                // question nobody is asking any more
                if (asOf != generation) return;

                // the table first, so nothing is reported as known before it would survive a restart
                App.getDatabase().gainDao().insertGains(rows);

                for (SongGain row : rows) {
                    if (row.track != null) trackGains.put(row.id, row.track);
                    if (row.album != null) albumGains.put(row.id, row.album);

                    answered.add(row.id);
                }
            }

            for (SongGain row : rows) {
                if (current != null && (row.track != null || row.album != null)) {
                    current.onGainResolved(row.id);
                }
            }

            Log.i(TAG, String.format("learned the loudness of %d of %d songs, %d with an album figure",
                    measured, ids.size(), albums));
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
