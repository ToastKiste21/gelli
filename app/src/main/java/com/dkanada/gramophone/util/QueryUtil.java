package com.dkanada.gramophone.util;

import androidx.annotation.Nullable;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.interfaces.MediaCallback;
import com.dkanada.gramophone.model.Album;
import com.dkanada.gramophone.model.Artist;
import com.dkanada.gramophone.model.Genre;
import com.dkanada.gramophone.model.Playlist;
import com.dkanada.gramophone.model.Song;

import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.dto.BaseItemDto;
import org.jellyfin.apiclient.model.dto.BaseItemType;
import org.jellyfin.apiclient.model.querying.ArtistsQuery;
import org.jellyfin.apiclient.model.querying.ItemFields;
import org.jellyfin.apiclient.model.querying.ItemQuery;
import org.jellyfin.apiclient.model.querying.ItemsByNameQuery;
import org.jellyfin.apiclient.model.querying.ItemsResult;

import android.os.Handler;
import android.util.Log;
import android.os.Looper;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.Arrays;
import java.util.List;

public class QueryUtil {
    private static final String TAG = QueryUtil.class.getName();

    public static BaseItemDto currentLibrary;

    // TODO return BaseItemDto everywhere
    // will simplify the code for the getPlaylists method
    /**
     * Tells screens that the library list arrived and {@link #currentLibrary} is set.
     *
     * <p>Coming back online is not enough on its own: the connection flips to online one main
     * thread turn before the library response lands, so a tab that reloads on that signal still
     * finds no library and refuses. This fires afterwards, when there is something to ask for.
     *
     * <p>Listeners are held weakly, like util.DownloadCache, so a fragment that is not detached
     * cleanly cannot keep its activity alive through this registry.
     */
    private static final Set<Runnable> libraryListeners =
            Collections.newSetFromMap(new WeakHashMap<Runnable, Boolean>());

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void addLibraryListener(Runnable listener) {
        synchronized (libraryListeners) {
            libraryListeners.add(listener);
        }
    }

    public static void removeLibraryListener(Runnable listener) {
        synchronized (libraryListeners) {
            libraryListeners.remove(listener);
        }
    }

    private static void notifyLibraryChanged() {
        Runnable[] snapshot;
        synchronized (libraryListeners) {
            snapshot = libraryListeners.toArray(new Runnable[0]);
        }

        for (Runnable listener : snapshot) {
            mainHandler.post(listener);
        }
    }

    /** one shared thread, the backfill is rare and must never block a caller */
    private static final ExecutorService backfillExecutor = Executors.newSingleThreadExecutor();

    /**
     * Restores the metadata rows for songs that are downloaded but are no longer in the songs
     * table.
     *
     * <p>Until now that table was wiped on every queue save, so a download kept its file and its
     * cache row but lost everything needed to show it in a list. Without this the offline library
     * stays empty for anything downloaded before this version, or downloaded and then pushed out
     * of the queue. Runs once per connection, asks the server only for the ids that are actually
     * missing, and does nothing when there are none.
     */
    public static void backfillCachedSongs() {
        backfillExecutor.execute(() -> {
            List<String> missing = App.getDatabase().cacheDao().getCachedIdsWithoutSong();
            if (missing.isEmpty()) return;

            Log.i(TAG, String.format("restoring metadata for %d downloaded songs", missing.size()));

            // keep the request well inside any url length limit
            for (int i = 0; i < missing.size(); i += 100) {
                List<String> chunk = missing.subList(i, Math.min(i + 100, missing.size()));
                requestBackfill(chunk.toArray(new String[0]));
            }
        });
    }

    /**
     * Fills in the album artist of songs downloaded before it had a column of its own, so the
     * offline artist list is not half album artists and half track artists depending on when
     * each song happened to be downloaded. Runs once: the songs the server has no album artist
     * for would otherwise be asked about again on every single connection.
     */
    public static void fillAlbumArtists() {
        if (PreferenceUtil.getInstance(App.getInstance()).getAlbumArtistFilled()) return;

        backfillExecutor.execute(() -> {
            List<String> missing = App.getDatabase().songDao().getCachedIdsWithoutAlbumArtist();
            PreferenceUtil.getInstance(App.getInstance()).setAlbumArtistFilled(true);

            if (missing.isEmpty()) return;

            Log.i(TAG, String.format("filling the album artist of %d downloaded songs", missing.size()));

            for (int i = 0; i < missing.size(); i += 100) {
                List<String> chunk = missing.subList(i, Math.min(i + 100, missing.size()));
                requestBackfill(chunk.toArray(new String[0]));
            }
        });
    }

