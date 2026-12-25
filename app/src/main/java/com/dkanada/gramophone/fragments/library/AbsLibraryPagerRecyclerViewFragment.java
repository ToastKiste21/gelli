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
import com.dkanada.gramophone.util.PreferenceUtil;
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

        initAdapter();
        initLayoutManager();
        initQuery();

        initRecyclerView();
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

    /** offset of the page already requested, so an empty response is not asked for forever */
    private int requestedIndex = -1;

    protected void onLoadFailed(Exception exception) {
        exception.printStackTrace();

        // a single failed page must not stop the fragment from requesting more
        loading = false;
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

        // the fragment outlives its view inside the view pager
        lastOffset = Integer.MIN_VALUE;
        cachedPageSize = -1;
        binding = null;
    }

    private void checkIsEmpty() {
        binding.empty.setText(getEmptyMessage());
        binding.empty.setVisibility(adapter == null || adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }
}
