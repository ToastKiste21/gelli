package com.dkanada.gramophone.dialogs;

import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;

import com.afollestad.materialdialogs.MaterialDialog;
import com.dkanada.gramophone.R;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.util.MusicUtil;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class SongShareDialog extends DialogFragment {
    public static final String TAG = SongShareDialog.class.getSimpleName();

    @NonNull
    public static SongShareDialog create(final Song song) {
        final SongShareDialog dialog = new SongShareDialog();
        final Bundle args = new Bundle();
        args.putParcelable("song", song);
        dialog.setArguments(args);
        return dialog;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        final Song song = getArguments().getParcelable("song");
        final String currentlyListening = getString(R.string.currently_listening_to_x_by_x, song.title, song.artistName);

        // there is nothing to share unless the song was downloaded
        final boolean downloaded = new File(MusicUtil.getFileUri(song)).exists();

        final List<CharSequence> items = new ArrayList<>();
        if (downloaded) items.add(getString(R.string.the_audio_file));
        items.add("\u201C" + currentlyListening + "\u201D");

        return new MaterialDialog.Builder(requireActivity())
                .title(R.string.what_do_you_want_to_share)
                .items(items.toArray(new CharSequence[0]))
                .itemsCallback((materialDialog, view, i, charSequence) -> {
                    if (downloaded && i == 0) {
                        Intent fileIntent = MusicUtil.createShareSongFileIntent(song, requireContext());

                        // an intent without an action means the file could not be shared
                        if (fileIntent.getAction() != null) {
                            startActivity(Intent.createChooser(fileIntent, null));
                        }
                    } else {
                        Intent intent = new Intent()
                                .setAction(Intent.ACTION_SEND)
                                .putExtra(Intent.EXTRA_TEXT, currentlyListening)
                                .setType("text/plain");
                        startActivity(Intent.createChooser(intent, null));
                    }
                })
                .build();
    }
}
