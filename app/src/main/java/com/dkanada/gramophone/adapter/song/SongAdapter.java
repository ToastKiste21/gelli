package com.dkanada.gramophone.adapter.song;

import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Pair;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.util.ThemeUtil;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.adapter.base.AbsMultiSelectAdapter;
import com.dkanada.gramophone.adapter.base.MediaEntryViewHolder;
import com.dkanada.gramophone.glide.CustomGlideRequest;
import com.dkanada.gramophone.glide.CustomPaletteTarget;
import com.dkanada.gramophone.helper.MusicPlayerRemote;
import com.dkanada.gramophone.helper.menu.SongMenuHelper;
import com.dkanada.gramophone.helper.menu.SongsMenuHelper;
import com.dkanada.gramophone.interfaces.CabHolder;
import com.dkanada.gramophone.model.Album;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.util.DownloadCache;
import com.dkanada.gramophone.util.MusicUtil;
import com.dkanada.gramophone.util.NavigationUtil;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.simplecityapps.recyclerview_fastscroll.views.FastScrollRecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SongAdapter extends AbsMultiSelectAdapter<SongAdapter.ViewHolder, Song> implements FastScrollRecyclerView.SectionedAdapter {
    protected final AppCompatActivity activity;
    protected List<Song> dataSet;

    protected int itemLayoutRes;

    protected boolean usePalette;
    protected boolean showSectionName;

    /** one shared thread instead of a new, never shut down executor per refresh */
    private static final ExecutorService cacheExecutor = Executors.newSingleThreadExecutor();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable cacheListener = this::refreshCachedIds;

    private RecyclerView recyclerView;

    private volatile Set<String> cachedIds = new HashSet<>();

    public SongAdapter(AppCompatActivity activity, List<Song> dataSet, @LayoutRes int itemLayoutRes, boolean usePalette, @Nullable CabHolder cabHolder) {
        this(activity, dataSet, itemLayoutRes, usePalette, cabHolder, true);
    }

    public SongAdapter(AppCompatActivity activity, List<Song> dataSet, @LayoutRes int itemLayoutRes, boolean usePalette, @Nullable CabHolder cabHolder, boolean showSectionName) {
        super(activity, R.id.cab_stub, R.menu.menu_select_media);

        this.activity = activity;
        this.dataSet = dataSet;
        this.itemLayoutRes = itemLayoutRes;
        this.usePalette = usePalette;
        this.showSectionName = showSectionName;

        setHasStableIds(true);
        refreshCachedIds();
    }

    /**
     * The read is asynchronous, so the rows have to be rebound once it lands -- otherwise the
     * indicator shows whatever the table held when this adapter was built.
     */
    public void refreshCachedIds() {
        // dataSet is only ever mutated on the main thread, so it is snapshotted here rather than
        // iterated from the executor
        List<Song> visible = new ArrayList<>(dataSet);

        cacheExecutor.execute(() -> {
            Set<String> ids = new HashSet<>(App.getDatabase().cacheDao().getAllCachedIds());

            // a cache row whose file is gone is a lie, and offline it is the difference between a
            // song that plays and one that does not; only the rows on screen are worth the stat
            for (Song song : visible) {
                if (ids.contains(song.id) && !new File(MusicUtil.getFileUri(song)).exists()) {
                    ids.remove(song.id);
                }
            }

            mainHandler.post(() -> {
                if (ids.equals(cachedIds)) return;

                cachedIds = ids;
                notifyCacheChanged();
            });
        });
    }

    /**
     * Only the cached indicator changed, so rebind the rows rather than announcing a whole new
     * data set. notifyDataSetChanged() would reach AdapterDataObserver.onChanged(), and both
     * AlbumDetailActivity and ArtistDetailActivity use that callback to finish() themselves when
     * the adapter is empty -- which it still is while the songs are being fetched.
     *
     * <p>The notify also has to wait out a layout pass, because RecyclerView throws if the
     * adapter changes while it is computing one.
     */
    private void notifyCacheChanged() {
        if (recyclerView != null && recyclerView.isComputingLayout()) {
            recyclerView.post(this::notifyCacheChanged);
            return;
        }

        int count = getItemCount();
        if (count != 0) notifyItemRangeChanged(0, count);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);

        this.recyclerView = recyclerView;
        DownloadCache.addListener(cacheListener);
        refreshCachedIds();
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        DownloadCache.removeListener(cacheListener);
        this.recyclerView = null;

        super.onDetachedFromRecyclerView(recyclerView);
    }

    public void swapDataSet(List<Song> dataSet) {
        this.dataSet = dataSet;
        refreshCachedIds();
        notifyDataSetChanged();
    }

    public void usePalette(boolean usePalette) {
        this.usePalette = usePalette;
        notifyDataSetChanged();
    }

    public List<Song> getDataSet() {
        return dataSet;
    }

    @Override
    public long getItemId(int position) {
        return dataSet.get(position).hashCode();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(activity).inflate(itemLayoutRes, parent, false);

        return createViewHolder(view);
    }

    protected ViewHolder createViewHolder(View view) {
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull final ViewHolder holder, int position) {
        final Song song = dataSet.get(position);
        boolean isChecked = isChecked(song);
        holder.itemView.setActivated(isChecked);

        if (holder.getBindingAdapterPosition() == getItemCount() - 1) {
            if (holder.shortSeparator != null) {
                holder.shortSeparator.setVisibility(View.GONE);
            }
        } else {
            if (holder.shortSeparator != null) {
                holder.shortSeparator.setVisibility(View.VISIBLE);
            }
        }

        if (holder.title != null) {
            holder.title.setText(getSongTitle(song));
        }

        if (holder.text != null) {
            holder.text.setText(getSongText(song));
        }

        if (holder.cached != null) {
            holder.cached.setVisibility(cachedIds.contains(song.id) ? View.VISIBLE : View.GONE);
        }

        loadAlbumCover(song, holder);
    }

    private void setColors(int color, ViewHolder holder) {
        if (holder.paletteColorContainer != null) {
            holder.paletteColorContainer.setBackgroundColor(color);
            if (holder.title != null) {
                holder.title.setTextColor(ThemeUtil.getPrimaryTextColor(activity, color));
            }

            if (holder.text != null) {
                holder.text.setTextColor(ThemeUtil.getSecondaryTextColor(activity, color));
            }
        }
    }

    protected void loadAlbumCover(Song song, final ViewHolder holder) {
        if (holder.image == null) return;

        CustomGlideRequest.Builder
                .from(activity, song.primary, song.blurHash)
                .palette().build()
                .into(new CustomPaletteTarget(holder.image) {
                    @Override
                    public void onLoadCleared(Drawable placeholder) {
                        super.onLoadCleared(placeholder);
                        setColors(getDefaultFooterColor(), holder);
                    }

                    @Override
                    public void onColorReady(int color) {
                        if (usePalette) {
                            setColors(color, holder);
                        } else {
                            setColors(getDefaultFooterColor(), holder);
                        }
                    }
                });
    }

    protected String getSongTitle(Song song) {
        return song.title;
    }

    protected String getSongText(Song song) {
        return MusicUtil.getSongInfoString(song);
    }

    @Override
    public int getItemCount() {
        return dataSet.size();
    }

    @Override
    protected Song getIdentifier(int position) {
        return dataSet.get(position);
    }

    @Override
    protected String getName(Song song) {
        return song.title;
    }

    @Override
    protected void onMultipleItemAction(@NonNull MenuItem menuItem, @NonNull List<Song> selection) {
        SongsMenuHelper.handleMenuClick(activity, selection, menuItem.getItemId());
    }

    @NonNull
    @Override
    public String getSectionName(int position) {
        if (!showSectionName) {
            return "";
        }

        @Nullable String sectionName = null;
        switch (PreferenceUtil.getInstance(activity).getSongSortMethod()) {
            case NAME:
                sectionName = dataSet.get(position).title;
                break;
            case ALBUM:
                sectionName = dataSet.get(position).albumName;
                break;
            case ARTIST:
                sectionName = dataSet.get(position).artistName;
                break;
            case YEAR:
                return MusicUtil.getYearString(dataSet.get(position).year);
            case ADDED:
                return "";
            case RANDOM:
                return activity.getResources().getString(R.string.random);
        }

        return MusicUtil.getSectionName(sectionName);
    }

    public class ViewHolder extends MediaEntryViewHolder {
        protected int DEFAULT_MENU_RES = SongMenuHelper.MENU_RES;

        public ViewHolder(@NonNull View itemView) {
            super(itemView);

            setImageTransitionName(activity.getString(R.string.transition_album_image));

            if (menu == null) {
                return;
            }

            menu.setOnClickListener(new SongMenuHelper.OnClickSongMenu(activity) {
                @Override
                public Song getSong() {
                    return ViewHolder.this.getSong();
                }

                @Override
                public int getMenuRes() {
                    return getSongMenuRes();
                }

                @Override
                public boolean onMenuItemClick(MenuItem item) {
                    return onSongMenuItemClick(item) || super.onMenuItemClick(item);
                }
            });
        }

        protected Song getSong() {
            return dataSet.get(getBindingAdapterPosition());
        }

        protected int getSongMenuRes() {
            return DEFAULT_MENU_RES;
        }

        protected boolean onSongMenuItemClick(MenuItem item) {
            if (image != null && image.getVisibility() == View.VISIBLE) {
                switch (item.getItemId()) {
                    case R.id.action_go_to_album:
                        Pair transition = Pair.create(image, activity.getResources().getString(R.string.transition_album_image));
                        NavigationUtil.startAlbum(activity, new Album(getSong()), transition);
                        return true;
                }
            }

            return false;
        }

        @Override
        public void onClick(View v) {
            if (isActive()) {
                toggleChecked(getBindingAdapterPosition());
            } else {
                MusicPlayerRemote.openQueue(dataSet, getBindingAdapterPosition(), true);
            }
        }

        @Override
        public boolean onLongClick(View view) {
            return toggleChecked(getBindingAdapterPosition());
        }
    }
}
