package com.dkanada.gramophone.service;

import android.content.Context;

import com.dkanada.gramophone.App;
import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.util.PreferenceUtil;
import androidx.media3.common.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

public class QueueManager {
    public static final int REPEAT_MODE_NONE = 0;
    public static final int REPEAT_MODE_THIS = 1;
    public static final int REPEAT_MODE_ALL = 2;

    public static final int SHUFFLE_MODE_NONE = 0;
    public static final int SHUFFLE_MODE_SHUFFLE = 1;

    private final Context context;
    private final QueueCallbacks callbacks;

    // guards every mutable field below; callbacks are invoked after it has been released, both to
    // keep database and playback work off the lock and so that a callback reaching back into the
    // queue from another thread cannot deadlock against it
    private final Object lock = new Object();

    // both queues are copy on write: a mutator publishes a new list instead of changing the one it
    // replaces, so a list handed out by getPlayingQueue() never changes under its reader
    private List<Song> playingQueue = new ArrayList<>();
    private List<Song> shuffledQueue = new ArrayList<>();

    private int position = 0;
    private int restoredProgress = 0;
    private boolean resetCurrentSong = true;

    private int shuffleMode;
    private @Player.RepeatMode int repeatMode;

    public QueueManager(Context context, QueueCallbacks callbacks) {
        this.context = context;
        this.callbacks = callbacks;
    }

    public void setPlayingQueueAndPosition(List<Song> queue, int position) {
        synchronized (lock) {
            this.position = position;
            this.playingQueue = new ArrayList<>(queue);
            this.shuffledQueue = new ArrayList<>(queue);
            shuffleQueue();
        }

        callbacks.onQueueChanged();
    }

    public List<Song> getPlayingQueue() {
        synchronized (lock) {
            return shuffleMode == SHUFFLE_MODE_SHUFFLE ? shuffledQueue : playingQueue;
        }
    }

    public int getPosition() {
        synchronized (lock) {
            return position;
        }
    }

    public Song getCurrentSong() {
        synchronized (lock) {
            return getSongAt(position);
        }
    }

    public Song getSongAt(int position) {
        // read the queue once, it can be replaced by another thread between the two statements
        List<Song> queue = getPlayingQueue();

        if (position >= 0 && position < queue.size()) {
            return queue.get(position);
        }

        return null;
    }

    public void setPosition(int position) {
        synchronized (lock) {
            this.position = position;
        }
    }

    public void setNextPosition() {
        synchronized (lock) {
            int size = getPlayingQueue().size();
            if (size == 0) return;

            switch (getRepeatMode()) {
                case REPEAT_MODE_NONE:
                case REPEAT_MODE_THIS:
                    position = Math.min(position + 1, size - 1);
                    break;
                case REPEAT_MODE_ALL:
                    position = (position + 1) % size;
                    break;
            }
        }
    }

    public void setPreviousPosition() {
        synchronized (lock) {
            int size = getPlayingQueue().size();
            if (size == 0) return;

            switch (getRepeatMode()) {
                case REPEAT_MODE_NONE:
                case REPEAT_MODE_THIS:
                    position = Math.max(position - 1, 0);
                    break;
                case REPEAT_MODE_ALL:
                    position = (position - 1 + size) % size;
                    break;
            }
        }
    }

    public int getRepeatMode() {
        synchronized (lock) {
            return repeatMode;
        }
    }

    public int getShuffleMode() {
        synchronized (lock) {
            return shuffleMode;
        }
    }

    public void toggleShuffle() {
        if (getShuffleMode() == SHUFFLE_MODE_NONE) {
            setShuffleMode(SHUFFLE_MODE_SHUFFLE);
        } else {
            setShuffleMode(SHUFFLE_MODE_NONE);
        }
    }

    public void setRepeatMode(final int repeatMode) {
        switch (repeatMode) {
            case REPEAT_MODE_NONE:
            case REPEAT_MODE_ALL:
            case REPEAT_MODE_THIS:
                synchronized (lock) {
                    this.repeatMode = repeatMode;
                }

                PreferenceUtil.getInstance(context).setRepeat(repeatMode);
                callbacks.onRepeatModeChanged();
                break;
        }
    }

