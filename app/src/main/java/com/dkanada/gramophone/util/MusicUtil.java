package com.dkanada.gramophone.util;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.BuildConfig;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.model.Album;
import com.dkanada.gramophone.model.Artist;
import com.dkanada.gramophone.model.Codec;
import com.dkanada.gramophone.model.Genre;
import com.dkanada.gramophone.model.Song;

import org.jellyfin.apiclient.interaction.ApiClient;
import org.jellyfin.apiclient.interaction.Response;
import org.jellyfin.apiclient.model.dto.UserItemDataDto;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class MusicUtil {
    public static String getTranscodeUri(Song song) {
        PreferenceUtil preferenceUtil = PreferenceUtil.getInstance(App.getInstance());

        StringBuilder builder = new StringBuilder(256);
        ApiClient apiClient = App.getApiClient();

        builder.append(apiClient.getApiUrl());
        builder.append("/Audio/");
        builder.append(song.id);
        builder.append("/universal");
        builder.append("?UserId=").append(apiClient.getCurrentUserId());
        builder.append("&PlaySessionId=").append(song.id.hashCode());
        builder.append("&DeviceId=").append(apiClient.getDeviceId());

        // web client maximum is 12444445 and 320kbps is 320000
        builder.append("&MaxStreamingBitrate=").append(preferenceUtil.getMaximumBitrate());

        List<Codec> codecs = preferenceUtil.getDirectPlayCodecs();
        Stream<String> values = codecs.stream().map(codec -> codec.value);

        if (codecs.size() != 0) {
            builder.append("&Container=").append(values.collect(Collectors.joining(",")));
        }

        builder.append("&TranscodingContainer=ts");
        builder.append("&TranscodingProtocol=hls");

        // preferred codec when transcoding
        // ToDo: Think about removing this. The server doesn't seem to respect it anyways
        builder.append("&AudioCodec=").append(preferenceUtil.getTranscodeCodec());

        // the access token goes into the Authorization header, see JellyfinAuth

        Log.i(MusicUtil.class.getName(), "playing audio: " + builder);
        return builder.toString();
    }

    public static String getDownloadUri(Song song) {
        StringBuilder builder = new StringBuilder(256);

        builder.append(App.getApiClient().getApiUrl());
        builder.append("/Items/");
        builder.append(song.id);
        builder.append("/Download");

        // the access token goes into the Authorization header, see JellyfinAuth

        return builder.toString();
    }

    public static String getFileUri(Song song) {
        File root = getDownloadRoot();

        String path = "/" + component(song.artistName) + "/" + component(song.albumName);
        String name = "/" + song.discNumber + "." + song.trackNumber + " - " + ascii(song.title) + "." + container(song.container);

        return root + path + name;
    }

    @NonNull
    public static File getDownloadRoot() {
        return new File(PreferenceUtil.getInstance(App.getInstance()).getLocationDownload(), "music");
    }

    /**
     * Checks that a path built from server supplied names really is inside the download directory.
     * Anything that writes to or deletes a download has to ask this first.
     */
    public static boolean isInsideDownloadRoot(File file) {
        try {
            String root = getDownloadRoot().getCanonicalPath();
            return file.getCanonicalPath().startsWith(root + File.separator);
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    @NonNull
    public static String ascii(String string) {
        return string == null ? "Unknown" : string.replaceAll("[\\x00-\\x1F\\x22\\x2A\\x2F\\x3A\\x3C\\x3E\\x3F\\x5C\\x7C\\x7F]", "");
    }

    /**
     * Artist and album names become directory names. {@link #ascii(String)} removes the separators
     * but keeps dot segments, so a name of ".." would walk out of the download directory. Every
     * other name is passed through unchanged, otherwise existing downloads could not be found.
     *
     * <p>That includes a name the filter empties out, such as an album called "?". Earlier
     * versions wrote those to a path with an empty segment, which the file system collapses, and
     * renaming them here would hide every one of those downloads.
     */
    @NonNull
    private static String component(String string) {
        String value = ascii(string);
        if (value.equals(".") || value.equals("..")) return "Unknown";

        return value;
    }

    /**
     * The container is part of the file name and only needs the character filter. A missing one
     * stays the literal "null" of the previous string concatenation so those downloads still
     * resolve to the same path.
     *
     * <p>Missing means null or empty: a Song built from a server response carries "" for an item
     * the server has not probed, while the same song read back out of Room carries null, and the
     * two have to name the same file.
     */
    @NonNull
    private static String container(String string) {
        return string == null || string.isEmpty() ? "null" : ascii(string);
    }

    public static boolean deleteDownload(Song song) {
        File audio = new File(getFileUri(song));
        boolean fileDeleted = isInsideDownloadRoot(audio) && (!audio.exists() || audio.delete());

        // dropping the row while the file stays would strand the file: nothing else knows it is
        // there, and the song would look undownloaded while the space remains taken
        if (!fileDeleted) return false;

        App.getDatabase().cacheDao().deleteCache(song.id);
        DownloadCache.notifyChanged();
        return true;
    }

    @NonNull
    public static Intent createShareSongFileIntent(@NonNull final Song song, Context context) {
        File audio = new File(getFileUri(song));

        try {
            Uri uri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID, audio);

            return new Intent()
                    .setAction(Intent.ACTION_SEND)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .setType("audio/*");
        } catch (IllegalArgumentException e) {
            // a custom download location can be outside of every path in provider_paths
            e.printStackTrace();
            Toast.makeText(context, R.string.error_share_file, Toast.LENGTH_SHORT).show();
            return new Intent();
        }
    }

    @NonNull
    public static String getArtistInfoString(@NonNull final Context context, @NonNull final Artist artist) {
        return artist.genres.size() != 0 ? artist.genres.get(0).name : "";
    }

    @NonNull
    public static String getAlbumInfoString(@NonNull final Context context, @NonNull final Album album) {
        return album.artistName;
    }

    @NonNull
    public static String getSongInfoString(@NonNull final Song song) {
        return song.albumName;
    }

    @NonNull
    public static String getGenreInfoString(@NonNull final Context context, @NonNull final Genre genre) {
        int songCount = genre.songCount;
        return MusicUtil.getSongCountString(context, songCount);
    }

    @NonNull
    public static String getPlaylistInfoString(@NonNull final Context context, @NonNull List<Song> songs) {
        final long duration = getTotalDuration(context, songs);

        return MusicUtil.buildInfoString(
            MusicUtil.getSongCountString(context, songs.size()),
            MusicUtil.getReadableDurationString(duration)
        );
    }

    @NonNull
    public static String getSongCountString(@NonNull final Context context, int songCount) {
        final String songString = songCount == 1 ? context.getResources().getString(R.string.song) : context.getResources().getString(R.string.songs);
        return songCount + " " + songString;
    }

    @NonNull
    public static String getAlbumCountString(@NonNull final Context context, int albumCount) {
        final String albumString = albumCount == 1 ? context.getResources().getString(R.string.album) : context.getResources().getString(R.string.albums);
        return albumCount + " " + albumString;
    }

    @NonNull
    public static String getYearString(int year) {
        return year > 0 ? String.valueOf(year) : "-";
    }

    public static long getTotalDuration(@NonNull final Context context, @NonNull List<Song> songs) {
        long duration = 0;
        for (int i = 0; i < songs.size(); i++) {
            duration += songs.get(i).duration;
        }

        return duration;
    }

    public static String getReadableDurationString(long songDurationMillis) {
        long minutes = (songDurationMillis / 1000) / 60;
        long seconds = (songDurationMillis / 1000) % 60;

        if (minutes < 60) {
            return String.format(Locale.getDefault(), "%01d:%02d", minutes, seconds);
        } else {
            long hours = minutes / 60;
            minutes = minutes % 60;
            return String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds);
        }
    }

    @NonNull
    public static String buildInfoString(@Nullable final String one, @Nullable final String two) {
        if (TextUtils.isEmpty(one)) {
            return TextUtils.isEmpty(two) ? "" : two;
        }

        if (TextUtils.isEmpty(two)) {
            return TextUtils.isEmpty(one) ? "" : one;
        }

        return one + "  •  " + two;
    }

    /** one thread, a flag write must never sit in front of anything the ui is waiting for */
    private static final ExecutorService favoriteExecutor = Executors.newSingleThreadExecutor();

    private static void persistFavorite(Song song) {
        favoriteExecutor.execute(() -> {
            Song stored = App.getDatabase().songDao().getSong(song.id);
            if (stored == null) return;

            stored.favorite = song.favorite;
            App.getDatabase().songDao().updateSongs(Collections.singletonList(stored));
        });
    }

    public static void toggleFavorite(Song song) {
        final boolean previous = song.favorite;

        // the caller refreshes its icon from the flag as soon as this returns
        song.favorite = !song.favorite;

        String user = App.getApiClient().getCurrentUserId();
        App.getApiClient().UpdateFavoriteStatusAsync(song.id, user, song.favorite, new Response<UserItemDataDto>() {
                @Override
                public void onResponse(UserItemDataDto data) {
                    song.favorite = data.getIsFavorite();

                    // the songs row is what the favorites tab reads without a server, and
                    // nothing else ever writes this flag back to it
                    persistFavorite(song);
                }

                @Override
                public void onError(Exception exception) {
                    exception.printStackTrace();

                    // nothing was recorded on the server, so stop claiming otherwise
                    song.favorite = previous;
                    Toast.makeText(App.getInstance(), R.string.error_unexpected, Toast.LENGTH_SHORT).show();
                }
            }
        );
    }

    @NonNull
    public static String getSectionName(String musicMediaTitle) {
        if (TextUtils.isEmpty(musicMediaTitle)) return "";

        musicMediaTitle = musicMediaTitle.trim().toLowerCase();
        if (musicMediaTitle.startsWith("the ")) {
            musicMediaTitle = musicMediaTitle.substring(4);
        } else if (musicMediaTitle.startsWith("a ")) {
            musicMediaTitle = musicMediaTitle.substring(2);
        }

        if (musicMediaTitle.isEmpty()) {
            return "";
        }

        return String.valueOf(musicMediaTitle.charAt(0)).toUpperCase();
    }
}
