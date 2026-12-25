package com.dkanada.gramophone.activities;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.drawerlayout.widget.DrawerLayout;

import com.afollestad.materialcab.attached.AttachedCab;
import com.afollestad.materialcab.attached.AttachedCabKt;
import com.dkanada.gramophone.activities.base.AbsMusicContentActivity;
import com.dkanada.gramophone.interfaces.CabHolder;
import com.dkanada.gramophone.util.NavigationUtil;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.dkanada.gramophone.util.ThemeUtil;
import com.dkanada.gramophone.databinding.ActivityMainContentBinding;
import com.dkanada.gramophone.databinding.ActivityMainDrawerLayoutBinding;
import com.dkanada.gramophone.databinding.NavigationDrawerHeaderBinding;
import com.dkanada.gramophone.dialogs.ConfirmLogoutDialog;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.glide.CustomGlideRequest;
import com.dkanada.gramophone.helper.MusicPlayerRemote;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.fragments.main.LibraryFragment;
import com.dkanada.gramophone.util.MusicUtil;
import com.dkanada.gramophone.util.QueryUtil;
import com.sothree.slidinguppanel.SlidingUpPanelLayout;

import org.jellyfin.apiclient.model.dto.BaseItemDto;

import java.util.List;

public class MainActivity extends AbsMusicContentActivity implements CabHolder {
    // the libraries are added above these entries, so they need an order of their own
    private static final int ORDER_OTHER = 1000;

    private ActivityMainDrawerLayoutBinding binding;
    private ActivityMainContentBinding contentBinding;
    private NavigationDrawerHeaderBinding navigationBinding;
    private boolean onLogout;

    @Nullable
    private AttachedCab cab;

    @Nullable
    private List<BaseItemDto> libraries;

    // the library the fragment on screen was built for, null while none is known
    @Nullable
    private String libraryId;

