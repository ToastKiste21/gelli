package com.dkanada.gramophone.service.playback;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;

/**
 * Turns each track down to the loudness the server measured for it.
 *
 * <p>The gain is handed over before the track's first sample reaches here and latched in
 * {@link #onFlush()}, which the sink calls between the last sample of one track and the first of
 * the next. That is the whole reason there is nothing to fade: the figure only ever changes
 * where no audio is in flight. The ramp exists for the other case, when someone moves a slider
 * in the settings while a track is playing, and a step there would be a click.
 *
 * <p>Turning a quiet track up can ask for more than the format holds. Clamping to the end of the
 * scale flat-tops the wave, which is the ugliest thing this code could do to a recording, and
 * the server gives no peak level to back off by. So the boost runs through the soft knee the
 * ReplayGain standard points at: everything under half scale passes through untouched, and
 * above it the curve bends and can no longer reach the limit. Attenuating skips it entirely,
 * so the common case stays bit for bit what the decoder produced.
 */
@OptIn(markerClass = UnstableApi.class)
public class ReplayGainAudioProcessor extends BaseAudioProcessor {
    /** where the soft knee starts, half of full scale, about -6 dBFS */
    private static final float KNEE = 0.5f;

    private static final float FULL_SCALE = 32768f;

    /** long enough that a slider cannot click, short enough that it still feels immediate */
    private static final int RAMP_MILLIS = 20;

    /**
     * The most this will ever amplify by. Very quiet material - ambient, field recordings, the
     * quietest classical - comes back from the server at +20 dB and more, and the pre-amp can
     * add another ten on top. Past about this much the knee stops being headroom and becomes
     * saturation, so the gain is capped instead and the track simply stays a little quiet.
     */
    private static final float MAX_GAIN_DB = 15f;

    /** what the server measured for the track being played, null when nobody measured it */
    private volatile Float gainDb;

    private volatile float preAmpDb;
    private volatile float preAmpNoTagDb;
    private volatile boolean enabled;

    private volatile float targetGain = 1f;

    // the playback thread owns these
    private float currentGain = 1f;
    private float rampingTo = 1f;
    private int rampSamples;
    private int rampLength;

    /**
     * Hands over the loudness of the track that is about to play. Null means the server has no
     * figure for it, which is a different case from a figure of zero and picks the other
     * pre-amp.
     */
    public void setGainDb(Float gainDb) {
        this.gainDb = gainDb;
        recalculateLinearGain();
    }

    public void setPreAmpDb(float preAmpDb, float preAmpNoTagDb) {
        this.preAmpDb = preAmpDb;
        this.preAmpNoTagDb = preAmpNoTagDb;
        recalculateLinearGain();
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        recalculateLinearGain();
    }

    // called from the playback thread at every track and from the main thread when a
    // preference moves, and it reads three fields before writing a fourth
    private synchronized void recalculateLinearGain() {
        if (!enabled) {
            targetGain = 1f;
            return;
        }

        Float gain = gainDb;
        float total = gain != null ? gain + preAmpDb : preAmpNoTagDb;

        targetGain = (float) Math.pow(10, Math.min(total, MAX_GAIN_DB) / 20.0);
    }

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat inputAudioFormat)
            throws UnhandledAudioFormatException {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioFormat.NOT_SET;
        }

        rampLength = Math.max(1, inputAudioFormat.sampleRate
                * inputAudioFormat.channelCount * RAMP_MILLIS / 1000);

        return inputAudioFormat;
    }

    /**
     * Called between two tracks, and on a seek. Nothing of the old stream is left in the pipe at
     * this point, so the new gain can simply take effect: no ramp, and no sample of the new
     * track plays at the old track's level.
     */
    @Override
    protected void onFlush() {
        float target = targetGain;

        currentGain = target;
        rampingTo = target;
        rampSamples = 0;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int remaining = inputBuffer.remaining();
        if (remaining == 0) return;

        ByteBuffer outputBuffer = replaceOutputBuffer(remaining);

        float target = targetGain;
        if (target != rampingTo) {
            // a slider moved mid-track, so walk to the new value instead of jumping to it
            rampingTo = target;
            rampSamples = rampLength;
        }

        if (currentGain == target && target == 1f) {
            outputBuffer.put(inputBuffer);
            outputBuffer.flip();
            return;
        }

        boolean limit = currentGain > 1f || target > 1f;
        float gain = currentGain;
        int ramp = rampSamples;

        while (inputBuffer.remaining() >= 2) {
            if (ramp > 0) {
                gain += (target - gain) / ramp;
                ramp--;
            } else {
                gain = target;
            }

            float value = inputBuffer.getShort() * gain;

            if (limit) {
                value = softKnee(value / FULL_SCALE) * FULL_SCALE;
            }

            int sample = Math.round(value);

            // the knee cannot reach full scale, but rounding and attenuation still can
            if (sample > Short.MAX_VALUE) {
                sample = Short.MAX_VALUE;
            } else if (sample < Short.MIN_VALUE) {
                sample = Short.MIN_VALUE;
            }

            outputBuffer.putShort((short) sample);
        }

        // a byte that is not a whole sample must still be taken: a pass that consumes nothing
        // and produces nothing leaves the sink handing back the same buffer for ever
        while (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer.get());
        }

        currentGain = gain;
        rampSamples = ramp;

        outputBuffer.flip();
    }

    /**
     * The limiter the ReplayGain standard describes and GStreamer implements: straight through
     * below the knee, and a tanh bend above it that approaches full scale without touching it.
     * The slope is exactly one where the bend begins, so the join itself is inaudible.
     */
    private static float softKnee(float value) {
        if (value > KNEE) {
            return (float) Math.tanh((value - KNEE) / KNEE) * KNEE + KNEE;
        }

        if (value < -KNEE) {
            return (float) Math.tanh((value + KNEE) / KNEE) * KNEE - KNEE;
        }

        return value;
    }
}
