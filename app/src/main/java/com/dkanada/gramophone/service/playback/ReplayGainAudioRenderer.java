package com.dkanada.gramophone.service.playback;

import android.content.Context;
import android.os.Handler;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.MediaSource;

import com.dkanada.gramophone.util.ReplayGainStore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tells the gain processor which track is playing, early enough that it matters.
 *
 * <p>No listener on the player can do this. By the time one fires, the next track's audio has
 * been decoded, run through the processors and handed to the audio device, so a gain set there
 * lands somewhere inside the first second of the track - which is the jump it is meant to
 * prevent. The renderer sits upstream of all of that.
 *
 * <p>Being told which track is coming and knowing when it starts are two different moments. The
 * player reads ahead, by seconds, and can finish reading a short track before the one being
 * heard has ended, so what arrives here is a series of tracks each with the point in the output
 * stream where it begins. Keying on that point is what keeps the two in step: whichever track
 * becomes the output stream gets its own figure, whether it is the first of the queue or the
 * third one read ahead.
 */
@OptIn(markerClass = UnstableApi.class)
class ReplayGainAudioRenderer extends MediaCodecAudioRenderer {
    private static final String TAG = ReplayGainAudioRenderer.class.getSimpleName();

    /** no more than the renderer can read ahead, and a stale entry is of no use anyway */
    private static final int MAX_PENDING = 8;

    private final ReplayGainAudioProcessor processor;

    private final Timeline.Window window = new Timeline.Window();
    private final Timeline.Period period = new Timeline.Period();

    /** where each track begins in the output stream against which track it is; playback thread */
    private final Map<Long, String> upcoming = new LinkedHashMap<Long, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, String> eldest) {
            return size() > MAX_PENDING;
        }
    };

    private volatile String currentId;

    ReplayGainAudioRenderer(Context context, MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback, Handler eventHandler,
            AudioRendererEventListener eventListener, AudioSink audioSink,
            ReplayGainAudioProcessor processor) {
        super(context, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink);

        this.processor = processor;
    }

    /** the player is about to start reading a track, which can be long before it is heard */
    @Override
    protected void onStreamChanged(Format[] formats, long startPositionUs, long offsetUs,
            MediaSource.MediaPeriodId mediaPeriodId) throws ExoPlaybackException {
        String id = resolve(mediaPeriodId);
        if (id != null) upcoming.put(offsetUs, id);

        // the handover below can happen from inside this call, so the entry goes in first
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
    }

    /**
     * A track has become the output stream. That is the moment its gain belongs to, and it is
     * reported for every track including the first, which is why nothing here needs a special
     * case. What follows is the sink's own flush, where the processor latches the value before
     * the track's first sample.
     */
    @Override
    protected void onOutputStreamOffsetUsChanged(long outputStreamOffsetUs) {
        super.onOutputStreamOffsetUsChanged(outputStreamOffsetUs);

        String id = upcoming.remove(outputStreamOffsetUs);

        currentId = id;
        processor.setGainDb(ReplayGainStore.gainOf(id));
    }

    @Override
    protected void onDisabled() {
        upcoming.clear();
        currentId = null;

        super.onDisabled();
    }

    /**
     * A figure that only arrived after its track began still belongs to it. Applied late it is
     * a ramp rather than a step, so the correction is a short slide rather than a click, and it
     * can only happen the first time a track is ever played.
     */
    void onGainResolved(String id) {
        if (id == null || !id.equals(currentId)) return;

        processor.setGainDb(ReplayGainStore.gainOf(id));
    }

    private String resolve(MediaSource.MediaPeriodId mediaPeriodId) {
        if (mediaPeriodId == null) return null;

        try {
            Timeline timeline = getTimeline();
            if (timeline.isEmpty()) return null;

            int index = timeline.getPeriodByUid(mediaPeriodId.periodUid, period).windowIndex;
            MediaItem item = timeline.getWindow(index, window).mediaItem;

            return item.mediaId;
        } catch (Exception exception) {
            // playing at the wrong level beats not playing, so this never reaches the player
            Log.w(TAG, "could not tell which track is starting", exception);
            return null;
        }
    }
}
