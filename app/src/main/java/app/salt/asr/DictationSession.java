package app.salt.asr;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import ai.onnxruntime.OrtException;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;

final class DictationSession {
    static final int SAMPLE_RATE = 16000;
    static final int LIMIT_SECONDS = 25;
    static final int WINDOW = 512;
    static final float SOUND_FRACTION = 0.004f;
    private static final int MIN_SPEECH = SAMPLE_RATE * 18 / 100;
    private static final int MIN_SILENCE = SAMPLE_RATE * 12 / 10;
    private static final int PADDING = SAMPLE_RATE / 5;
    // Include the partial frame left when the silence threshold falls between windows.
    private static final int EARLY_TAIL = PADDING + Math.floorMod(-MIN_SILENCE, WINDOW);
    private static final int FIRST_PREVIEW = SAMPLE_RATE / 2;
    private static final int PREVIEW_INTERVAL = SAMPLE_RATE * 3;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService MICROPHONE = Executors.newSingleThreadExecutor();
    private static final ExecutorService DETECTOR = Executors.newSingleThreadExecutor();
    private static final float[] END = new float[0];

    interface Listener {
        void starting();
        void connectingHeadset();
        void listening(Microphone.Input input);
        void level(int elapsedDeciseconds, int level);
        void preview(DictationPrefs.Output output);
        void recognizing(boolean inputChanged);
        void result(DictationPrefs.Output output);
        void failed(String message);
    }

    private final Context context;
    private final Listener listener;
    private Recording current;

    private static final class Recording {
        volatile DictationPrefs.Options options;
        volatile boolean stop;
        volatile boolean cancelled;
        boolean inputChanged;
        volatile boolean previewBusy;
        volatile int confirmed;
        volatile int finalFrames;
        final SpeechWindow window = new SpeechWindow();
        final ModelFiles.Selection selection;
        final int previewInterval;
        int first;
        final LinkedBlockingQueue<float[]> frames = new LinkedBlockingQueue<>();

        Recording(DictationPrefs.Options options, ModelFiles.Selection selection) {
            this.options = options;
            this.selection = selection;
            previewInterval = selection.model().runtime == ModelFiles.Runtime.TINYASR ? 8 * WINDOW : PREVIEW_INTERVAL;
        }
    }

