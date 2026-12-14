package app.salt.asr;

import android.content.Context;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class Transcriber {
    private enum State { UNLOADED, LOADING, LOADED, PREWARMED, RELEASING }

    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1);
    private static LiteRecognizer recognizer;
    private static volatile ModelFiles.Engine recording;
    private static volatile ModelFiles.Engine activeEngine;
    private static BooleanSupplier activeObsolete;
    private static ScheduledFuture<?> idleRelease;
    private static volatile State state = State.UNLOADED;
    private static volatile String lastRelease;
    // Session boundaries, unlike previews, are counted once per microphone opening.
    private static int sessions;
    private static boolean continuous;
    private static PowerManager power;

    static {
        WORKER.setRemoveOnCancelPolicy(true);
    }

    static void submit(Runnable job) {
        WORKER.execute(job);
    }

    static void selectionChanged(Context context) {
        WORKER.execute(() -> {
            if (sessions == 0) releaseIfChanged(context);
        });
    }

    private static void releaseIfChanged(Context context) {
        if (recognizer != null && !recognizer.engine.equals(ModelFiles.selected(context).engine(isPrewarmed()))) {
            release("切换模型或计算设备");
        }
    }

    static void beforeRemoval(ModelFiles.Model model) throws IOException {
        if (recording != null && recording.model() == model) throw new IOException("请先结束听写");
        if (recognizer != null && recognizer.engine.model() == model) release("移除模型");
    }

    static void begin(Context context) {
        ModelFiles.Selection selected = ModelFiles.selected(context);
        WORKER.execute(() -> {
            // A prewarm queued before this recording can still be loading when begin() is called.
            if (sessions == 0) recording = selected.engine(isPrewarmed());
            power = context.getSystemService(PowerManager.class);
            if (idleRelease != null) {
                continuous = true;
                cancelRelease();
            }
            sessions++;
        });
    }

    static void end(Context context) {
        WORKER.execute(() -> {
            if (--sessions != 0) return;
            recording = null;
            releaseIfChanged(context);
            if (state == State.LOADED) scheduleRelease();
        });
    }

    static void trim(String reason) {
        WORKER.execute(() -> {
            if (sessions == 0 && state == State.LOADED) release(reason);
        });
    }

    static boolean isPrewarmed() {
        return state == State.PREWARMED;
    }

    static boolean isLoading() {
        return state == State.LOADING;
    }

    // Read the worker's state directly: a queued query would miss an in-progress load.
    static String status(Context context) {
        String current = switch (state) {
            case UNLOADED -> ModelFiles.ready(context) ? "模型未加载" : "未安装离线模型";
            case LOADING -> "正在加载模型";
            case LOADED -> "模型已加载";
            case PREWARMED -> "模型已加载（已预热）";
            case RELEASING -> "正在释放模型";
        };
        ModelFiles.Engine selected = activeEngine;
        if (selected == null) selected = ModelFiles.selected(context).engine(false);
        current = describe(selected, current);
        String reason = lastRelease;
        return reason == null ? current : current + "\n上次释放：" + reason;
    }

    private static String describe(ModelFiles.Engine engine, String message) {
        return engine.model().size + " · " + engine.backend() + " · " + message;
    }

    static String commandStatus(Context context, boolean prewarm) {
        ModelFiles.Engine active = activeEngine;
        if (!prewarm) {
            if (active == null) return "模型未加载";
            return describe(active, isLoading() ? "加载后释放" : "正在释放");
        }
        ModelFiles.Engine target = ModelFiles.selected(context).engine(true);
        if (!target.model().ready(context)) return "未安装离线模型";
        if (busyWithOtherEngine(target)) return "请先结束听写";
        return describe(target, isPrewarmed() && target.equals(active) ? "已预热" : "正在预热");
    }

    private static boolean busyWithOtherEngine(ModelFiles.Engine target) {
        ModelFiles.Engine current = recording;
        return current != null && !current.equals(target);
    }

    // Model commands run on the decode worker, so a release cannot race an active stream.
    static String prewarm(Context context) throws IOException {
        ModelFiles.Engine target = ModelFiles.selected(context).engine(true);
        if (busyWithOtherEngine(target)) throw new IOException("请先结束听写");
        load(context, target);
        cancelRelease();
        state = State.PREWARMED;
        return target.backend();
    }

    static void prepare(Context context) {
        if (isPrewarmed()) return;
        try {
            load(context, recording);
        } catch (IOException e) {
            // The final decode will retry and report a persistent load failure.
            Log.w("SaltAsr", "Could not prepare recognizer during capture", e);
        }
    }

    static int windowSamples() {
        return recording.model().windowSamples;
    }

    // The worker cannot close the native handle until it clears activeObsolete under this lock.
    static synchronized void cancelObsolete() {
        if (activeObsolete != null && activeObsolete.getAsBoolean()) recognizer.cancel();
    }

    static String decode(Context context, float[] audio, DictationPrefs.Options options,
                         BooleanSupplier obsolete) throws IOException {
        if (obsolete.getAsBoolean()) return "";
        load(context, recording);
        synchronized (Transcriber.class) {
            if (obsolete.getAsBoolean()) return "";
            recognizer.start();
            activeObsolete = obsolete;
        }
        try {
            String text = recognizer.decode(audio, options);
            return obsolete.getAsBoolean() ? "" : text;
        } finally {
            synchronized (Transcriber.class) {
                activeObsolete = null;
            }
        }
    }

    private static void load(Context context, ModelFiles.Engine target) throws IOException {
        if (recognizer != null && recognizer.engine.equals(target)) return;
        if (!target.model().ready(context)) throw new IOException("请先在设置中安装离线模型。");
        if (recognizer != null) release("切换模型或计算设备");
        activeEngine = target;
        state = State.LOADING;
        try {
            recognizer = new LiteRecognizer(context, target);
            state = State.LOADED;
        } catch (LinkageError e) {
            throw new IOException("无法启动 LiteRT-LM，请检查安装包和系统版本。", e);
        } finally {
            if (recognizer == null) {
                activeEngine = null;
                state = State.UNLOADED;
            }
        }
    }

    static void release(String reason) {
        cancelRelease();
        continuous = false;
        if (recognizer != null) {
            state = State.RELEASING;
            recognizer.close();
            recognizer = null;
            activeEngine = null;
            lastRelease = reason;
            state = State.UNLOADED;
        }
    }

    private static void cancelRelease() {
        if (idleRelease != null) idleRelease.cancel(false);
        idleRelease = null;
    }

    private static void scheduleRelease() {
        if (!power.isInteractive()) {
            release("熄屏");
            return;
        }
        int seconds = power.isPowerSaveMode() ? 30 : continuous ? 180 : 60;
        idleRelease = WORKER.schedule(() -> release("空闲 " + seconds + " 秒"), seconds, TimeUnit.SECONDS);
    }
}
