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
import java.util.concurrent.atomic.AtomicBoolean;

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
     * How long an incomplete answer is believed. A server whose loudness scan has not been run
     * answers "nothing" for the whole library, and if that were believed for ever the feature
     * would stay dead there even after the admin runs the scan.
     */
    private static final long INCOMPLETE_ANSWER_MILLIS = 7L * 24 * 60 * 60 * 1000;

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

    /** the sweep runs on every login and resume, and one waiting is as good as ten */
    private static final AtomicBoolean sweepWaiting = new AtomicBoolean();

    private static volatile Listener listener;
    private static volatile boolean loaded;

    /** bumped by a refresh, so a reply already in flight is not written back in */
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
     *         server has none. Most libraries have fewer of these than track figures.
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
     * its tracks has been played once with a connection.
     *
     * <p>This runs on every login and so on every resume of a content screen. One sweep
     * waiting is as good as ten, so a second is not queued behind the first.
     */
    public static void sweep() {
        if (!sweepWaiting.compareAndSet(false, true)) return;

        sweepExecutor.execute(() -> {
            sweepWaiting.set(false);

            load();

            long now = System.currentTimeMillis();
            List<String> candidates = App.getDatabase().gainDao()
                    .getIdsNeedingGain(now - INCOMPLETE_ANSWER_MILLIS, now);

            // the query has just applied the freshness rule, so its answer outranks whatever
            // was decided when the table was read at startup
            answered.removeAll(new HashSet<>(candidates));

            List<String> missing = missing(candidates);
            if (missing.isEmpty()) return;

            Log.i(TAG, String.format("asking the server how loud %d songs are", missing.size()));
            request(missing);
        });
    }

    /**
     * Asks the server again about every track it could be asked to play. The one way out of a
     * library that was read before the server had measured anything, since a track it answered
     * about is otherwise only asked about again when its answer goes stale.
     *
     * <p>Nothing is thrown away. The figures already in hand keep working until better ones
     * arrive, so doing this with no connection costs nothing and can simply be done again.
     */
    public static void refresh() {
        sweepExecutor.execute(() -> {
            load();

            synchronized (ReplayGainStore.class) {
                generation++;
                answered.clear();
            }

            List<String> ids = App.getDatabase().gainDao().getAllKnownIds();
            if (ids.isEmpty()) return;

            Log.i(TAG, String.format("asking the server about all %d known songs again", ids.size()));
            request(missing(ids));
        });
    }

    /** reads the table once, so that every later lookup is a lookup and not a query */
    private static synchronized void load() {
        if (loaded) return;

        long now = System.currentTimeMillis();
        long stale = now - INCOMPLETE_ANSWER_MILLIS;

        for (SongGain row : App.getDatabase().gainDao().getGains()) {
            if (row.track != null) trackGains.put(row.id, row.track);
            if (row.album != null) albumGains.put(row.id, row.album);

            // mirrors the query the sweep uses, so the two cannot disagree about who is done
            boolean complete = row.track != null && row.album != null;
            boolean fresh = row.asked > stale && row.asked <= now;

            if (complete || fresh) answered.add(row.id);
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
            // one failure means the server is unreachable or will not have us, and the next
            // ninety-nine requests would each wait out their own timeout to learn the same
            if (!requestChunk(ids.subList(i, Math.min(i + BATCH_SIZE, ids.size())))) return;
        }
    }

    /** @return false when the server could not be asked, so the rest of the run is pointless */
    private static boolean requestChunk(List<String> ids) {
        int asOf = generation;

        String userId = App.getApiClient() != null ? App.getApiClient().getCurrentUserId() : null;
        String authorization = JellyfinAuth.header();

        // before a login there is nobody to ask on behalf of. Nothing is recorded as answered,
        // so the next queue after the token arrives asks about these again
        if (userId == null || authorization == null) return false;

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
                return false;
            }

            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }

            JSONArray items = new JSONObject(body.toString()).optJSONArray("Items");
            if (items == null) return true;

            long now = System.currentTimeMillis();

            List<SongGain> rows = new ArrayList<>();
            Set<String> returned = new HashSet<>();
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
                returned.add(id);

                if (track != null) measured++;
                if (album != null) albums++;
            }

            // a track the server no longer knows about would otherwise stay a candidate and be
            // asked about on every sweep for the life of the install
            for (String id : ids) {
                if (!returned.contains(id)) rows.add(new SongGain(id, null, null, now));
            }

            if (rows.isEmpty()) return true;

            synchronized (ReplayGainStore.class) {
                // everything was dropped while this was in flight, so it answers a question
                // nobody is asking any more
                if (asOf != generation) return true;

                // the table first, so nothing is reported as known before it would survive a restart
                App.getDatabase().gainDao().insertGains(rows);

                for (SongGain row : rows) {
                    if (row.track != null) trackGains.put(row.id, row.track);
                    if (row.album != null) albumGains.put(row.id, row.album);

                    answered.add(row.id);
                }
            }

            Listener current = listener;

            if (current != null) {
                for (SongGain row : rows) {
                    if (row.track != null || row.album != null) current.onGainResolved(row.id);
                }
            }

            Log.i(TAG, String.format("learned the loudness of %d of %d songs, %d with an album figure",
                    measured, ids.size(), albums));

            return true;
        } catch (Exception exception) {
            // nothing is recorded, so the next queue holding these asks again
            Log.w(TAG, "could not ask the server how loud these songs are", exception);
            return false;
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