    public void setShuffleMode(final int shuffleMode) {
        PreferenceUtil.getInstance(context).setShuffle(shuffleMode);

        synchronized (lock) {
            switch (shuffleMode) {
                case SHUFFLE_MODE_SHUFFLE:
                    this.shuffleMode = shuffleMode;
                    shuffleQueue();

                    break;
                case SHUFFLE_MODE_NONE:
                    Song currentSong2 = getCurrentSong();
                    String currentSongId = currentSong2 != null ? currentSong2.id : null;
                    int newPosition = 0;

                    if (currentSongId != null) {
                        Optional<Song> match = playingQueue.stream()
                                .filter(song -> song.id.equals(currentSongId))
                                .findFirst();

                        if (match.isPresent()) {
                            newPosition = playingQueue.indexOf(match.get());
                        }
                    }

                    shuffledQueue = new ArrayList<>(playingQueue);

                    position = newPosition;
                    this.shuffleMode = shuffleMode;
                    break;
            }

            resetCurrentSong = false;
        }

        callbacks.onShuffleModeChanged();
        callbacks.onQueueChanged();
    }

    // callers have to hold the lock
    private void shuffleQueue() {
        if (shuffleMode == SHUFFLE_MODE_SHUFFLE) {
            List<Song> shuffled = new ArrayList<>(playingQueue);

            if (!shuffled.isEmpty()) {
                if (position >= 0 && position < shuffled.size()) {
                    Song song = shuffled.remove(position);

                    Collections.shuffle(shuffled);
                    shuffled.add(0, song);
                } else {
                    Collections.shuffle(shuffled);
                }
            }

            this.shuffledQueue = shuffled;
            position = 0;
        }
    }

    public void addSong(int position, Song song) {
        synchronized (lock) {
            List<Song> playing = new ArrayList<>(playingQueue);
            List<Song> shuffled = new ArrayList<>(shuffledQueue);

            // the caller derived the index from a queue that may have changed in the meantime,
            // and a queue saved by an older version can be out of step with the one beside it
            int index = Math.max(0, Math.min(position, Math.min(playing.size(), shuffled.size())));

            playing.add(index, song);
            shuffled.add(index, song);

            playingQueue = playing;
            shuffledQueue = shuffled;

            resetCurrentSong = false;
        }

        callbacks.onQueueChanged();
    }

    public void addSong(Song song) {
        synchronized (lock) {
            List<Song> playing = new ArrayList<>(playingQueue);
            List<Song> shuffled = new ArrayList<>(shuffledQueue);

            playing.add(song);
            shuffled.add(song);

            playingQueue = playing;
            shuffledQueue = shuffled;

            resetCurrentSong = false;
        }

        callbacks.onQueueChanged();
    }

    public void addSongs(int position, List<Song> songs) {
        synchronized (lock) {
            List<Song> playing = new ArrayList<>(playingQueue);
            List<Song> shuffled = new ArrayList<>(shuffledQueue);

            // the caller derived the index from a queue that may have changed in the meantime,
            // and a queue saved by an older version can be out of step with the one beside it
            int index = Math.max(0, Math.min(position, Math.min(playing.size(), shuffled.size())));

            playing.addAll(index, songs);
            shuffled.addAll(index, songs);

            playingQueue = playing;
            shuffledQueue = shuffled;

            resetCurrentSong = false;
        }

        callbacks.onQueueChanged();
    }

    public void addSongs(List<Song> songs) {
        synchronized (lock) {
            List<Song> playing = new ArrayList<>(playingQueue);
            List<Song> shuffled = new ArrayList<>(shuffledQueue);

            playing.addAll(songs);
            shuffled.addAll(songs);

            playingQueue = playing;
            shuffledQueue = shuffled;

            resetCurrentSong = false;
        }

        callbacks.onQueueChanged();
    }

    public void removeSong(int position) {
        synchronized (lock) {
            if (position < 0 || position >= getPlayingQueue().size()) return;

            List<Song> playing = new ArrayList<>(playingQueue);
            List<Song> shuffled = new ArrayList<>(shuffledQueue);

            // moveSong only reorders the queue that is playing, so the two queues can hold the
            // same songs in a different order; take the song out of the other one by value or the
            // queues end up with different songs and the save writes rows for a song it dropped
            if (shuffleMode == SHUFFLE_MODE_NONE) {
                shuffled.remove(playing.remove(position));
            } else {
                playing.remove(shuffled.remove(position));
            }

            playingQueue = playing;
            shuffledQueue = shuffled;

            int currentPosition = this.position;
            if (position != currentPosition) {
                resetCurrentSong = false;
            } else {
                // the song that was playing is gone, so whatever takes its place has to start
                resetCurrentSong = true;
            }

            if (position < currentPosition) {
                currentPosition = currentPosition - 1;
            }

            // the removed song can have been the last one, and ExoPlayer throws on a position
            // past the end of the queue it is given
            // clamp against the queue that is actually handed to the player, which is the
            // shuffled one while shuffle is on and can have a different length
            List<Song> remaining = getPlayingQueue();
            this.position = remaining.isEmpty() ? 0 : Math.min(currentPosition, remaining.size() - 1);
        }

        callbacks.onQueueChanged();
    }

