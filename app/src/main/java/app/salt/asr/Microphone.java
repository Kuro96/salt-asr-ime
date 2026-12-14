package app.salt.asr;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.function.BooleanSupplier;

import static app.salt.asr.DictationSession.LIMIT_SECONDS;
import static app.salt.asr.DictationSession.SAMPLE_RATE;
import static app.salt.asr.DictationSession.WINDOW;

/** Owned by one recording on the serial microphone thread, including route changes. */
final class Microphone implements AutoCloseable {
    private static final int CONNECT_MS = 4000;
    private static final int FALLBACK_MS = 1000;
    private static final int CHANNEL = AudioFormat.CHANNEL_IN_MONO;
    private static final int PCM = AudioFormat.ENCODING_PCM_16BIT;

    enum Source { PHONE, HEADSET, EXTERNAL, UNKNOWN }
    record Input(Source source, boolean fallback) {}

    private final Context context;
    private final AudioManager audio;
    private AudioRecord recorder;
    private boolean requested;
    private boolean changedMode;
    private int inputId;

    Microphone(Context context) {
        this.context = context;
        audio = context.getSystemService(AudioManager.class);
    }

    Input open(boolean preferBluetooth, BooleanSupplier stopped, Runnable connecting) throws IOException {
        boolean fallback = false;
        if (preferBluetooth) {
            try {
                AudioDeviceInfo headset = headset();
                if (headset != null) {
                    connecting.run();
                    if (connect(headset, stopped)) return new Input(Source.HEADSET, false);
                    fallback = true;
                } else {
                    // A playback-only connection is not a microphone.
                    fallback = device(AudioManager.GET_DEVICES_OUTPUTS, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) != null;
                }
            } catch (IOException | IllegalArgumentException | IllegalStateException | SecurityException e) {
                Log.w("SaltAsr", "Bluetooth microphone unavailable", e);
                fallback = true;
            }
            close();
        }
        if (stopped.getAsBoolean()) return null;
        start(MediaRecorder.AudioSource.VOICE_RECOGNITION, fallback ? AudioDeviceInfo.TYPE_BUILTIN_MIC : 0);
        // Releasing a Bluetooth route is asynchronous too. Discard the
        // transition audio in both directions before starting detection.
        AudioDeviceInfo actual = fallback
                ? awaitInput(null, SystemClock.elapsedRealtime() + FALLBACK_MS, stopped)
                : recorder.getRoutedDevice();
        if (actual == null) {
            if (stopped.getAsBoolean()) return null;
            if (fallback) throw new IOException("无法切换到手机麦克风，请重试");
            return new Input(Source.UNKNOWN, false);
        }
        if (preferBluetooth) inputId = actual.getId();
        Source source = bluetooth(actual) ? Source.HEADSET
                : actual.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC ? Source.PHONE : Source.EXTERNAL;
        return new Input(source, fallback);
    }

    private static boolean bluetooth(AudioDeviceInfo device) {
        return device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || Build.VERSION.SDK_INT >= 31 && device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET;
    }

    private AudioDeviceInfo device(int direction, int type) {
        for (AudioDeviceInfo device : audio.getDevices(direction)) {
            if (device.getType() == type) return device;
        }
        return null;
    }

