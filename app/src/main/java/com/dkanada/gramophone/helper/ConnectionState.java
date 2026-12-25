package com.dkanada.gramophone.helper;

import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Whether the server is currently reachable.
 *
 * <p>Nothing used to remember this. Every screen built its content inside the success callback of
 * a query, so a request that never answered left the screen empty with no way back. The state is
 * kept here instead, where a screen can read it before it draws anything and be told when it
 * changes.
 *
 * <p>Only the result of a {@link LoginHelper} probe may set it. Connectivity callbacks are hints
 * about the radio, not answers about the server, and treating them as answers makes the state flap
 * on an ordinary network handover.
 *
 * <p>Listeners are held weakly, like {@code util.DownloadCache}: a screen that is garbage
 * collected without detaching cleanly cannot keep its activity alive through this registry.
 */
public final class ConnectionState {
    private static final Set<Runnable> listeners =
            Collections.newSetFromMap(new WeakHashMap<Runnable, Boolean>());

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static volatile boolean online = true;

    private ConnectionState() {
    }

    public static boolean isOnline() {
        return online;
    }

    /** Safe to call from any thread; listeners always run on the main thread. */
    public static void setOnline(boolean online) {
        synchronized (ConnectionState.class) {
            if (ConnectionState.online == online) return;
            ConnectionState.online = online;
        }

        Runnable[] snapshot;
        synchronized (listeners) {
            snapshot = listeners.toArray(new Runnable[0]);
        }

        for (Runnable listener : snapshot) {
            mainHandler.post(listener);
        }
    }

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
}
