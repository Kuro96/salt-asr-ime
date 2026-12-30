package app.salt.asr;

import java.io.IOException;

/** Owned by the recognition worker. Only cancel may run on a second thread. */
abstract class Recognizer implements AutoCloseable {
    final ModelFiles.Engine engine;

    Recognizer(ModelFiles.Engine engine) { this.engine = engine; }

    abstract void start();
    abstract void cancel();
    abstract String decode(float[] audio, int from, int until, DictationPrefs.Options options,
                           boolean finish) throws IOException;
    void reset() {}
    @Override public abstract void close();
}