    private static void requestBackfill(String[] ids) {
        ItemQuery query = new ItemQuery();

        // an id lookup must not be scoped to the current library, so applyProperties is skipped
        query.setIds(ids);
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setFields(new ItemFields[]{ItemFields.MediaSources});
        query.setRecursive(true);

        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Song> songs = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    songs.add(new Song(itemDto));
                }

                if (songs.isEmpty()) return;

                // insertSongs is an upsert that cannot cascade into queueSongs
                backfillExecutor.execute(() -> App.getDatabase().songDao().insertSongs(songs));
            }

            @Override
            public void onError(Exception exception) {
                // nothing to do, the next connection tries again
                exception.printStackTrace();
            }
        });
    }

    public static void getLibraries(MediaCallback<BaseItemDto> callback) {
        getLibraries(callback, null);
    }

    /**
     * The error channel MediaCallback does not have. Without it a caller cannot tell a server with
     * no libraries from a server that was never reached, which is exactly the difference between
     * an empty library and an offline one.
     *
     * <p>Both callbacks arrive on the main thread, like every other api client response.
     */
    public static void getLibraries(MediaCallback<BaseItemDto> callback, @Nullable Runnable error) {
        String id = App.getApiClient().getCurrentUserId();
        App.getApiClient().GetUserViews(id, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<BaseItemDto> libraries = new ArrayList<>(Arrays.asList(result.getItems()));

                // the callback is what assigns currentLibrary, so notify only once it has run
                callback.onLoadMedia(libraries);
                notifyLibraryChanged();
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
                if (error != null) error.run();
            }
        });
    }

    public static void getPlaylists(MediaCallback<Playlist> callback) {
        ItemQuery query = new ItemQuery();
        query.setIncludeItemTypes(new String[]{"Playlist"});
        applyProperties(query);
        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Playlist> playlists = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    playlists.add(new Playlist(itemDto));
                }

                callback.onLoadMedia(playlists);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void getGenres(MediaCallback<Genre> callback) {
        ItemsByNameQuery query = new ItemsByNameQuery();
        applyProperties(query);
        App.getApiClient().GetGenresAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Genre> genres = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    genres.add(new Genre(itemDto));
                }

                callback.onLoadMedia(genres);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void getItems(ItemQuery query, MediaCallback<Object> callback) {
        query.setIncludeItemTypes(new String[]{"MusicArtist", "MusicAlbum", "Audio"});
        query.setFields(new ItemFields[]{ItemFields.MediaSources});
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setLimit(40);
        query.setRecursive(true);
        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Object> items = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    if (itemDto.getBaseItemType() == BaseItemType.MusicArtist) {
                        items.add(new Artist(itemDto));
                    } else if (itemDto.getBaseItemType() == BaseItemType.MusicAlbum) {
                        items.add(new Album(itemDto));
                    } else {
                        items.add(new Song(itemDto));
                    }
                }

                callback.onLoadMedia(items);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void getAlbums(ItemQuery query, MediaCallback<Album> callback) {
        query.setIncludeItemTypes(new String[]{"MusicAlbum"});
        applyProperties(query);
        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Album> albums = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    albums.add(new Album(itemDto));
                }

                callback.onLoadMedia(albums);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void getArtists(ArtistsQuery query, MediaCallback<Artist> callback) {
        query.setFields(new ItemFields[]{ItemFields.Genres});
        applyProperties(query);
        App.getApiClient().GetAlbumArtistsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Artist> artists = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    artists.add(new Artist(itemDto));
                }

                callback.onLoadMedia(artists);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void getSongs(ItemQuery query, MediaCallback<Song> callback) {
        query.setIncludeItemTypes(new String[]{"Audio"});
        query.setFields(new ItemFields[]{ItemFields.MediaSources});
        applyProperties(query);
        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<Song> songs = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    songs.add(new Song(itemDto));
                }

                callback.onLoadMedia(songs);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void applyProperties(ItemQuery query) {
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setRecursive(true);

        // nothing pages a query scoped to a single artist or genre, so a limit would
        // silently drop every item past the first page
        String[] genreIds = query.getGenreIds();
        boolean scoped = query.getArtistIds().length != 0 || (genreIds != null && genreIds.length != 0);

        if (query.getParentId() == null && !scoped) {
            query.setLimit(PreferenceUtil.getInstance(App.getInstance()).getPageSize());
        }

        if (currentLibrary == null || query.getParentId() != null) return;
        if (query.getArtistIds().length == 0) query.setParentId(currentLibrary.getId());
    }

    public static void applyProperties(ItemsByNameQuery query) {
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setRecursive(true);
        if (query.getParentId() == null) {
            query.setLimit(PreferenceUtil.getInstance(App.getInstance()).getPageSize());
        }

        if (currentLibrary == null || query.getParentId() != null) return;
        query.setParentId(currentLibrary.getId());
    }
}
