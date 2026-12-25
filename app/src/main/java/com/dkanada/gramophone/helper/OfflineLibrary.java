package com.dkanada.gramophone.helper;

import android.os.Handler;
import android.os.Looper;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.model.Album;
import com.dkanada.gramophone.model.Artist;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.model.SortMethod;
import com.dkanada.gramophone.model.SortOrder;
import com.dkanada.gramophone.util.MusicUtil;
import com.dkanada.gramophone.util.PreferenceUtil;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Map;

/**
 * The library as it can be built without a server.
 *
 * <p>Everything here comes out of the songs table, which carries the album and artist a song
 * belongs to, so albums and artists need no storage of their own: they are grouped out of the
 * downloaded songs. A genre is the one thing a song does not carry, which is why there is no
 * offline genre list.
 *
 * <p>Every list starts from {@link #songs()}, so a download whose file has gone missing is left
 * out everywhere at once rather than in whichever screen remembered to check.
 */
public final class OfflineLibrary {
    /** one thread for every offline lookup, they are short and must not pile up */
    private static final ExecutorService executor = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** building one per comparison would mean a locale lookup for every step of every sort */
    private static final Collator collator = Collator.getInstance();

    private OfflineLibrary() {
    }

    /** reads the database, so callers hand the lookup here instead of blocking the ui */
    public static void execute(Runnable task) {
        executor.execute(task);
    }

    /** hands a finished lookup back to the thread that is allowed to touch the views */
    public static void post(Runnable task) {
        main.post(task);
    }

    /**
     * The downloaded songs that still have their file.
     *
     * <p>A cache row records that a download finished, and nothing ever takes it back when the
     * file disappears, which happens whenever the download location changes or the app's data is
     * replaced. Reads the database, so never call this on the main thread.
     */
    public static List<Song> songs() {
        List<Song> songs = new ArrayList<>();
        for (Song song : App.getDatabase().songDao().getCachedSongs()) {
            if (new File(MusicUtil.getFileUri(song)).exists()) songs.add(song);
        }

        return songs;
    }

    /** the downloaded songs of one album, in the order they are on it */
    public static List<Song> songsOfAlbum(String albumId) {
        List<Song> songs = new ArrayList<>();
        for (Song song : songs()) {
            if (albumId != null && albumId.equals(song.albumId)) songs.add(song);
        }

        Collections.sort(songs, (left, right) -> left.discNumber != right.discNumber
                ? Integer.compare(left.discNumber, right.discNumber)
                : Integer.compare(left.trackNumber, right.trackNumber));

        return songs;
    }

    /**
     * The artist an entry is filed under: the album artist where the server gave one, otherwise
     * the one on the track. Rows downloaded before the album artist was stored have none, so the
     * fallback is what keeps them visible instead of silently dropping them from every list.
     */
    private static String artistId(Song song) {
        return song.albumArtistId != null && !song.albumArtistId.isEmpty()
                ? song.albumArtistId
                : song.artistId;
    }

    /** the downloaded songs of one artist, album by album rather than in download order */
    public static List<Song> songsOfArtist(String artistId) {
        List<Song> songs = new ArrayList<>();
        for (Song song : songs()) {
            // the screen may have been opened from a server album, which carries the album
            // artist, or from a downloaded one, which carries whichever of the two it had
            if (artistId == null) continue;
            if (artistId.equals(song.albumArtistId) || artistId.equals(song.artistId)) songs.add(song);
        }

        Collections.sort(songs, (left, right) -> {
            int album = compare(left.albumName, right.albumName);
            if (album != 0) return album;

            return left.discNumber != right.discNumber
                    ? Integer.compare(left.discNumber, right.discNumber)
                    : Integer.compare(left.trackNumber, right.trackNumber);
        });

        return songs;
    }

    /** every album at least one song of which is downloaded, sorted the way the tab is set to */
    public static List<Album> albums() {
        List<Album> albums = group(songs());

        SortMethod method = PreferenceUtil.getInstance(App.getInstance()).getAlbumSortMethod();
        Comparator<Album> comparator;
        switch (method) {
            case ARTIST:
                comparator = (left, right) -> compare(left.artistName, right.artistName);
                break;
            case YEAR:
                comparator = (left, right) -> Integer.compare(left.year, right.year);
                break;
            case RANDOM:
                // the order the rows came back in is as arbitrary as the server's random
                return albums;
            default:
                // ADDED and COUNT are the server's to answer, so they fall back to the name
                comparator = (left, right) -> compare(left.title, right.title);
                break;
        }

        if (PreferenceUtil.getInstance(App.getInstance()).getAlbumSortOrder() == SortOrder.DESCENDING) {
            comparator = Collections.reverseOrder(comparator);
        }

        Collections.sort(albums, comparator);
        return albums;
    }

    /** the albums of songs already read, so a caller needing both does not scan twice */
    public static List<Album> albumsOf(List<Song> songs) {
        List<Album> albums = group(songs);
        Collections.sort(albums, (left, right) -> compare(left.title, right.title));

        return albums;
    }

    /** every artist at least one song of which is downloaded, sorted the way the tab is set to */
    public static List<Artist> artists() {
        Map<String, Artist> artists = new LinkedHashMap<>();
        for (Song song : songs()) {
            // the adapters key their stable ids off the id, so an entry without one cannot be
            // drawn, and pooling every song that lacks an artist into a single pretend artist
            // would be worse than leaving them to the songs tab
            String id = artistId(song);
            if (id == null || id.isEmpty()) continue;

            Artist artist = artists.get(id);
            if (artist == null) {
                artist = new Artist(song);
                artists.put(id, artist);
            }

            artist.songs.add(song);
        }

        for (Artist artist : artists.values()) {
            artist.albums.addAll(group(artist.songs));
        }

        List<Artist> result = new ArrayList<>(artists.values());

        // ADDED and COUNT are the server's to answer, so they fall back to the name
        if (PreferenceUtil.getInstance(App.getInstance()).getArtistSortMethod() == SortMethod.RANDOM) {
            return result;
        }

        Comparator<Artist> comparator = (left, right) -> compare(left.name, right.name);

        if (PreferenceUtil.getInstance(App.getInstance()).getArtistSortOrder() == SortOrder.DESCENDING) {
            comparator = Collections.reverseOrder(comparator);
        }

        Collections.sort(result, comparator);
        return result;
    }

    /** collects songs into the albums they belong to, keeping each album's track order */
    private static List<Album> group(List<Song> songs) {
        Map<String, Album> albums = new LinkedHashMap<>();
        for (Song song : songs) {
            // see artists(): an album without an id cannot be drawn by the adapter
            if (song.albumId == null || song.albumId.isEmpty()) continue;

            Album album = albums.get(song.albumId);
            if (album == null) {
                album = new Album(song);
                albums.put(song.albumId, album);
            }

            album.songs.add(song);
        }

        for (Album album : albums.values()) {
            Collections.sort(album.songs, (left, right) -> left.discNumber != right.discNumber
                    ? Integer.compare(left.discNumber, right.discNumber)
                    : Integer.compare(left.trackNumber, right.trackNumber));
        }

        return new ArrayList<>(albums.values());
    }

    /** the library sorts by name far more often than anything else, so it has to collate */
    private static int compare(String left, String right) {
        if (left == null) return right == null ? 0 : 1;
        if (right == null) return -1;

        return collator.compare(left, right);
    }
}