    public void moveSong(int from, int to) {
        if (from == to) return;

        synchronized (lock) {
            List<Song> queue = new ArrayList<>(getPlayingQueue());
            if (from < 0 || from >= queue.size() || to < 0 || to >= queue.size()) return;

            final int currentPosition = position;
            Song songToMove = queue.remove(from);
            queue.add(to, songToMove);

            if (shuffleMode == SHUFFLE_MODE_SHUFFLE) {
                shuffledQueue = queue;
            } else {
                playingQueue = queue;
            }

            if (from > currentPosition && to <= currentPosition) {
                position = currentPosition + 1;
            } else if (from < currentPosition && to >= currentPosition) {
                position = currentPosition - 1;
            } else if (from == currentPosition) {
                position = to;
            }

            resetCurrentSong = false;
        }

        callbacks.onQueueChanged();
    }

    public void clearQueue() {
        synchronized (lock) {
            playingQueue = new ArrayList<>();
            shuffledQueue = new ArrayList<>();

            position = 0;
        }

        callbacks.onQueueChanged();
    }

    public long getQueueDurationMillis(int position) {
        List<Song> queue;
        synchronized (lock) {
            queue = playingQueue;
        }

        long duration = 0;
        for (int i = position + 1; i < queue.size(); i++) {
            duration += queue.get(i).duration;
        }

        return duration;
    }

    public void cycleRepeatMode() {
        switch (getRepeatMode()) {
            case REPEAT_MODE_NONE:
                setRepeatMode(REPEAT_MODE_ALL);
                break;
            case REPEAT_MODE_ALL:
                setRepeatMode(REPEAT_MODE_THIS);
                break;
            default:
                setRepeatMode(REPEAT_MODE_NONE);
                break;
        }
    }

    public void restoreQueue() {
        int savedPosition = PreferenceUtil.getInstance(context).getPosition();
        int savedProgress = PreferenceUtil.getInstance(context).getProgress();
        int savedShuffleMode = PreferenceUtil.getInstance(context).getShuffle();
        int savedRepeatMode = PreferenceUtil.getInstance(context).getRepeat();

        // read the queues before taking the lock, this runs on the queue thread
        List<Song> playing = new ArrayList<>(App.getDatabase().queueSongDao().getQueue(0));
        List<Song> shuffled = new ArrayList<>(App.getDatabase().queueSongDao().getQueue(1));

        synchronized (lock) {
            playingQueue = playing;
            shuffledQueue = shuffled;

            restoredProgress = savedProgress;
            shuffleMode = savedShuffleMode;
            repeatMode = savedRepeatMode;

            // a song of the saved queue can be gone from the database, so the saved position is
            // not necessarily inside the queue that came back
            int size = getPlayingQueue().size();
            position = size == 0 ? 0 : Math.max(0, Math.min(savedPosition, size - 1));
        }

        callbacks.onQueueChanged();
        callbacks.onRepeatModeChanged();
        callbacks.onShuffleModeChanged();
    }

    public void saveQueue() {
        int savedPosition;
        List<Song> playing;
        List<Song> shuffled;

        // one snapshot of all three, the database work must not see a queue change halfway
        synchronized (lock) {
            savedPosition = position;
            playing = playingQueue;
            shuffled = shuffledQueue;
        }

        PreferenceUtil.getInstance(context).setPosition(savedPosition);
        App.getDatabase().queueSongDao().updateQueues(playing, shuffled);
    }

    public int getRestoredProgress() {
        synchronized (lock) {
            int progress = restoredProgress;
            restoredProgress = 0;

            return progress;
        }
    }

    public boolean isResetCurrentSong() {
        synchronized (lock) {
            boolean reset = resetCurrentSong;
            resetCurrentSong = true;

            return reset;
        }
    }

    interface QueueCallbacks {
        void onQueueChanged();
        void onRepeatModeChanged();
        void onShuffleModeChanged();
    }
}
