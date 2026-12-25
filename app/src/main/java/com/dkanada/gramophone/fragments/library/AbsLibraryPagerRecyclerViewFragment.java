package com.dkanada.gramophone.fragments.library;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.databinding.FragmentMainActivityRecyclerViewBinding;
import com.dkanada.gramophone.helper.ConnectionState;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.dkanada.gramophone.util.QueryUtil;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.appbar.AppBarLayout.OnOffsetChangedListener;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.util.ViewUtil;

public abstract class AbsLibraryPagerRecyclerViewFragment<A extends RecyclerView.Adapter, L extends RecyclerView.LayoutManager, Q> extends AbsLibraryPagerFragment implements OnOffsetChangedListener {
    private FragmentMainActivityRecyclerViewBinding binding;

    private A adapter;
    private L layoutManager;
    private Q query;

    public int size;
    public boolean loading;

    private int cachedPageSize = -1;
    private int lastOffset = Integer.MIN_VALUE;

    /** strong field because ConnectionState holds its listeners weakly, like util/DownloadCache */
    private final Runnable connectionListener = this::onConnectionChanged;

    /** fires once the library list arrived, which is strictly after the online transition */
    private final Runnable libraryListener = this::reload;

    private boolean reloadPending;

    /**
     * Counts the restarts of the list. A background read hands its result back long after it was
     * asked for, and by then the server may have answered: the result of an older generation is
     * dropped rather than written over a list that has moved on.
     */
    private int generation;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        setHasOptionsMenu(true);
        binding = FragmentMainActivityRecyclerViewBinding.inflate(getLayoutInflater(), container, false);

        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        getLibraryFragment().addOnAppBarOffsetChangedListener(this);
        ConnectionState.addListener(connectionListener);
        QueryUtil.addLibraryListener(libraryListener);

        initAdapter();
        initLayoutManager();
        initQuery();

        initRecyclerView();

