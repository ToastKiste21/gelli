package com.dkanada.gramophone.activities.base;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.NonNull;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.helper.ConnectionState;
import com.dkanada.gramophone.helper.LoginHelper;
import com.dkanada.gramophone.interfaces.StateListener;

public abstract class AbsMusicContentActivity extends AbsMusicPanelActivity implements StateListener {
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, @NonNull Intent intent) {
            if (intent.getAction() == null) return;

            switch(intent.getAction()) {
                case LoginHelper.STATE_ONLINE:
                    dispatchState(true);
                    break;
                case LoginHelper.STATE_OFFLINE:
                    dispatchState(false);
                    break;
            }
        }
    };

    // ConnectionState holds listeners weakly, so this has to stay a field of the activity
    private final Runnable connectionListener = () -> dispatchState(ConnectionState.isOnline());

    // null until a state has actually reached the activity
    private Boolean stateOnline;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final IntentFilter filter = new IntentFilter();
        filter.addAction(LoginHelper.STATE_POLLING);
        filter.addAction(LoginHelper.STATE_ONLINE);
        filter.addAction(LoginHelper.STATE_OFFLINE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }

        // a probe can answer before this receiver exists, and a listener that is registered this
        // early still misses nothing because onStart reads the state back
        ConnectionState.addListener(connectionListener);

        if (!isAuthenticated()) {
            LoginHelper.probe(this);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();

        dispatchState(ConnectionState.isOnline());
    }

    @Override
    protected void onResume() {
        super.onResume();

        // coming back to the foreground is the user asking again, which is the only way out of
        // offline mode on a device too old for the connectivity watcher
        if (!isAuthenticated() || !ConnectionState.isOnline()) {
            LoginHelper.probe(this);
        }
    }

    @Override
    protected void onDestroy() {
        ConnectionState.removeListener(connectionListener);
        unregisterReceiver(receiver);

        super.onDestroy();
    }

    /**
     * The shared api client is built when the process starts and is never null, so the two
     * {@code App.getApiClient() == null} checks this replaces could not fire. The access token is
     * what actually says whether a login or a probe has configured the client.
     */
    private boolean isAuthenticated() {
        return App.getApiClient().getAccessToken() != null;
    }

    /**
     * Hands a state to the activity, at most once per change.
     *
     * <p>Both hooks may commit fragment transactions, which throws once the instance state has
     * been saved, and a probe can now answer while the activity is stopped. An update that arrives
     * in that window is dropped and read back from {@link ConnectionState} in {@link #onStart()},
     * which runs after the fragment manager has been told the state is no longer saved.
     */
    /** counts the state changes, so a background read knows whether its answer is still wanted */
    private int stateGeneration;

    /** taken before a background read starts and checked again before its result is used */
    protected int getStateGeneration() {
        return stateGeneration;
    }

    private void dispatchState(boolean online) {
        if (isFinishing() || isDestroyed()) return;
        if (getSupportFragmentManager().isStateSaved()) return;

        // the state starts out online, so an activity created before the first probe answered
        // would otherwise load with no credentials and never hear the answer
        if (online && !isAuthenticated()) return;

        if (stateOnline != null && stateOnline == online) return;
        stateOnline = online;
        stateGeneration++;

        if (online) {
            onStateOnline();
        } else {
            onStateOffline();
        }
    }

    @Override
    public void onStatePolling() {
    }

    @Override
    public void onStateOffline() {
    }
}
