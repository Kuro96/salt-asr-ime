package app.salt.asr;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.HttpsURLConnection;

final class ModelFiles {
    enum Model {
        SMALL("0.6B", "960 MB", 5, "qwen3_asr_0.6b_5s_i8.litertlm", 959627232L,
                "5028edc410addd0f9cf0b35a58a38aeb8bea4604",
                "d4444d51f0c08142f57e16097673150f3ea02900a00b29a58a41f6e7578db251"),
        LARGE("1.7B", "2.70 GB", 15, "Qwen3-ASR-1.7B-15s.litertlm", 2701459456L,
                "cb8ee0db6220e082b71cd685172de0b1a1e9ba1c",
                "a09247d57de44dfda5e2a8a570944733608c675d349284f819d674b1de25273f");

        final String size;
        final String label;
        final int windowSamples;
        final String filename;
        final long bytes;
        final String url;
        final String sha256;

        Model(String size, String storage, int seconds, String filename, long bytes, String revision, String sha256) {
            this.size = size;
            this.windowSamples = seconds * DictationSession.SAMPLE_RATE;
            this.label = "Qwen3-ASR " + size + "（" + storage + "）";
            this.filename = filename;
            this.bytes = bytes;
            this.url = "https://hf-mirror.com/litert-community/Qwen3-ASR-" + size
                    + "/resolve/" + revision + "/" + filename;
            this.sha256 = sha256;
        }

        File file(Context context) { return new File(context.getNoBackupFilesDir(), filename); }
        File partial(Context context) { return new File(context.getNoBackupFilesDir(), filename + ".part"); }
        File cache(Context context) { return new File(context.getCacheDir(), "litert-" + size); }

        boolean ready(Context context) {
            // Only verified downloads and imports are renamed to the final path.
            return file(context).length() == bytes;
        }
    }

    enum DeviceMode {
        AUTO("自动加载用 CPU，手动预热用 GPU"),
        CPU("始终用 CPU"),
        GPU("始终用 GPU");

        final String title;
        DeviceMode(String title) { this.title = title; }
    }

    record Selection(Model model, DeviceMode mode) {
        Engine engine(boolean prewarm) {
            return new Engine(model, mode == DeviceMode.GPU || mode == DeviceMode.AUTO && prewarm);
        }
    }

    record Engine(Model model, boolean gpu) {
        String backend() { return gpu ? "GPU" : "CPU"; }
    }

    private static final String MODEL = "litert_model";
    private static final String DEVICE = "litert_device";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean CANCEL = new AtomicBoolean();
    private static Status status = new Status(Operation.IDLE, 0, "");
    private static Runnable observer;

    enum Operation { IDLE, TRANSFER, REMOVAL }
    record Status(Operation operation, int percent, String message) {
        boolean busy() { return operation != Operation.IDLE; }
    }

    static Selection selected(Context context) {
        SharedPreferences prefs = DictationPrefs.get(context);
        Model model = Model.LARGE.size.equals(prefs.getString(MODEL, "")) ? Model.LARGE : Model.SMALL;
        DeviceMode fallback = prefs.getBoolean("litert_gpu", false) ? DeviceMode.GPU : DeviceMode.AUTO;
        return new Selection(model, DeviceMode.valueOf(prefs.getString(DEVICE, fallback.name())));
    }

    static void select(Context context, Selection selection) {
        if (!selected(context).equals(selection)) {
            DictationPrefs.get(context).edit().putString(MODEL, selection.model.size)
                    .putString(DEVICE, selection.mode.name()).remove("litert_gpu").apply();
            Transcriber.selectionChanged(context.getApplicationContext());
        }
        update(new Status(Operation.IDLE, 0, ""));
    }

    static boolean ready(Context context) { return selected(context).model.ready(context); }
    static Status status() { return status; }
    static void observe(Runnable listener) { observer = listener; }
    static void cancel() { CANCEL.set(true); }

    private static void update(Status value) {
        status = value;
        if (observer != null) observer.run();
    }

