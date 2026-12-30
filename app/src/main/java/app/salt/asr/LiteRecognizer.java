package app.salt.asr;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

final class LiteRecognizer extends Recognizer {
    static { System.loadLibrary("salt_litert"); }

    private final long handle;

    LiteRecognizer(Context context, ModelFiles.Engine engine) throws IOException {
        super(engine);
        ModelFiles.Pack file = engine.pack();
        // XNNPACK and OpenCL use distinct filenames. The large model's CPU
        // audio encoder can reuse the same cached weights on both backends.
        File cache = file.cache(context);
        Files.createDirectories(cache.toPath());
        handle = open(utf8(file.file(context).getPath()), utf8(cache.getPath()),
                engine.model() == ModelFiles.Model.LARGE, engine.gpu());
    }

    @Override void start() { setCancelled(handle, false); }
    @Override void cancel() { setCancelled(handle, true); }

    @Override String decode(float[] audio, int from, int until, DictationPrefs.Options options,
                            boolean finish) throws IOException {
        byte[] text = recognize(handle, Arrays.copyOfRange(audio, from, until),
                utf8(options.hotwords()), utf8(options.language().modelName()));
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