        // the load below supersedes whatever an earlier connection change left pending
        reloadPending = false;
        requestedIndex = -1;
        loading = true;
        generation++;
        loadItems(0);
    }

    @Override
    public void onResume() {
        super.onResume();

        // retries a load that failed or was refused while this tab was in the background
        reload();
    }

    /**
     * Whatever a tab fell back to while the server was unreachable must not outlive the outage, so
     * the real library gets to replace it as soon as there is one to ask for.
     */
    private void onConnectionChanged() {
        // An outage must not discard a list that is already on screen. A tab with nothing to show
        // must still react: the fragments are created before the first probe answers, so the very
        // first load runs while the state is still optimistically online, fails, and only then does
        // the state flip. Without this the tab would stay empty until it is recreated.
        if (!ConnectionState.isOnline() && !reloadPending && adapter != null && getLoadedCount() > 0) return;

        reloadPending = true;
        reload();
    }

    private void reload() {
        if (!reloadPending || !hasView()) return;

        reloadPending = false;
        requestedIndex = -1;
        generation++;
        query = createQuery();
        loading = true;

        loadItems(0);
    }

    private void initAdapter() {
        adapter = createAdapter();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                super.onChanged();
                checkIsEmpty();
            }
        });
    }

    private void initLayoutManager() {
        layoutManager = createLayoutManager();
    }

    private void initQuery() {
        query = createQuery();
    }

    private void initRecyclerView() {
        ViewUtil.setUpFastScrollRecyclerViewColor(getActivity(), binding.recyclerView, PreferenceUtil.getInstance(requireActivity()).getAccentColor());

        binding.recyclerView.setLayoutManager(layoutManager);
        binding.recyclerView.setAdapter(adapter);
        binding.recyclerView.setHasFixedSize(true);
        binding.recyclerView.setItemAnimator(null);
    }

    protected void invalidateAdapter() {
        initAdapter();
        initQuery();

        // the reload replaces the data set, so pagination has to be blocked until it
        // lands or a scroll callback would request a page against the stale size
        loading = true;
        requestedIndex = -1;
        generation++;

        binding.recyclerView.setAdapter(adapter);
        loadItems(0);
    }

    protected void invalidateLayoutManager() {
        initLayoutManager();
        binding.recyclerView.setLayoutManager(layoutManager);
    }

    protected RecyclerView getRecyclerView() {
        return binding.recyclerView;
    }

    protected A getAdapter() {
        return adapter;
    }

    protected L getLayoutManager() {
        return layoutManager;
    }

    protected Q getQuery() {
        return query;
    }

    @StringRes
    protected int getEmptyMessage() {
        return R.string.empty;
    }

    @NonNull
    protected abstract A createAdapter();

    @NonNull
    protected abstract L createLayoutManager();

    @NonNull
    protected abstract Q createQuery();

    protected abstract void loadItems(int index);

    // the adapter item count can include extra views like the shuffle button, so the
    // number of loaded items has to be taken from the data set instead
    protected abstract int getLoadedCount();

    /** taken before a request or background read starts, checked again before its result is used */
    protected int getGeneration() {
        return generation;
    }

    /**
     * A load that produced nothing usable. The exception is null when the request was never sent.
     *
     * <p>Offline this is where a tab turns to the downloads; online an empty answer is simply the
     * truth, and a later page has whatever is already on screen to fall back to.
     */
    protected void onLoadRefused(int index, Exception exception) {
        if (exception != null) exception.printStackTrace();

        if (index != 0 || ConnectionState.isOnline()) {
            onLoadFailed();
            return;
        }

        loadCachedItems();
    }

    /** what the tab can show without a server, nothing unless a subclass knows how */
    protected void loadCachedItems() {
        onLoadFailed();
    }

    /** offset of the page already requested, so an empty response is not asked for forever */
    private int requestedIndex = -1;

    /** a request that came back with an error, reported and then treated like any other failure */
    protected void onLoadFailed(Exception exception) {
        exception.printStackTrace();

        onLoadFailed();
    }

    /**
     * Stops a tab pretending it is still loading. The empty message starts out hidden and is only
     * ever shown from the adapter observer, which a request that never answered cannot reach.
     *
     * <p>Clearing loading also unblocks onOffsetChanged, which otherwise refuses to page for the
     * rest of the fragment's life after a single failed request.
     */
    protected void onLoadFailed() {
        loading = false;
        reloadPending = true;

        // the failed offset has to be requestable again or paging stops at it for good
        requestedIndex = -1;

        checkIsEmpty();
    }

    /** a connection change or a background read can arrive after the view is already gone */
    protected boolean hasView() {
        return binding != null;
    }

    @Override
    public void onOffsetChanged(AppBarLayout appBarLayout, int i) {
        // only the padding depends on the offset, the pagination check below has to run
        // on every callback because it is the only place that requests another page
        if (i != lastOffset) {
            lastOffset = i;
            binding.container.setPadding(binding.container.getPaddingLeft(), binding.container.getPaddingTop(), binding.container.getPaddingRight(), getLibraryFragment().getTotalAppBarScrollingRange() + i);
        }

        if (loading) return;

        int last = 0;
        if (getLayoutManager() instanceof GridLayoutManager) {
            last = ((GridLayoutManager) getLayoutManager()).findLastVisibleItemPosition();
        } else if (getLayoutManager() instanceof LinearLayoutManager) {
            last = ((LinearLayoutManager) getLayoutManager()).findLastVisibleItemPosition();
        }

        if (cachedPageSize < 0) {
            cachedPageSize = PreferenceUtil.getInstance(App.getInstance()).getPageSize();
        }

        int total = getLoadedCount();
        if (last > total - cachedPageSize / 2 && total < size) {
            // the server can report a total it then does not deliver; without this the same
            // offset would be requested again on every layout pass, forever
            if (total == requestedIndex) return;
            requestedIndex = total;

            query = createQuery();
            loading = true;

            loadItems(total);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        getLibraryFragment().removeOnAppBarOffsetChangedListener(this);
        ConnectionState.removeListener(connectionListener);
        QueryUtil.removeLibraryListener(libraryListener);

        // the fragment outlives its view inside the view pager
        lastOffset = Integer.MIN_VALUE;
        cachedPageSize = -1;
        binding = null;
    }

    private void checkIsEmpty() {
        if (binding == null) return;

        binding.empty.setText(getEmptyMessage());
        binding.empty.setVisibility(adapter == null || adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }
}
