package com.dkanada.gramophone.helper;

import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.BuildConfig;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.model.User;
import com.dkanada.gramophone.util.PreferenceUtil;
import com.dkanada.gramophone.util.QueryUtil;
import com.dkanada.gramophone.util.ReplayGainStore;

import org.jellyfin.apiclient.interaction.EmptyResponse;
import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.session.ClientCapabilities;
import org.jellyfin.apiclient.model.system.SystemInfo;

/**
 * Re-authenticates the stored user against the server and broadcasts the result.
 *
 * <p>This used to be a {@code Service} started from {@code Activity.onResume()}. Android 12
 * forbids starting a background service from a process the system already considers background,
 * which it does when the activity resumes while the screen is off, so the app crashed with
 * {@code BackgroundServiceStartNotAllowedException} on launch. None of the work needs a service:
 * the api client call is already asynchronous, so it runs here directly.
 */
public final class LoginHelper {
    private static final String PACKAGE_NAME = BuildConfig.APPLICATION_ID;

    public static final String STATE_POLLING = PACKAGE_NAME + ".unknown";
    public static final String STATE_ONLINE = PACKAGE_NAME + ".online";
    public static final String STATE_OFFLINE = PACKAGE_NAME + ".offline";

    private LoginHelper() {
    }

    /**
     * Counts probes so a slow answer cannot overwrite a newer one. Several callers can probe at
     * once -- the splash screen, every connectivity change, each content activity -- and Volley
     * delivers on whichever request finishes last, so without this an old failure could publish
     * offline after a newer success already published online, and that wrong state would stick.
     */
    private static int generation;

    public static void refresh(Context context) {
        Context appContext = context.getApplicationContext();
        broadcast(appContext, STATE_POLLING);

        User user = App.getDatabase().userDao().getUser(PreferenceUtil.getInstance(appContext).getUser());
        if (user == null) {
            Toast.makeText(appContext, appContext.getResources().getString(R.string.error_unexpected), Toast.LENGTH_SHORT).show();
            return;
        }

        App.getApiClient().ChangeServerLocation(user.server);
        App.getApiClient().SetAuthenticationInfo(user.token, user.id);

        // everything here runs on the main thread, so a plain counter is enough
        final int current = ++generation;

        App.getApiClient().GetSystemInfoAsync(new Response<SystemInfo>() {
            @Override
            public void onResponse(SystemInfo result) {
                if (current != generation) return;

                ClientCapabilities clientCapabilities = new ClientCapabilities();
                clientCapabilities.setSupportsMediaControl(true);
                clientCapabilities.setSupportsPersistentIdentifier(true);

                App.getWebSocket().ensureConnected();
                App.getApiClient().ReportCapabilities(clientCapabilities, new EmptyResponse());

                ConnectionState.setOnline(true);
                broadcast(appContext, STATE_ONLINE);

                // downloads made before this version have no metadata row yet
                QueryUtil.backfillCachedSongs();
                QueryUtil.fillAlbumArtists();
                ReplayGainStore.sweepDownloads();
            }

            @Override
            public void onError(Exception exception) {
                if (current != generation) return;

                ConnectionState.setOnline(false);
                broadcast(appContext, STATE_OFFLINE);
            }
        });
    }

    /**
     * Re-checks the server after a connectivity hint, without the side effects of a user driven
     * {@link #refresh(Context)}.
     *
     * <p>Connectivity callbacks arrive at any moment, including while logged out, where refresh
     * would only toast an error. A probe also has to leave the shared api client alone while
     * another screen has pointed it at a different server, or it retargets that client under an
     * in-flight login.
     */
    public static void probe(Context context) {
        Context appContext = context.getApplicationContext();

        User user = App.getDatabase().userDao().getUser(PreferenceUtil.getInstance(appContext).getUser());
        if (user == null) return;

        String address = App.getApiClient().getServerAddress();
        if (address != null && !address.equals(user.server)) return;

        refresh(appContext);
    }

    private static void broadcast(Context context, String action) {
        Intent intent = new Intent(action);
        intent.setPackage(context.getPackageName());

        context.sendBroadcast(intent);
    }
}
