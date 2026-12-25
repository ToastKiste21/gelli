package com.dkanada.gramophone.util;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.interfaces.MediaCallback;
import com.dkanada.gramophone.model.Playlist;
import com.dkanada.gramophone.model.PlaylistSong;
import com.dkanada.gramophone.model.Song;

import org.jellyfin.apiclient.interaction.EmptyResponse;
import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.dto.BaseItemDto;
import org.jellyfin.apiclient.model.playlists.PlaylistCreationRequest;
import org.jellyfin.apiclient.model.playlists.PlaylistItemQuery;
import org.jellyfin.apiclient.model.querying.ItemFields;
import org.jellyfin.apiclient.model.querying.ItemsResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

public class PlaylistUtil {
    private static final String TAG = PlaylistUtil.class.getSimpleName();

    /**
     * Screens that want to be told when a playlist changed. The playlist endpoints are index
     * based, so a screen that keeps showing a stale list writes its next change against the wrong
     * indices. Listeners are held weakly, see {@link DownloadCache}.
     */
    private static final Set<Runnable> listeners =
            Collections.newSetFromMap(new WeakHashMap<Runnable, Boolean>());

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void addListener(Runnable listener) {
        synchronized (listeners) {
            listeners.add(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }

    /** Safe to call from any thread; listeners always run on the main thread. */
    public static void notifyChanged() {
        Runnable[] snapshot;
        synchronized (listeners) {
            snapshot = listeners.toArray(new Runnable[0]);
        }

        for (Runnable listener : snapshot) {
            mainHandler.post(listener);
        }
    }

    public static void getPlaylist(PlaylistItemQuery query, MediaCallback<PlaylistSong> callback) {
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setFields(new ItemFields[]{ItemFields.MediaSources});
        App.getApiClient().GetPlaylistItems(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                List<PlaylistSong> songs = new ArrayList<>();
                for (BaseItemDto itemDto : result.getItems()) {
                    songs.add(new PlaylistSong(itemDto, query.getId()));
                }

                callback.onLoadMedia(songs);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    public static void createPlaylist(final String name, final List<Song> songs) {
        ArrayList<String> ids = new ArrayList<>();
        for (Song song : songs) {
            ids.add(song.id);
        }

        PlaylistCreationRequest request = new PlaylistCreationRequest();
        request.setUserId(App.getApiClient().getCurrentUserId());
        request.setName(name);
        if (ids.size() != 0) request.setItemIdList(ids);
        App.getApiClient().CreatePlaylist(request, new Response<>());
    }

    public static void deletePlaylist(final List<Playlist> playlists) {
        for (Playlist playlist : playlists) {
            App.getApiClient().DeleteItem(playlist.id, new ChangeResponse());
        }
    }

    public static void addItems(final List<Song> songs, final String playlist) {
        String[] ids = new String[songs.size()];
        for (int i = 0; i < songs.size(); i++) {
            ids[i] = songs.get(i).id;
        }

        String user = App.getApiClient().getCurrentUserId();
        App.getApiClient().AddToPlaylist(playlist, ids, user, new ChangeResponse());
    }

    public static void deleteItems(final List<PlaylistSong> songs, final String playlist) {
        String[] ids = new String[songs.size()];
        for (int i = 0; i < songs.size(); i++) {
            ids[i] = songs.get(i).indexId;
        }

        App.getApiClient().RemoveFromPlaylist(playlist, ids, new ChangeResponse());
    }

    public static void moveItem(final String playlist, final PlaylistSong song, int to) {
        App.getApiClient().MoveItem(playlist, song.indexId, to, new ChangeResponse());
    }

    public static void renamePlaylist(final String playlist, final String name) {
        String user = App.getApiClient().getCurrentUserId();
        App.getApiClient().GetItemAsync(playlist, user, new Response<BaseItemDto>() {
            @Override
            public void onResponse(BaseItemDto itemDto) {
                itemDto.setName(name);

                // TODO at some point this should become metadata utilities
                App.getApiClient().UpdateItem(itemDto.getId(), itemDto, new ChangeResponse());
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();
            }
        });
    }

    /**
     * Playlist changes used to be sent with a bare {@link EmptyResponse}, which swallows every
     * failure and never reports success either. Open screens are told to reload in both cases so
     * their song count and indices match the server again.
     */
    private static class ChangeResponse extends EmptyResponse {
        @Override
        public void onResponse() {
            notifyChanged();
        }

        @Override
        public void onError(Exception exception) {
            Log.e(TAG, "playlist change failed", exception);
            mainHandler.post(() -> Toast.makeText(App.getInstance(), R.string.error_unexpected, Toast.LENGTH_SHORT).show());

            notifyChanged();
        }
    }
}
