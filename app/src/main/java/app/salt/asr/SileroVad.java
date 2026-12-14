package app.salt.asr;

import android.content.Context;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** Silero v4, 16 kHz branch. Each recording starts with zeroed recurrent state. */
final class SileroVad implements AutoCloseable {
    private final FloatBuffer samples = floats(DictationSession.WINDOW);
    private final FloatBuffer h = floats(128);
    private final FloatBuffer c = floats(128);
    private final Map<String, OnnxTensor> inputs = new HashMap<>();
    private final OrtSession session;

    private static FloatBuffer floats(int count) {
        return ByteBuffer.allocateDirect(count * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    SileroVad(Context context) throws IOException, OrtException {
        byte[] model;
        try (DataInputStream input = new DataInputStream(context.getAssets().open("silero_vad.onnx"))) {
            model = new byte[input.available()];
            input.readFully(model);
        }
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = env.createSession(model, options);
        }
        try {
            inputs.put("x", OnnxTensor.createTensor(env, samples, new long[]{1, samples.capacity()}));
            inputs.put("h", OnnxTensor.createTensor(env, h, new long[]{2, 1, 64}));
            inputs.put("c", OnnxTensor.createTensor(env, c, new long[]{2, 1, 64}));
        } catch (OrtException e) {
            close();
            throw e;
        }
    }

    float compute(float[] frame) throws OrtException {
        samples.rewind();
        samples.put(frame);
        try (OrtSession.Result result = session.run(inputs)) {
            h.rewind();
            c.rewind();
            h.put(((OnnxTensor) result.get(1)).getFloatBuffer());
            c.put(((OnnxTensor) result.get(2)).getFloatBuffer());
            return ((OnnxTensor) result.get(0)).getFloatBuffer().get(0);
        }
    }

    @Override public void close() throws OrtException {
        inputs.values().forEach(OnnxTensor::close);
        session.close();
    }
}
