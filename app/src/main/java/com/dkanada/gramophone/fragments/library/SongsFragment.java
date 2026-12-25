package com.dkanada.gramophone.fragments.library;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.adapter.song.ShuffleButtonSongAdapter;
import com.dkanada.gramophone.adapter.song.SongAdapter;
import com.dkanada.gramophone.helper.ConnectionState;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.model.SortMethod;
import com.dkanada.gramophone.model.SortOrder;
import com.dkanada.gramophone.util.MusicUtil;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.dkanada.gramophone.util.QueryUtil;

import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.dto.BaseItemDto;
import org.jellyfin.apiclient.model.querying.ItemFields;
import org.jellyfin.apiclient.model.querying.ItemQuery;
import org.jellyfin.apiclient.model.querying.ItemsResult;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SongsFragment extends AbsLibraryPagerRecyclerViewCustomGridSizeFragment<SongAdapter, GridLayoutManager, ItemQuery> {
    /** shared with the favorites tab so the two offline reads queue instead of racing */
    private static final ExecutorService cacheExecutor = Executors.newSingleThreadExecutor();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @NonNull
    @Override
    protected GridLayoutManager createLayoutManager() {
        return new GridLayoutManager(getActivity(), getGridSize());
    }

    @NonNull
    @Override
    protected SongAdapter createAdapter() {
        int itemLayoutRes = getItemLayoutRes();
        notifyLayoutResChanged(itemLayoutRes);
        boolean usePalette = loadUsePalette();

        List<Song> dataSet = getAdapter() == null ? new ArrayList<>() : getAdapter().getDataSet();
        SongAdapter adapter;

        if (getGridSize() <= getMaxGridSizeForList()) {
            adapter = new ShuffleButtonSongAdapter(
                    getLibraryFragment().getMainActivity(),
                    dataSet,
                    itemLayoutRes,
                    usePalette,
                    getLibraryFragment().getMainActivity());
        } else {
            adapter = new SongAdapter(
                    getLibraryFragment().getMainActivity(),
                    dataSet,
                    itemLayoutRes,
                    usePalette,
                    getLibraryFragment().getMainActivity());
        }

        return adapter;
    }

    @NonNull
    @Override
    protected ItemQuery createQuery() {
        ItemQuery query = new ItemQuery();

        query.setIncludeItemTypes(new String[]{"Audio"});
        query.setFields(new ItemFields[]{ItemFields.MediaSources});
        query.setUserId(App.getApiClient().getCurrentUserId());
        query.setRecursive(true);
        query.setLimit(PreferenceUtil.getInstance(App.getInstance()).getPageSize());
        query.setStartIndex(getAdapter().getItemCount());
        // null until MainActivity's library query lands; reopening from recents after process
        // death creates these fragments from restored state before that happens
        if (QueryUtil.currentLibrary != null) query.setParentId(QueryUtil.currentLibrary.getId());

        query.setSortBy(new String[]{PreferenceUtil.getInstance(App.getInstance()).getSongSortMethod().getApi()});
        query.setSortOrder(PreferenceUtil.getInstance(App.getInstance()).getSongSortOrder().getApi());
        return query;
    }

    @Override
    protected void loadItems(int index) {
        // these fragments build their queries by hand, so a dropped parent id does not mean the
        // current library, it means every library the user can see
        if (QueryUtil.currentLibrary == null) {
            onLoadRefused(index, null);
            return;
        }

        ItemQuery query = getQuery();
        query.setStartIndex(index);

        App.getApiClient().GetItemsAsync(query, new Response<ItemsResult>() {
            @Override
            public void onResponse(ItemsResult result) {
                if (index == 0) getAdapter().getDataSet().clear();
                for (BaseItemDto itemDto : result.getItems()) {
                    getAdapter().getDataSet().add(new Song(itemDto));
                }

                size = result.getTotalRecordCount();
                getAdapter().notifyDataSetChanged();
                loading = false;
            }

            @Override
            public void onError(Exception exception) {
                onLoadRefused(index, exception);
            }
        });
    }

    /** the exception is null when the request was never sent, which is not an error to report */
    private void onLoadRefused(int index, Exception exception) {
        // reported here so the offline route below records it too, and only once
        if (exception != null) exception.printStackTrace();

        // a later page has a list to fall back to already, and online an empty answer is the truth
        if (index != 0 || ConnectionState.isOnline()) {
            onLoadFailed();
            return;
        }

        loadCachedItems();
    }

    /**
     * The downloaded songs are the only library there is while the server is unreachable, and the
     * songs table keeps every field needed to render them.
     */
    private void loadCachedItems() {
        cacheExecutor.execute(() -> {
            List<Song> songs = new ArrayList<>();
            for (Song song : App.getDatabase().songDao().getCachedSongs()) {
                // A cache row only says a download once finished, not that the file is still
                // there. Nothing ever reconciles the two, so rows outlive their files whenever
                // the download location changes or the app's data is replaced. Listing those
                // offline would fill the library with songs that cannot play.
                if (!new File(MusicUtil.getFileUri(song)).exists()) continue;

                if (includeCachedSong(song)) songs.add(song);
            }

            sortCachedItems(songs);

            mainHandler.post(() -> {
                if (!hasView()) return;

                getAdapter().getDataSet().clear();
                getAdapter().getDataSet().addAll(songs);

                // paging stops here, but onConnectionChanged re-queries the server from scratch,
                // so size and loading are both back in the server's hands once it answers again
                size = songs.size();
                loading = false;

                getAdapter().notifyDataSetChanged();
            });
        });
    }

    /** the favorites tab narrows the offline list the way its filter narrows the query */
    protected boolean includeCachedSong(Song song) {
        return true;
    }

    /**
     * SongAdapter.getSectionName reads its letter straight out of the sort preference, so a list
     * handed over in table order would make the fast scroller lie about where it is.
     */
    private void sortCachedItems(List<Song> songs) {
        Comparator<Song> comparator;
        switch (PreferenceUtil.getInstance(App.getInstance()).getSongSortMethod()) {
            case ALBUM:
                comparator = (left, right) -> compareText(left.albumName, right.albumName);
                break;
            case ARTIST:
                comparator = (left, right) -> compareText(left.artistName, right.artistName);
                break;
            case YEAR:
                comparator = (left, right) -> Integer.compare(left.year, right.year);
                break;
            default:
                comparator = (left, right) -> compareText(left.title, right.title);
                break;
        }

        if (PreferenceUtil.getInstance(App.getInstance()).getSongSortOrder() == SortOrder.DESCENDING) {
            comparator = Collections.reverseOrder(comparator);
        }

        Collections.sort(songs, comparator);
    }

    private static int compareText(String left, String right) {
        if (left == null) return right == null ? 0 : -1;
        if (right == null) return 1;

        return left.compareToIgnoreCase(right);
    }

    @Override
    protected int getLoadedCount() {
        return getAdapter().getDataSet().size();
    }

    @Override
    protected int getEmptyMessage() {
        return R.string.no_songs;
    }

    @Override
    protected SortMethod loadSortMethod() {
        return PreferenceUtil.getInstance(getActivity()).getSongSortMethod();
    }

    @Override
    protected void saveSortMethod(SortMethod sortMethod) {
        PreferenceUtil.getInstance(getActivity()).setSongSortMethod(sortMethod);
    }

    @Override
    protected void setSortMethod(SortMethod sortMethod) {
    }

    @Override
    protected SortOrder loadSortOrder() {
        return PreferenceUtil.getInstance(getActivity()).getSongSortOrder();
    }

    @Override
    protected void saveSortOrder(SortOrder sortOrder) {
        PreferenceUtil.getInstance(getActivity()).setSongSortOrder(sortOrder);
    }

    @Override
    protected void setSortOrder(SortOrder sortOrder) {
    }

    @Override
    protected int loadGridSize() {
        return PreferenceUtil.getInstance(getActivity()).getSongGridSize(requireActivity());
    }

    @Override
    protected void saveGridSize(int gridSize) {
        PreferenceUtil.getInstance(getActivity()).setSongGridSize(gridSize);
    }

    @Override
    protected int loadGridSizeLand() {
        return PreferenceUtil.getInstance(getActivity()).getSongGridSizeLand(requireActivity());
    }

    @Override
    protected void saveGridSizeLand(int gridSize) {
        PreferenceUtil.getInstance(getActivity()).setSongGridSizeLand(gridSize);
    }

    @Override
    public void saveUsePalette(boolean usePalette) {
        PreferenceUtil.getInstance(getActivity()).setSongColoredFooters(usePalette);
    }

    @Override
    public boolean loadUsePalette() {
        return PreferenceUtil.getInstance(getActivity()).getSongColoredFooters();
    }

    @Override
    public void setUsePalette(boolean usePalette) {
        getAdapter().usePalette(usePalette);
    }

    @Override
    protected void setGridSize(int gridSize) {
        getLayoutManager().setSpanCount(gridSize);
        getAdapter().notifyDataSetChanged();
    }
}