    // a selection that arrived while the instance state was saved, applied again in onStart
    private boolean pendingLibrary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setColor(PreferenceUtil.getInstance(this).getPrimaryColor());
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.KITKAT) {
            binding.navigationView.setFitsSystemWindows(false);
        }

        // everything that does not come from the server is built here, so the toolbar, the tabs
        // and the drawer are on screen even when the server cannot be reached at all
        setUpDrawerMenu();
        setUpDrawerLayout();

        libraryId = QueryUtil.currentLibrary == null ? null : QueryUtil.currentLibrary.getId();
        if (savedInstanceState == null) {
            setCurrentFragment(LibraryFragment.newInstance());
        }
    }

    @Override
    public void onStateOnline() {
        Menu menu = binding.navigationView.getMenu();
        QueryUtil.getLibraries(media -> {
            libraries = media;
            menu.removeGroup(R.id.navigation_drawer_menu_category_sections);

            // the selection can be left over from another server, or name a library that is
            // gone, and replacing it is what recovers after logging in somewhere else
            boolean known = false;
            if (QueryUtil.currentLibrary != null) {
                for (BaseItemDto itemDto : libraries) {
                    if (itemDto.getId().equals(QueryUtil.currentLibrary.getId())) {
                        known = true;
                        break;
                    }
                }
            }

            if (!known) QueryUtil.currentLibrary = null;

            int sections = 0;
            for (BaseItemDto itemDto : libraries) {
                // as before, the first music library wins, and any view at all when the server
                // has none, which is why the seed runs until a section has been added
                if (!known && sections == 0) {
                    QueryUtil.currentLibrary = itemDto;
                }

                if (itemDto.getCollectionType() == null || !itemDto.getCollectionType().equals("music")) continue;
                MenuItem section = menu.add(R.id.navigation_drawer_menu_category_sections, itemDto.getId().hashCode(), sections, itemDto.getName());
                section.setIcon(R.drawable.ic_album_white_24dp);
                sections++;
            }

            if (QueryUtil.currentLibrary != null) {
                MenuItem current = menu.findItem(QueryUtil.currentLibrary.getId().hashCode());
                if (current != null) current.setChecked(true);
            }

            setLibraryFragment();
        });
    }

    @Override
    public void onStateOffline() {
        Toast.makeText(this, R.string.error_unreachable_server, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onStart() {
        super.onStart();

        // a selection that could not be committed while the activity was stopped
        if (pendingLibrary) setLibraryFragment();
    }

    @Override
    public void onPause() {
        super.onPause();

        // only override when logout selected
        if (onLogout) {
            overridePendingTransition(0, R.anim.fade_quick);
            onLogout = false;
        }
    }

    private void setCurrentFragment(Fragment fragment) {
        getSupportFragmentManager().beginTransaction().replace(R.id.fragment_container, fragment, null).commit();
    }

    /**
     * Rebuilds the library fragment for the current selection, but only when that selection
     * changed, so a reconnect does not throw the user out of the tab they are on. A transaction
     * cannot run once the instance state is saved, so a selection that arrives while the
     * activity is stopped is remembered and applied in {@link #onStart()}.
     */
    private void setLibraryFragment() {
        String id = QueryUtil.currentLibrary == null ? null : QueryUtil.currentLibrary.getId();
        if (TextUtils.equals(id, libraryId)) {
            pendingLibrary = false;
            return;
        }

        if (getSupportFragmentManager().isStateSaved()) {
            pendingLibrary = true;
            return;
        }

        pendingLibrary = false;
        libraryId = id;
        setCurrentFragment(LibraryFragment.newInstance());
    }

    @Override
    protected View createContentView() {
        binding = ActivityMainDrawerLayoutBinding.inflate(getLayoutInflater());
        contentBinding = ActivityMainContentBinding.inflate(getLayoutInflater());

        ViewGroup drawerContent = binding.drawerContentContainer;
        drawerContent.addView(wrapSlidingMusicPanel(contentBinding.getRoot()));

        return binding.getRoot();
    }

    private void setUpNavigationView() {
        int normalColor = ThemeUtil.getColorResource(this, android.R.attr.textColorPrimary);
        int activeColor = PreferenceUtil.getInstance(this).getAccentColor();

        binding.navigationView.setItemIconTintList(ThemeUtil.getColorStateList(normalColor, activeColor));
        binding.navigationView.setItemTextColor(ThemeUtil.getColorStateList(normalColor, activeColor));

        binding.navigationView.setNavigationItemSelectedListener(menuItem -> {
            binding.drawerLayout.closeDrawers();
            switch (menuItem.getItemId()) {
                case R.id.nav_settings:
                    binding.drawerLayout.addDrawerListener(new androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
                        @Override
                        public void onDrawerClosed(android.view.View drawerView) {
                            binding.drawerLayout.removeDrawerListener(this);
                            startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                        }
                    });
                    break;
                case R.id.nav_about:
                    binding.drawerLayout.addDrawerListener(new androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
                        @Override
                        public void onDrawerClosed(android.view.View drawerView) {
                            binding.drawerLayout.removeDrawerListener(this);
                            startActivity(new Intent(MainActivity.this, AboutActivity.class));
                        }
                    });
                    break;
                case R.id.nav_logout:
                    onLogout = true;
                    ConfirmLogoutDialog.create().show(getSupportFragmentManager(), ConfirmLogoutDialog.TAG);
                    break;
            }

            // only run the following code when a new library has been selected
            if (QueryUtil.currentLibrary != null && menuItem.getItemId() == QueryUtil.currentLibrary.getId().hashCode()) return true;

            if (libraries == null) return true;
            for (BaseItemDto itemDto : libraries) {
                if (menuItem.getItemId() == itemDto.getId().hashCode()) {
                    QueryUtil.currentLibrary = itemDto;
                    setLibraryFragment();
                    break;
                }
            }

            // setCheckable must be applied to the items on creation
            // it also applies a tacky background color for the checked item
            // this is a hack to check the current item without that
            if (menuItem.getGroupId() != R.id.navigation_drawer_menu_category_sections) return true;

            for (int i = 0; i < binding.navigationView.getMenu().size(); i++) {
                MenuItem item = binding.navigationView.getMenu().getItem(i);

                // ignore items that open new activities since the navigation view is hidden
                item.setChecked(item == menuItem);
            }

            return true;
        });
    }

    private void setUpDrawerLayout() {
        setUpNavigationView();
    }

    private void setUpDrawerMenu() {
        Menu menu = binding.navigationView.getMenu();

        // the entries from the layout are added again with an order of their own, because the
        // libraries only arrive later and have to sort above them
        menu.clear();
        menu.add(R.id.navigation_drawer_menu_category_other, R.id.nav_settings, ORDER_OTHER, R.string.action_settings);
        menu.getItem(menu.size() - 1).setIcon(R.drawable.ic_settings_white_24dp);
        menu.add(R.id.navigation_drawer_menu_category_other, R.id.nav_about, ORDER_OTHER + 1, R.string.action_about);
        menu.getItem(menu.size() - 1).setIcon(R.drawable.ic_info_outline_white_24dp);
        menu.add(R.id.navigation_drawer_menu_category_other, R.id.nav_logout, ORDER_OTHER + 2, R.string.logout);
        menu.getItem(menu.size() - 1).setIcon(R.drawable.ic_exit_to_app_white_48dp);
    }

    private void updateNavigationDrawerHeader() {
        if (!MusicPlayerRemote.getPlayingQueue().isEmpty()) {
            Song song = MusicPlayerRemote.getCurrentSong();
            if (navigationBinding == null) {
                navigationBinding = NavigationDrawerHeaderBinding.inflate(getLayoutInflater());

                binding.navigationView.addHeaderView(navigationBinding.getRoot());
                navigationBinding.getRoot().setOnClickListener(v -> {
                    binding.drawerLayout.closeDrawers();
                    if (getPanelState() == SlidingUpPanelLayout.PanelState.COLLAPSED) {
                        expandPanel();
                    }
                });
            }

            navigationBinding.title.setText(song.title);
            navigationBinding.text.setText(MusicUtil.getSongInfoString(song));

            CustomGlideRequest.Builder
                .from(this, song.primary, song.blurHash)
                .build().centerInside().into(navigationBinding.image);
        } else if (binding.navigationView.getHeaderCount() != 0) {
            binding.navigationView.removeHeaderView(navigationBinding.getRoot());
            navigationBinding = null;
        }
    }

    @Override
    public void onPlayMetadataChanged() {
        super.onPlayMetadataChanged();
        updateNavigationDrawerHeader();
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        updateNavigationDrawerHeader();
    }

    @Override
    public void onCreateCab(AttachedCab cab) {
        this.cab = cab;
    }

    @Override
    public void onBackPressed() {
        if (binding.drawerLayout.isDrawerOpen(binding.navigationView)) {
            binding.drawerLayout.closeDrawers();
        } else if (cab != null && AttachedCabKt.isActive(cab)) {
            AttachedCabKt.destroy(cab);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            if (binding.drawerLayout.isDrawerOpen(binding.navigationView)) {
                binding.drawerLayout.closeDrawer(binding.navigationView);
            } else {
                binding.drawerLayout.openDrawer(binding.navigationView);
            }

            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onPanelExpanded(View view) {
        super.onPanelExpanded(view);
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);
    }

    @Override
    public void onPanelCollapsed(View view) {
        super.onPanelCollapsed(view);
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED);
    }
}
