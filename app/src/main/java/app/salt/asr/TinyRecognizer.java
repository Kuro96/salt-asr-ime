package app.salt.asr;

import android.content.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class TinyRecognizer extends Recognizer {
    static { System.loadLibrary("salt_tinyasr"); }

    private final long model;
    private long stream;
    private int consumed;
    private DictationPrefs.Options owner;
    private volatile boolean cancelled;

    TinyRecognizer(Context context, ModelFiles.Engine engine) throws IOException {
        super(engine);
        model = open(engine.pack().file(context).getAbsolutePath());
        if (model == 0) throw new IOException("无法加载 " + engine.pack().title + "，请重新安装模型文件。");
    }

    @Override void start() { cancelled = false; }
    @Override void cancel() { cancelled = true; }

    @Override String decode(float[] audio, int from, int until, DictationPrefs.Options options,
                            boolean finish) throws IOException {
        // Each recording owns a fresh options snapshot. A trimmed final tail can end
        // before the last preview, in which case the stream must be replayed.
        if (options != owner || consumed > until) reset();
        if (stream == 0) {
            stream = begin(model, engine.pack().language.tag(), options.hotwords().getBytes(StandardCharsets.UTF_8));
            if (stream == 0) throw new IOException("无法启动 " + engine.pack().title + " 听写。");
            owner = options;
            consumed = from;
        }
        try {
            byte[] text;
            do {
                if (cancelled) return "";
                int count = Math.min(4096, until - consumed);
                text = push(stream, audio, consumed, count, finish && consumed + count == until);
                consumed += count;
            } while (consumed < until);
            return new String(text, StandardCharsets.UTF_8);
        } finally {
            if (finish || cancelled) reset();
        }
    }

    @Override void reset() {
        if (stream != 0) end(stream);
        stream = 0;
        consumed = 0;
        owner = null;
    }

    @Override public void close() {
        reset();
        close(model);
    }

    private static native long open(String path);
    private static native long begin(long model, String language, byte[] words);
    private static native byte[] push(long stream, float[] audio, int offset, int count, boolean finish);
    private static native void end(long stream);
    private static native void close(long model);
}