    DictationSession(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    ModelFiles.Selection selection() {
        return current == null ? ModelFiles.selected(context) : current.selection;
    }

    void start(DictationPrefs.Options options) {
        if (current != null) return;
        ModelFiles.Selection selected = selection();
        if (!selected.pack().ready(context)) {
            listener.failed("未安装离线模型");
            return;
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.failed("未授权麦克风");
            return;
        }
        Recording recording = new Recording(options, selected);
        current = recording;
        Transcriber.begin(context, selected);
        listener.starting();
        MICROPHONE.execute(() -> capture(recording));
    }

    void language(DictationPrefs.Language language) {
        if (current == null || current.stop) return;
        current.options = current.options.withLanguage(language);
        Transcriber.cancelObsolete();
    }

    void stop() {
        if (current == null || current.stop) return;
        current.stop = true;
        listener.recognizing(false);
    }

    void cancel() {
        if (current == null) return;
        current.cancelled = true;
        Transcriber.cancelObsolete();
        current = null;
        Transcriber.end(context);
    }

    private void capture(Recording recording) {
        if (recording.cancelled) return;
        try {
            readMicrophone(recording);
        } catch (IOException | SecurityException | IllegalArgumentException | IllegalStateException | LinkageError e) {
            recording.cancelled = true;
            Log.w("SaltAsr", "Could not capture speech", e);
            fail(recording, e instanceof IOException ? e.getMessage() : "无法录音，请检查麦克风权限和占用");
        } finally {
            recording.stop = true;
            MAIN.post(() -> {
                if (current == recording && !recording.cancelled) listener.recognizing(recording.inputChanged);
            });
            recording.frames.add(END);
        }
    }

    private void readMicrophone(Recording recording) throws IOException {
        try (Microphone microphone = new Microphone(context)) {
            Microphone.Input input = microphone.open(recording.options.bluetoothMic(),
                    () -> recording.cancelled || recording.stop, () -> MAIN.post(() -> {
                        if (current == recording && !recording.stop) listener.connectingHeadset();
                    }));
            if (recording.cancelled) return;
            if (input == null) throw new IOException("未检测到语音");
            MAIN.post(() -> {
                if (current == recording && !recording.stop) listener.listening(input);
            });
            DETECTOR.execute(() -> detect(recording));
            // Only read, meter and hand off PCM here. Native inference must never
            // delay draining AudioRecord. The full queue is bounded by LIMIT_SECONDS.
            short[] pcm = new short[WINDOW];
            int total = 0;
            int previousTime = -1;
            boolean hasSignal = false;
            while (!recording.stop && !recording.cancelled && total + WINDOW <= LIMIT_SECONDS * SAMPLE_RATE) {
                int size = microphone.read(pcm);
                if (size == 0) {
                    recording.inputChanged = true;
                    break;
                }
                float[] samples = new float[size];
                float energy = 0;
                for (int i = 0; i < size; i++) {
                    float sample = pcm[i] / 32768f;
                    samples[i] = sample;
                    energy += sample * sample;
                }
                // Some devices supply digital silence while the microphone starts.
                // After the first signal, silence is part of the utterance and VAD timing.
                hasSignal |= energy > 0;
                if (hasSignal) recording.frames.add(samples);
                total += size;
                int elapsed = total * 10 / SAMPLE_RATE;
                if (elapsed == previousTime) continue;
                int level = Math.min(100, (int) (Math.sqrt(energy / size) * 450));
                previousTime = elapsed;
                MAIN.post(() -> {
                    if (current == recording) listener.level(elapsed, level);
                });
            }
        }
    }

    private void detect(Recording recording) {
        if (recording.cancelled) return;
        try {
            float[] speech = collect(recording);
            if (recording.cancelled) return;
            if (speech.length == 0) {
                fail(recording, recording.inputChanged ? "麦克风已切换，请重试" : "未检测到语音");
                return;
            }
            recording.finalFrames = speech.length;
            Transcriber.cancelObsolete();
            Transcriber.submit(() -> recognize(recording, speech));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(recording, "听写中断，请重试");
        } catch (IOException | OrtException | IllegalStateException | IllegalArgumentException | LinkageError e) {
            Log.e("SaltAsr", "Speech detection failed", e);
            fail(recording, "无法检测语音，请重试");
        } finally {
            recording.stop = true;
        }
    }

    private float[] collect(Recording recording) throws InterruptedException, IOException, OrtException {
        try (SileroVad vad = new SileroVad(context);
             SpeakerFilter speaker = recording.options.firstSpeaker() ? new SpeakerFilter(context) : null) {
            return detectSpeech(recording, vad, speaker);
        }
    }

    static float frameEnergy(float[] audio, int offset) {
        float energy = 0;
        for (int i = offset; i < offset + WINDOW; i++) energy += audio[i] * audio[i];
        return energy;
    }

    private float[] detectSpeech(Recording recording, SileroVad vad, SpeakerFilter speaker)
            throws InterruptedException, IOException, OrtException {
        float[] audio = new float[LIMIT_SECONDS * SAMPLE_RATE];
        float[] scores = new float[audio.length / WINDOW];
        int received = 0;
        int scored = 0;
        int ready = 0;
        boolean ended = false;
        int onset = -1;
        int quiet = -1;
        boolean speaking = false;
        int stopAt = -1;
        int pauseDetected = -1;
        int lastSound = 0;
        int lastPreview = 0;
        int processed = 0;
        float peak = 0;
        boolean prepared = false;
        int nextPreview = 0;
        while (!recording.cancelled) {
            if (processed == ready) {
                if (ended) break;
                float[] samples = recording.frames.take();
                ended = samples == END;
                if (!ended) {
                    System.arraycopy(samples, 0, audio, received, samples.length);
                    received += samples.length;
                    // A short microphone read can span two packets.
                    if (received - scored < WINDOW) continue;
                    float[] frame = samples.length == WINDOW && scored + WINDOW == received
                            ? samples : Arrays.copyOfRange(audio, scored, scored + WINDOW);
                    scores[scored / WINDOW] = vad.compute(frame);
                    scored += WINDOW;
                }
                ready = scored;
                if (speaker != null) {
                    int deadline = Integer.MAX_VALUE;
                    if (recording.options.autoStop()) {
                        if (stopAt >= 0) deadline = stopAt;
                        else if (quiet >= 0) deadline = quiet + MIN_SILENCE;
                    }
                    ready = speaker.ready(audio, scores, processed, scored, ended, deadline);
                }
                if (processed == ready) continue;
            }
            // Run the original endpoint clock on accepted audio, including masked silence.
            int total = processed + WINDOW;
            float energy = frameEnergy(audio, processed);
            peak = Math.max(energy, peak * 0.986f);
            if (energy > peak * SOUND_FRACTION) {
                lastSound = processed + WINDOW;
                recording.window.markSound(processed);
            }
            float probability = scores[processed / WINDOW];
            processed += WINDOW;
            // Use Silero's separate onset and silence thresholds. The same prospective
            // endpoint drives both early decoding and the later stop decision.
            if (probability > 0.5f) {
                quiet = -1;
                if (onset < 0) onset = processed;
                if (processed - onset >= MIN_SPEECH) speaking = true;
            } else if (!speaking) {
                onset = -1;
            } else if (probability <= 0.35f && quiet < 0) {
                quiet = processed;
            }
            if (speaking && quiet >= 0 && processed - quiet >= MIN_SILENCE && probability <= 0.35f) {
                // A borderline speech score can delay confirmation. Preserve that extra audio.
                recording.confirmed = processed - MIN_SILENCE + PADDING;
                speaking = false;
                onset = quiet = -1;
                // If a voice is starting again, give Silero time to confirm it.
                boolean resuming = total - lastSound < SAMPLE_RATE / 8;
                pauseDetected = total;
                stopAt = total + (resuming || recording.window.unfinished() ? SAMPLE_RATE / 3 : 0);
            }
            if (speaking) stopAt = -1;
            // A louder onset after a pause can precede the VAD's speech flag.
            // Bound the grace period so intermittent noise cannot keep the mic open.
            if (stopAt > 0 && energy > peak * 0.05f) {
                stopAt = Math.min(pauseDetected + SAMPLE_RATE, total + SAMPLE_RATE / 3);
            }
            // A new onset needs MIN_SPEECH to become confirmed speech. Don't
            // stop in the middle of that decision, even for a quiet speaker.
            if (stopAt >= 0 && total >= stopAt && onset < 0 && recording.options.autoStop()) {
                recording.stop = true;
                break;
            }
            if (!prepared && speaking) {
                prepared = true;
                if (speaker != null) speaker.start(onset, processed);
                recording.first = Math.max(0, total - SAMPLE_RATE * 2);
                lastPreview = recording.first;
                nextPreview = total + FIRST_PREVIEW;
                recording.previewBusy = true;
                Transcriber.submit(() -> {
                    try {
                        if (!recording.cancelled) Transcriber.prepare(context, recording.options);
                    } finally {
                        recording.previewBusy = false;
                    }
                });
            }
            if (recording.stop || !prepared || recording.previewBusy) continue;
            int until;
            if (recording.confirmed > lastPreview) {
                until = recording.confirmed;
            } else if (speaking && quiet >= 0) {
                if (processed - quiet < EARLY_TAIL || quiet + EARLY_TAIL <= lastPreview) continue;
                until = quiet + EARLY_TAIL;
            } else if (speaking && total >= nextPreview && total - lastSound < SAMPLE_RATE / 8) {
                until = processed;
            } else continue;
            lastPreview = until;
            nextPreview = until + recording.previewInterval;
            recording.previewBusy = true;
            DictationPrefs.Options options = recording.options;
            // The detector only appends beyond 'until'. The worker reads up to this snapshot.
            Transcriber.submit(() -> preview(recording, audio, until, options));
        }
        if (recording.cancelled) return new float[0];
        int end = speaker == null ? received : speaker.finalLength(received, scored);
        return Arrays.copyOf(audio, speaking ? end : recording.confirmed);
    }

    private String decode(Recording recording, float[] audio, int until,
                          DictationPrefs.Options options, boolean finalPass) throws IOException {
        if (recording.cancelled || options != recording.options || !finalPass && recording.stop) return "";
        SpeechWindow window = recording.window;
        ModelFiles.Model model = Transcriber.recordingModel();
        if (model.runtime == ModelFiles.Runtime.TINYASR) {
            // TinyASR keeps the decoder state and commits its own sentence boundaries.
            // Always finish the stream, even when the preview consumed the last frame.
            String text = Transcriber.decode(context, audio, recording.first, until, options,
                    () -> recording.cancelled || options != recording.options, finalPass);
            if (!finalPass) window.streamingPreview(text);
            return text;
        }
        int span = model.windowSamples;
        int from = window.start(options, recording.first, recording.confirmed, until, span);
        int first = window.firstFrame();
        // An in-flight preview may already cover the final speech, or provide the
        // prefix needed to decode just the tail. Cancel only work we would discard.
        BooleanSupplier obsolete = () -> recording.cancelled || options != recording.options
                || !finalPass && recording.finalFrames > until
                && !SpeechWindow.canExtend(first, until);
        String reuse = window.reuse(audio, until);
        if (!reuse.isEmpty()) return reuse;
        // Allow one extra step to recover a delayed preview or retry a missed
        // seam. Longer backlogs are handled by the final native decode.
        if (!finalPass && until - from > span + PREVIEW_INTERVAL && until != recording.confirmed) return "";
        String words = Transcriber.decode(context, audio, from, until, options, obsolete, finalPass);
        if (obsolete.getAsBoolean()) return "";
        String text = window.merge(from, until, words);
        if (text.isEmpty() && from > first && (finalPass || until == recording.confirmed)
                && !obsolete.getAsBoolean()) {
            from = first;
            words = Transcriber.decode(context, audio, from, until, options, obsolete, finalPass);
            text = window.merge(from, until, words);
        }
        if (text.isEmpty() && finalPass && from != recording.first && !obsolete.getAsBoolean()) {
            // A silent tail or uncertain seam must never discard a whole dictation.
            return Transcriber.decode(context, audio, recording.first, until, options, obsolete, true);
        }
        return text;
    }

    private void preview(Recording recording, float[] audio, int until,
                         DictationPrefs.Options options) {
        try {
            String text = decode(recording, audio, until, options, false);
            if (text.trim().isEmpty()) return;
            DictationPrefs.Output output = options.format(text);
            MAIN.post(() -> {
                if (current == recording && !recording.stop && recording.options == options) listener.preview(output);
            });
        } catch (IOException | IllegalArgumentException | IllegalStateException | LinkageError e) {
            // An incomplete utterance can fail independently of the full decode.
            Log.w("SaltAsr", "Preview unavailable; keeping full recording", e);
        } finally {
            recording.previewBusy = false;
        }
    }

    private void recognize(Recording recording, float[] speech) {
        if (recording.cancelled) return;
        try {
            String text = decode(recording, speech, speech.length, recording.options, true);
            if (text.trim().isEmpty()) {
                fail(recording, "未识别到文字");
                return;
            }
            DictationPrefs.Output output = recording.options.format(text);
            MAIN.post(() -> {
                if (current != recording) return;
                current = null;
                Transcriber.end(context);
                listener.result(output);
            });
        } catch (IOException | IllegalArgumentException | IllegalStateException | LinkageError e) {
            Log.e("SaltAsr", "Recognition failed", e);
            fail(recording, e instanceof IOException ? e.getMessage() : "识别中断，请重试。");
        }
    }

    private void fail(Recording recording, String message) {
        recording.cancelled = true;
        Transcriber.cancelObsolete();
        MAIN.post(() -> {
            if (current != recording) return;
            current = null;
            Transcriber.end(context);
            listener.failed(message);
        });
    }
}