    static void install(Context context, Model model, Uri uri) {
        if (status.busy() || model.ready(context)) return;
        Context app = context.getApplicationContext();
        CANCEL.set(false);
        update(new Status(Operation.TRANSFER, 0, uri == null ? "正在连接下载源…" : "正在导入模型…"));
        IO.execute(() -> {
            try {
                transfer(app, model, uri);
                MAIN.post(() -> select(app, new Selection(model, selected(app).mode)));
                // 0.3.x stored a separate set of weights. Retire it after the first verified install.
                try {
                    deleteDirectory(new File(app.getNoBackupFilesDir(),
                            "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25"));
                } catch (IOException e) {
                    Log.w("SaltModel", "Could not remove previous model files", e);
                }
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                if (!CANCEL.get()) Log.w("SaltModel", "Model installation failed", e);
                String message = CANCEL.get() ? "已停止传输" : "安装失败：" + e.getMessage();
                MAIN.post(() -> update(new Status(Operation.IDLE, 0, message)));
            }
        });
    }

    static void remove(Context context, Model model) {
        if (status.busy()) return;
        Context app = context.getApplicationContext();
        update(new Status(Operation.REMOVAL, 0, "正在移除 " + model.size + "…"));
        // The native engine may still be using a mapped model or its weight cache.
        Transcriber.submit(() -> {
            try {
                Transcriber.beforeRemoval(model);
                Files.deleteIfExists(model.file(app).toPath());
                Files.deleteIfExists(model.partial(app).toPath());
                deleteDirectory(model.cache(app));
                MAIN.post(() -> {
                    Selection current = selected(app);
                    Model other = model == Model.SMALL ? Model.LARGE : Model.SMALL;
                    select(app, current.model == model && other.ready(app)
                            ? new Selection(other, current.mode) : current);
                });
            } catch (IOException e) {
                MAIN.post(() -> update(new Status(Operation.IDLE, 0, "无法移除模型：" + e.getMessage())));
            }
        });
    }

    private static void deleteDirectory(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteDirectory(child);
        }
        Files.deleteIfExists(file.toPath());
    }

    private static void transfer(Context app, Model model, Uri uri) throws IOException {
        File staging = model.partial(app);
        long offset = uri == null ? staging.length() : 0;
        if (offset > model.bytes) offset = 0;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        byte[] buffer = new byte[128 * 1024];
        HttpsURLConnection connection = null;
        try {
            if (uri == null && offset < model.bytes) {
                connection = (HttpsURLConnection) new URL(model.url).openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (offset > 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
                int code = connection.getResponseCode();
                if (code == 200) {
                    offset = 0;
                } else if (code != 206 || !("bytes " + offset + "-" + (model.bytes - 1)
                        + "/" + model.bytes).equals(connection.getHeaderField("Content-Range"))) {
                    throw new IOException("模型下载响应异常（HTTP " + code + "）");
                }
            }
            if (offset > 0) {
                try (InputStream previous = new FileInputStream(staging)) {
                    for (int n; (n = previous.read(buffer)) != -1;) {
                        checkCancelled();
                        digest.update(buffer, 0, n);
                    }
                }
            }
            if (offset < model.bytes) {
                try (InputStream input = uri == null ? connection.getInputStream()
                        : app.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法打开模型文件");
                    copy(model, staging, input, offset, digest, buffer);
                }
            }
            checkCancelled();
            if (!MessageDigest.isEqual(digest.digest(), decodeHex(model.sha256))) {
                Files.deleteIfExists(staging.toPath());
                throw new IOException("校验失败，请使用 " + model.filename);
            }
            Files.move(staging.toPath(), model.file(app).toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (connection != null) connection.disconnect();
            if (uri != null) Files.deleteIfExists(staging.toPath());
        }
    }

    private static void copy(Model model, File staging, InputStream input, long count,
                             MessageDigest digest, byte[] buffer) throws IOException {
        int lastPercent = -1;
        try (FileOutputStream output = new FileOutputStream(staging, count > 0)) {
            for (int n; (n = input.read(buffer)) != -1;) {
                checkCancelled();
                count += n;
                if (count > model.bytes) throw new IOException("文件大小不匹配：" + model.filename);
                output.write(buffer, 0, n);
                digest.update(buffer, 0, n);
                int percent = (int) (count * 100 / model.bytes);
                if (percent != lastPercent) {
                    lastPercent = percent;
                    MAIN.post(() -> update(new Status(Operation.TRANSFER, percent, "正在安装 " + model.size)));
                }
            }
        }
        if (count != model.bytes) throw new IOException("模型文件不完整：" + model.filename);
    }

    private static byte[] decodeHex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static void checkCancelled() throws IOException {
        if (CANCEL.get()) throw new IOException("已取消");
    }
}
