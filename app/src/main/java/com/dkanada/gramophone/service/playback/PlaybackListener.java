package com.dkanada.gramophone.service.playback;

public interface PlaybackListener {
    void onStateChanged(int state);

    void onReadyChanged(boolean ready, int reason);

    void onTrackChanged(int reason);

    /** the queue moved on because an item would not play, which no sleep timer should count */
    void onTrackFailed();
}
