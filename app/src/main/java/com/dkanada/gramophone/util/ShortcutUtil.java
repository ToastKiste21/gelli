package com.dkanada.gramophone.util;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.model.SortMethod;
import com.dkanada.gramophone.model.SortOrder;
import com.dkanada.gramophone.interfaces.MediaCallback;
import com.dkanada.gramophone.model.Song;

import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.dto.BaseItemDto;
import org.jellyfin.apiclient.model.querying.ItemFields;
import org.jellyfin.apiclient.model.querying.ItemFilter;
import org.jellyfin.apiclient.model.querying.ItemQuery;
import org.jellyfin.apiclient.model.querying.ItemsResult;

import java.util.ArrayList;
import java.util.List;

public class ShortcutUtil {
    private static final int PAGE_SIZE = 200;

    public static void getFrequent(MediaCallback<Song> callback) {
        ItemQuery query = new ItemQuery();

        query.setSortBy(new String[]{SortMethod.COUNT.getApi()});
        query.setSortOrder(SortOrder.DESCENDING.getApi());

        getSongs(query, callback);
    }

    public static void getLatest(MediaCallback<Song> callback) {
        ItemQuery query = new ItemQuery();

        query.setSortBy(new String[]{SortMethod.ADDED.getApi()});
        query.setSortOrder(SortOrder.DESCENDING.getApi());

        getSongs(query, callback);
    }

    public static void getShuffle(MediaCallback<Song> callback, boolean onlyFavorites) {
        ItemQuery query = new ItemQuery();

        query.setSortBy(new String[]{SortMethod.RANDOM.getApi()});
        query.setSortOrder(SortOrder.DESCENDING.getApi());

        if (onlyFavorites) {
            query.setFilters(new ItemFilter[]{ItemFilter.IsFavorite});
        }

        getSongs(query, callback);
    }

    /** what came back, and whether that is all of it */
    public interface FavoritesCallback {
        /**
         * @param songs    null when the server never answered, so the caller can tell that apart
         *                 from a user who simply has no favorites
         * @param complete false when the server stopped answering partway and {@code songs} holds
         *                 only the pages that did arrive
         */
        void onFavorites(List<Song> songs, boolean complete);
    }

    /**
     * Every favorite of the selected library, not the first page of them. The other helpers here
     * feed a queue, which is capped at a sensible length anyway; downloading is the one case that
     * has to see the whole set, so this pages until the server says it has handed everything over.
     */
    public static void getFavorites(FavoritesCallback callback) {
        // this query is built by hand, so leaving the parent out would not mean the current
        // library, it would mean every library the user can see, which is not what the tab shows
        if (QueryUtil.currentLibrary == null) {
            callback.onFavorites(null, false);
            return;
        }

        requestFavorites(0, new ArrayList<>(), callback);
    }

    private static void requestFavorites(int index, List<Song> collected, FavoritesCallback callback) {
        ItemQuery query = new ItemQuery();

        query.setFilters(new ItemFilter[]{ItemFilter.IsFavorite});
        query.setSortBy(new String[]{SortMethod.NAME.getApi()});
        query.setSortOrder(SortOrder.ASCENDING.getApi());

        query.setIncludeItemTypes(new String[]{"Audio"});
        query.setFields(new ItemFields[]{ItemFields.MediaSources});

        query.setParentId(QueryUtil.currentLibrary.getId());
        query.setStartIndex(index);
        query.setLimit(PAGE_SIZE);
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setRecursive(true);

        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                for (BaseItemDto itemDto : result.getItems()) {
                    collected.add(new Song(itemDto));
                }

                // an empty page also ends this, so a server that miscounts cannot loop forever
                if (result.getItems().length == 0 || collected.size() >= result.getTotalRecordCount()) {
                    callback.onFavorites(collected, true);
                    return;
                }

                requestFavorites(collected.size(), collected, callback);
            }

            @Override
            public void onError(Exception exception) {
                exception.printStackTrace();

                // hand over what did arrive rather than losing the whole run to one bad page,
                // but say so, or a partial set would be reported as if it were everything
                callback.onFavorites(collected.isEmpty() ? null : collected, false);
            }
        });
    }

    public static void getSongs(ItemQuery query, MediaCallback<Song> callback) {
        query.setIncludeItemTypes(new String[]{"Audio"});
        query.setFields(new ItemFields[]{ItemFields.MediaSources});

        query.setLimit(200);
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setRecursive(true);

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
}