    private AudioDeviceInfo headset() {
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo current = audio.getCommunicationDevice();
            if (current != null && bluetooth(current)) return current;
            for (AudioDeviceInfo candidate : audio.getAvailableCommunicationDevices()) {
                if (bluetooth(candidate)) return candidate;
            }
            return null;
        }
        return audio.isBluetoothScoAvailableOffCall()
                ? device(AudioManager.GET_DEVICES_OUTPUTS, AudioDeviceInfo.TYPE_BLUETOOTH_SCO) : null;
    }

    private boolean connect(AudioDeviceInfo headset, BooleanSupplier stopped) throws IOException {
        if (stopped.getAsBoolean() || audio.getMode() != AudioManager.MODE_NORMAL) return false;
        long deadline = SystemClock.elapsedRealtime() + CONNECT_MS;
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        changedMode = true;
        if (Build.VERSION.SDK_INT >= 31) {
            if (!audio.setCommunicationDevice(headset)) return false;
        } else {
            audio.startBluetoothSco();
        }
        requested = true;
        // Starting SCO recording before the media route is suspended can
        // fail immediately. Share the deadline with the input check below.
        while (!communicationReady(headset)) {
            if (stopped.getAsBoolean() || SystemClock.elapsedRealtime() >= deadline) return false;
            SystemClock.sleep(40);
        }
        if (stopped.getAsBoolean() || SystemClock.elapsedRealtime() >= deadline) return false;
        start(MediaRecorder.AudioSource.VOICE_COMMUNICATION, headset.getType());
        AudioDeviceInfo actual = awaitInput(headset, deadline, stopped);
        if (actual == null) return false;
        inputId = actual.getId();
        return true;
    }

    private boolean communicationReady(AudioDeviceInfo headset) {
        if (Build.VERSION.SDK_INT >= 31) return headset.equals(audio.getCommunicationDevice());
        Intent state = context.registerReceiver(null, new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED));
        return state != null && state.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                == AudioManager.SCO_AUDIO_STATE_CONNECTED;
    }

    private AudioDeviceInfo awaitInput(AudioDeviceInfo headset, long deadline, BooleanSupplier stopped) {
        short[] pending = new short[WINDOW * 4];
        int drained = 0;
        while (!stopped.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) {
            int count = recorder.read(pending, 0, pending.length, AudioRecord.READ_NON_BLOCKING);
            if (count < 0) return null;
            AudioDeviceInfo actual = recorder.getRoutedDevice();
            if (actual == null || bluetooth(actual) != (headset != null)) {
                drained = 0;
            } else if (drained == actual.getId() && count > 0) {
                // This input has delivered fresh PCM since its queue was drained.
                return actual;
            } else if (count < pending.length && (headset == null || communicationReady(headset))) {
                drained = actual.getId();
            }
            if (count < pending.length) SystemClock.sleep(20);
        }
        return null;
    }

    private void start(int source, int preferredType) throws IOException {
        int minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, PCM);
        if (minimum <= 0) throw new IOException("当前设备无法以 16 kHz 录音。");
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw new IOException("未授权麦克风");
        }
        recorder = new AudioRecord(source, SAMPLE_RATE, CHANNEL, PCM,
                Math.max(minimum, LIMIT_SECONDS * SAMPLE_RATE * Short.BYTES));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            throw new IOException("无法打开麦克风，请检查是否被其他应用占用。");
        }
        if (preferredType != 0) {
            AudioDeviceInfo preferred = device(AudioManager.GET_DEVICES_INPUTS, preferredType);
            if (preferred != null) recorder.setPreferredDevice(preferred);
        }
        recorder.startRecording();
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            throw new IOException("麦克风未开始录音，请重试。");
        }
    }

    /** Zero ends the current utterance before audio from a new input is used. */
    int read(short[] pcm) throws IOException {
        int size = recorder.read(pcm, 0, pcm.length, AudioRecord.READ_BLOCKING);
        if (size == AudioRecord.ERROR_DEAD_OBJECT && inputId != 0) return 0;
        if (size <= 0) throw new IOException("麦克风读取中断，请重试。");
        if (inputId != 0) {
            AudioDeviceInfo actual = recorder.getRoutedDevice();
            if (actual == null || actual.getId() != inputId) return 0;
        }
        return size;
    }

    @Override public void close() {
        if (recorder != null) {
            recorder.release();
            recorder = null;
        }
        if (requested) {
            requested = false;
            try {
                if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
                else audio.stopBluetoothSco();
            } catch (IllegalStateException | SecurityException e) {
                Log.w("SaltAsr", "Could not clear the Bluetooth audio request", e);
            }
        }
        if (changedMode) {
            changedMode = false;
            try {
                audio.setMode(AudioManager.MODE_NORMAL);
            } catch (IllegalStateException | SecurityException e) {
                Log.w("SaltAsr", "Could not release communication mode", e);
            }
        }
    }
}
