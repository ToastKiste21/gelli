package com.dkanada.gramophone;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.room.Room;

import com.dkanada.gramophone.database.JellyDatabase;
import com.google.android.material.color.DynamicColors;
import com.dkanada.gramophone.helper.EventListener;
import com.dkanada.gramophone.helper.LoginHelper;
import com.dkanada.gramophone.network.JellyfinHttpClient;
import com.dkanada.gramophone.network.JellyfinWebSocket;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.dkanada.gramophone.views.shortcuts.DynamicShortcutManager;
import com.melegy.redscreenofdeath.RedScreenOfDeath;

import org.jellyfin.apiclient.interaction.AndroidDevice;
import org.jellyfin.apiclient.interaction.ApiClient;
import org.jellyfin.apiclient.interaction.device.IDevice;
import org.jellyfin.apiclient.interaction.http.IAsyncHttpClient;
import org.jellyfin.apiclient.logging.AndroidLogger;
import org.jellyfin.apiclient.logging.ILogger;

public class App extends Application {
    // long enough to swallow the lost/available pair of a network handover
    private static final long PROBE_DELAY = 500;

    private static App app;

    private static JellyDatabase database;
    private static ApiClient apiClient;
    private static JellyfinWebSocket webSocket;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable serverProbe = () -> LoginHelper.probe(this);

    @Override
    public void onCreate() {
        super.onCreate();

        if (BuildConfig.DEBUG) {
            RedScreenOfDeath.init(this);
        }

        app = this;
        DynamicColors.applyToActivitiesIfAvailable(this);
        database = createDatabase(this);
        apiClient = createApiClient(this);
        webSocket = new JellyfinWebSocket(new AndroidLogger(App.class.getName()), new EventListener(), apiClient);

        if (database.userDao().getUsers().size() == 0) {
            PreferenceUtil.getInstance(this).setServer(null);
            PreferenceUtil.getInstance(this).setUser(null);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            new DynamicShortcutManager(this).initDynamicShortcuts();
        }

        registerNetworkWatcher();
    }

    /**
     * Re-probes the server whenever an internet capable network appears or disappears.
     *
     * <p>Neither callback is evidence by itself: one is delivered at registration for every
     * network that is already up, and a wifi to mobile handover arrives as a loss followed by an
     * availability. Both only mean "ask again", so they collapse into a single delayed probe and
     * only its answer is allowed to change the connection state.
     */
    private void registerNetworkWatcher() {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return;

        NetworkRequest request = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();

        try {
            manager.registerNetworkCallback(request, new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    scheduleProbe();
                }

                @Override
                public void onLost(@NonNull Network network) {
                    scheduleProbe();
                }
            });
        } catch (SecurityException exception) {
            // ACCESS_NETWORK_STATE only reaches the merged manifest through a dependency, and the
            // app still has to start if that ever changes
            exception.printStackTrace();
        }
    }

    private void scheduleProbe() {
        mainHandler.removeCallbacks(serverProbe);
        mainHandler.postDelayed(serverProbe, PROBE_DELAY);
    }

    public static JellyDatabase createDatabase(Context context) {
        return Room.databaseBuilder(context, JellyDatabase.class, "database")
                .allowMainThreadQueries()
                .addMigrations(JellyDatabase.Migration2)
                .addMigrations(JellyDatabase.Migration3)
                .addMigrations(JellyDatabase.Migration4)
                .addMigrations(JellyDatabase.Migration5)
                .addMigrations(JellyDatabase.Migration6)
                .addMigrations(JellyDatabase.Migration7)
                .addMigrations(JellyDatabase.Migration8)
                .addMigrations(JellyDatabase.Migration10)
                .addMigrations(JellyDatabase.Migration10FromDraft)
                .addMigrations(JellyDatabase.Migration11)
                .build();
    }

    public static ApiClient createApiClient(Context context) {
        String appName = context.getString(R.string.app_name);
        String appVersion = BuildConfig.VERSION_NAME;

        @SuppressLint("HardwareIds")
        String deviceId = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        String deviceName = android.os.Build.MODEL;
        String server = PreferenceUtil.getInstance(context).getServer();

        ILogger logger = new AndroidLogger(context.getClass().getName());
        IAsyncHttpClient httpClient = new JellyfinHttpClient(logger, context);
        IDevice device = new AndroidDevice(deviceId, deviceName);
        EventListener eventListener = new EventListener();

        return new ApiClient(httpClient, logger, server, appName, appVersion, device, eventListener);
    }

    public static JellyDatabase getDatabase() {
        return database;
    }

    public static ApiClient getApiClient() {
        return apiClient;
    }

    public static JellyfinWebSocket getWebSocket() {
        return webSocket;
    }

    public static App getInstance() {
        return app;
    }
}
