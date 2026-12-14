package app.salt.asr;

import android.content.Context;
import android.content.res.AssetFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import static app.salt.asr.DictationSession.SOUND_FRACTION;
import static app.salt.asr.DictationSession.WINDOW;
import static app.salt.asr.DictationSession.frameEnergy;

/** One recording, one fixed reference. Runs on the speech detector thread. */
final class SpeakerFilter implements AutoCloseable {
    static { System.loadLibrary("salt_litert"); }

    private static final int REFERENCE = 32 * WINDOW;
    private static final int STEP = 10 * WINDOW;
    private static final int CHECK = 2 * STEP;
    private static final int PAUSE = 4 * WINDOW;
    private static final float MATCH = 0.26f;
    private static final float SHORT_MATCH = 0.20f;
    // Only the detector thread accesses this read-only view of the APK. Reuse
    // the mapping rather than waiting for GC to unmap it after each recording.
    private static ByteBuffer model;
    private final Context context;
    private OrtSession session;
    private int first = -1;
    private int lastVoice;
    private float[] reference;
    private boolean checkingChange;
    private boolean other;

    SpeakerFilter(Context context) {
        this.context = context;
    }

    void start(int onset, int end) {
        // Silero's first positive frame can follow the first syllable.
        first = Math.max(0, onset - 5 * WINDOW);
        lastVoice = end;
    }

    // Return the immutable prefix length. Mask rejected samples AND their VAD
    // scores before they can affect previews, energy-based grace or stopping.
    int ready(float[] audio, float[] scores, int from, int end, boolean finish, int deadline)
            throws IOException, OrtException {
        if (first < 0 || end == from) return end;
        if (scores[end / WINDOW - 1] > 0.35f) lastVoice = end;
        boolean pause = end - lastVoice >= PAUSE;
        if (reference == null) {
            if (!finish && (end - first >= REFERENCE || pause && lastVoice - first >= CHECK)) {
                open();
                reference = embedding(audio, first, lastVoice);
            }
            return end;
        }

        int length = end - from;
        boolean more = !pause && !finish;
        boolean nearStop = from + STEP >= deadline;
        boolean wasOther = other;
        int commit = end;
        if (checkingChange) {
            // Keep the original PCM and VAD scores pending until the next
            // overlapping window can corroborate a change of speaker.
            if (more && length < CHECK + STEP) return from;
            other = confirmsChange(audio, from);
            checkingChange = false;
            if (more) commit = from + CHECK;
        } else if (more || lastVoice - from >= STEP) {
            boolean early = more && length < CHECK;
            // Only a previously confirmed change allows a shorter check.
            if (early && (!other || nearStop || length != STEP + PAUSE)) return from;
            boolean match = matches(audio, from, lastVoice);
            if (early && match) return from;
            if (!match && !other && lastVoice - from > STEP) {
                match = similarity(audio, from, from + STEP) >= SHORT_MATCH;
            }
            if (!match && !other && more) {
                checkingChange = true;
                return from;
            }
            // At a pause or manual stop there may only be one short syllable.
            // Don't discard it on the basis of a single weak match.
            other = !match && (other || confirmsChange(audio, from));
            if (more) commit = from + STEP;
        }
        // A return can start inside a window dominated by the other speaker.
        // Check its original tail before masking the step that would stop us.
        if (other && commit >= deadline && lastVoice - from > STEP) {
            other = similarity(audio, lastVoice - STEP, lastVoice) < MATCH;
        }
        if (other) {
            if (!wasOther) from = boundary(audio, from);
            Arrays.fill(audio, from, commit, 0);
            Arrays.fill(scores, from / WINDOW, commit / WINDOW, 0);
        }
        return commit;
    }

    private boolean matches(float[] audio, int from, int end) throws IOException, OrtException {
        return similarity(audio, from, end) >= (end - from < CHECK ? SHORT_MATCH : MATCH);
    }

    private boolean confirmsChange(float[] audio, int from) throws IOException, OrtException {
        if (lastVoice - from < CHECK) return false;
        // Silero can stay positive across a pause. The overlap must contain
        // sound of its own, not just the next word at the end of the window.
        int next = from + STEP;
        float peak = 0, overlap = 0;
        for (int i = from - STEP; i < from + CHECK; i += WINDOW) {
            float energy = frameEnergy(audio, i);
            if (i < next) peak = Math.max(peak, energy);
            else overlap += energy;
        }
        return overlap / (STEP / WINDOW) > peak * SOUND_FRACTION && !matches(audio, next, lastVoice);
    }

    // The first rejected step can start inside the last syllable. If there
    // is a distinct dip (10 dB on both sides), cut there instead of mid-word.
    private static int boundary(float[] audio, int from) {
        float before = 0, after = 0, minimum = Float.MAX_VALUE;
        int cut = from;
        for (int i = from - PAUSE; i < from + STEP; i += WINDOW) {
            float energy = frameEnergy(audio, i);
            if (i < from) {
                before = Math.max(before, energy);
            } else if (i < from + STEP - PAUSE && energy < minimum) {
                minimum = energy;
                cut = i;
                after = 0;
            } else {
                after = Math.max(after, energy);
            }
        }
        return minimum * 10 < Math.min(before, after) ? cut : from;
    }

    private void open() throws IOException, OrtException {
        if (model == null) {
            try (AssetFileDescriptor asset = context.getAssets().openFd("campplus.onnx");
                 FileInputStream input = asset.createInputStream()) {
                model = input.getChannel().map(FileChannel.MapMode.READ_ONLY,
                        asset.getStartOffset(), asset.getLength());
            }
        }
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = OrtEnvironment.getEnvironment().createSession(model, options);
        }
    }

    private float similarity(float[] audio, int from, int end) throws IOException, OrtException {
        float[] voice = embedding(audio, from, end);
        float dot = 0;
        for (int i = 0; i < voice.length; i++) dot += voice[i] * reference[i];
        return dot;
    }

    private float[] embedding(float[] audio, int from, int end) throws IOException, OrtException {
        float[] mel = features(audio, from, end - from);
        try (OnnxTensor tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),
                     FloatBuffer.wrap(mel), new long[]{1, mel.length / 80, 80});
             OrtSession.Result result = session.run(Collections.singletonMap("x", tensor))) {
            FloatBuffer values = ((OnnxTensor) result.get(0)).getFloatBuffer();
            float[] voice = new float[values.remaining()];
            values.get(voice);
            float norm = 0;
            for (float v : voice) norm += v * v;
            norm = (float) Math.sqrt(norm);
            if (!Float.isFinite(norm) || norm == 0) throw new IOException("无法提取声纹");
            for (int i = 0; i < voice.length; i++) voice[i] /= norm;
            return voice;
        }
    }

    private static native float[] features(float[] audio, int start, int samples) throws IOException;

    int finalLength(int received, int scored) {
        // A partial microphone read has no score. Keep it only with an accepted tail.
        return other ? scored : received;
    }

    @Override public void close() throws OrtException {
        if (session != null) session.close();
    }
}
