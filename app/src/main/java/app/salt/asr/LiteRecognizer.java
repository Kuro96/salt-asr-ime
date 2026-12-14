package app.salt.asr;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Created, used and closed on the recognition worker. Only cancel crosses threads. */
final class LiteRecognizer implements AutoCloseable {
    static { System.loadLibrary("salt_litert"); }

    final ModelFiles.Engine engine;
    private final long handle;

    LiteRecognizer(Context context, ModelFiles.Engine engine) throws IOException {
        this.engine = engine;
        ModelFiles.Model model = engine.model();
        // XNNPACK and OpenCL use distinct filenames. The large model's CPU
        // audio encoder can reuse the same cached weights on both backends.
        File cache = model.cache(context);
        Files.createDirectories(cache.toPath());
        handle = open(utf8(model.file(context).getPath()), utf8(cache.getPath()),
                model == ModelFiles.Model.LARGE, engine.gpu());
    }

    void start() { setCancelled(handle, false); }
    void cancel() { setCancelled(handle, true); }

    String decode(float[] audio, DictationPrefs.Options options) throws IOException {
        byte[] text = recognize(handle, audio, utf8(options.hotwords()), utf8(options.language()));
        return new String(text, StandardCharsets.UTF_8);
    }

    @Override public void close() { close(handle); }

    // JNI's modified UTF-8 does not round-trip supplementary characters.
    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static native long open(byte[] model, byte[] cache, boolean large, boolean gpu) throws IOException;
    private static native void setCancelled(long handle, boolean cancel);
    private static native byte[] recognize(long handle, float[] audio, byte[] words, byte[] language)
            throws IOException;
    private static native void close(long handle);
}
