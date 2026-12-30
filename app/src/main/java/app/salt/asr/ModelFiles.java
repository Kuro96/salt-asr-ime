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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;

final class ModelFiles {
    static final String DOWNLOAD_HOST = "hf-mirror.com";

    enum Runtime {
        LITERT("LiteRT-LM", true), TINYASR("TinyASR", false);

        final String title;
        final boolean supportsGpu;

        Runtime(String title, boolean supportsGpu) {
            this.title = title;
            this.supportsGpu = supportsGpu;
        }
    }

    enum Model {
        SMALL("0.6B", "Qwen3-ASR 0.6B", Runtime.LITERT, 5,
                "litert-community/Qwen3-ASR-0.6B/resolve/5028edc410addd0f9cf0b35a58a38aeb8bea4604/"),
        LARGE("1.7B", "Qwen3-ASR 1.7B", Runtime.LITERT, 15,
                "litert-community/Qwen3-ASR-1.7B/resolve/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c/"),
        TINY("tinyasr", "TinyASR", Runtime.TINYASR, 0,
                "TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/");

        final String id;
        final String title;
        final Runtime runtime;
        final int windowSamples;
        final String baseUrl;

        Model(String id, String title, Runtime runtime, int seconds, String path) {
            this.id = id;
            this.title = title;
            this.runtime = runtime;
            this.windowSamples = seconds * DictationSession.SAMPLE_RATE;
            this.baseUrl = "https://" + DOWNLOAD_HOST + "/" + path;
        }

        List<Pack> files() {
            List<Pack> result = new ArrayList<>();
            for (Pack pack : Pack.values()) if (pack.model == this) result.add(pack);
            return result;
        }

        String preference() { return "model_file_" + id; }

        // Declaration order sets the first choice when the remembered file is gone.
        Pack preferred(Context context) {
            List<Pack> files = files();
            if (files.size() == 1) return files.get(0);
            SharedPreferences prefs = DictationPrefs.get(context);
            String saved = prefs.getString(preference(), prefs.getString(MODEL, ""));
            Pack first = null;
            for (Pack pack : files) {
                if (!pack.ready(context)) continue;
                if (pack.id.equals(saved)) return pack;
                if (first == null) first = pack;
            }
            return first != null ? first : files.get(0);
        }

        Pack forLanguage(String tag) {
            for (Pack pack : files()) {
                if (pack.language == null || pack.language.tag().equals(tag)) return pack;
            }
            return null;
        }
    }

    // A single multilingual file has no fixed language. Per-language files share
    // the same logical model, but each owns its download, checksum and native handle.
    enum Pack {
        SMALL(Model.SMALL, "960 MB", "qwen3_asr_0.6b_5s_i8.litertlm", 959627232L,
                "d4444d51f0c08142f57e16097673150f3ea02900a00b29a58a41f6e7578db251"),
        LARGE(Model.LARGE, "2.70 GB", "Qwen3-ASR-1.7B-15s.litertlm", 2701459456L,
                "a09247d57de44dfda5e2a8a570944733608c675d349284f819d674b1de25273f"),
        TINY_ZH(Model.TINY, "zh", "zh.tzf.gz", 37248428L, 49852403L,
                "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59"),
        TINY_YUE(Model.TINY, "yue", "yue.tzf.gz", 39728127L, 44359429L,
                "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e"),
        TINY_EN(Model.TINY, "en", "en-ru-uk.tzf.gz", 33400935L, 38257705L,
                "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53"),
        TINY_JA(Model.TINY, "ja", "ja.tzf.gz", 38764152L, 43302166L,
                "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7");

        final Model model;
        final String id;
        final String title;
        final String label;
        final DictationPrefs.Language language;
        final String filename;
        final long bytes;
        final long installedBytes;
        final String url;
        final String sha256;

        Pack(Model model, String storage, String filename, long bytes, String sha256) {
            this(model, null, storage, filename, bytes, bytes, sha256);
        }

        Pack(Model model, String tag, String filename, long bytes, long installedBytes, String sha256) {
            this(model, tag, Math.round(bytes / 1_000_000.0) + " MB", filename, bytes, installedBytes, sha256);
        }

        Pack(Model model, String tag, String storage, String filename, long bytes, long installedBytes, String sha256) {
            this.model = model;
            this.id = tag == null ? model.id : model.id + "-" + tag;
            this.language = tag == null ? null : DictationPrefs.languageForTag(tag);
            if (tag != null && !tag.equals(language.tag())) throw new IllegalArgumentException("Unknown language: " + tag);
            this.title = language == null ? model.id : model.title + " " + language.title();
            this.label = (language == null ? model.title : language.title()) + "（" + storage + "）";
            this.filename = filename;
            this.bytes = bytes;
            this.installedBytes = installedBytes;
            this.url = model.baseUrl + filename;
            this.sha256 = sha256;
        }

        boolean compressed() { return filename.endsWith(".gz"); }
        boolean activateOnInstall(Context context) { return !model.preferred(context).ready(context); }
        File file(Context context) {
            String name = compressed() ? filename.substring(0, filename.length() - 3) : filename;
            int dot = name.lastIndexOf('.');
            if (language != null) name = dot < 0 ? id : id + name.substring(dot);
            return new File(context.getNoBackupFilesDir(), name);
        }
        File partial(Context context) { return new File(context.getNoBackupFilesDir(), filename + ".part"); }
        File unpacking(Context context) { return new File(context.getNoBackupFilesDir(), id + ".unpacking"); }
        File cache(Context context) { return new File(context.getCacheDir(), "litert-" + id); }

        boolean ready(Context context) {
            // Only verified downloads and imports are renamed to the final path.
            return file(context).length() == installedBytes;
        }
    }

    enum DeviceMode {
        AUTO("自动加载用 CPU，手动预热用 GPU"),
        CPU("始终用 CPU"),
        GPU("始终用 GPU");

        final String title;
        DeviceMode(String title) { this.title = title; }
    }

    record Selection(Pack pack, DeviceMode mode) {
        Model model() { return pack.model; }

        DictationPrefs.Language language(Context context, DictationPrefs.Language override) {
            if (pack.language == null) {
                return override != null ? override : DictationPrefs.languageForTag(
                        SharedConfig.active(context).getString(DictationPrefs.LANGUAGE, ""));
            }
            if (override != null) {
                Pack requested = model().forLanguage(override.tag());
                if (requested != null && requested.ready(context)) return requested.language;
            }
            return pack.language;
        }

        List<DictationPrefs.Language> languages(Context context) {
            if (pack.language == null) return DictationPrefs.languages();
            List<DictationPrefs.Language> installed = new ArrayList<>();
            for (Pack file : model().files()) {
                if (file.ready(context)) installed.add(file.language);
            }
            return installed;
        }

        Engine engine(boolean prewarm) {
            return new Engine(pack, model().runtime.supportsGpu
                    && (mode == DeviceMode.GPU || mode == DeviceMode.AUTO && prewarm));
        }
    }

    record Engine(Pack pack, boolean gpu) {
        Model model() { return pack.model; }
        String backend() { return gpu ? "GPU" : "CPU"; }
        Engine forLanguage(DictationPrefs.Language language) throws IOException {
            if (pack.language == null || pack.language.equals(language)) return this;
            Pack file = model().forLanguage(language.tag());
            if (file == null) throw new IOException("当前模型不支持" + language.title());
            return new Engine(file, gpu);
        }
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
        String id = prefs.getString(MODEL, "");
        Model model = Model.SMALL;
        for (Pack file : Pack.values()) {
            // Earlier selections stored the individual file ID.
            if (file.id.equals(id) || file.model.id.equals(id)) {
                model = file.model;
                break;
            }
        }
        DeviceMode fallback = prefs.getBoolean("litert_gpu", false) ? DeviceMode.GPU : DeviceMode.AUTO;
        return new Selection(model.preferred(context), DeviceMode.valueOf(prefs.getString(DEVICE, fallback.name())));
    }

    static void select(Context context, Selection selection) {
        Selection previous = selected(context);
        SharedPreferences.Editor editor = DictationPrefs.get(context).edit();
        if (previous.pack.language != null && previous.model() != selection.model())
            editor.putString(previous.model().preference(), previous.pack.id);
        if (selection.pack.language != null)
            editor.putString(selection.model().preference(), selection.pack.id);
        editor.putString(MODEL, selection.model().id).putString(DEVICE, selection.mode.name()).remove("litert_gpu").apply();
        if (!previous.equals(selection)) Transcriber.selectionChanged(context.getApplicationContext());
        update(new Status(Operation.IDLE, 0, ""));
    }

    static boolean ready(Context context) { return selected(context).pack.ready(context); }
    static Status status() { return status; }
    static void observe(Runnable listener) { observer = listener; }
    static void cancel() { CANCEL.set(true); }

    private static void update(Status value) {
        status = value;
        if (observer != null) observer.run();
    }

    static void install(Context context, Pack pack, Uri uri) {
        if (status.busy() || pack.ready(context)) return;
        Context app = context.getApplicationContext();
        boolean activate = pack.activateOnInstall(app);
        CANCEL.set(false);
        update(new Status(Operation.TRANSFER, 0, uri == null ? "正在连接下载源…" : "正在导入模型…"));
        IO.execute(() -> {
            try {
                transfer(app, pack, uri);
                MAIN.post(() -> {
                    if (activate) select(app, new Selection(pack, selected(app).mode));
                    else update(new Status(Operation.IDLE, 0, ""));
                });
                if (pack.model.runtime != Runtime.LITERT) return;
                // Reclaim space from the ONNX weights only after verifying the LiteRT-LM file.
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

    static void remove(Context context, Pack pack) {
        if (status.busy()) return;
        Context app = context.getApplicationContext();
        update(new Status(Operation.REMOVAL, 0, "正在移除 " + pack.title + "…"));
        // The native engine may still be using a mapped model or its weight cache.
        Transcriber.submit(() -> {
            try {
                Transcriber.beforeRemoval(pack);
                Files.deleteIfExists(pack.file(app).toPath());
                Files.deleteIfExists(pack.partial(app).toPath());
                if (pack.compressed()) Files.deleteIfExists(pack.unpacking(app).toPath());
                if (pack.model.runtime == Runtime.LITERT) deleteDirectory(pack.cache(app));
                MAIN.post(() -> {
                    Selection current = selected(app);
                    if (current.model() != pack.model) {
                        if (pack.language != null) {
                            DictationPrefs.get(app).edit().putString(pack.model.preference(), pack.model.preferred(app).id).apply();
                        }
                        update(new Status(Operation.IDLE, 0, ""));
                        return;
                    }
                    if (!current.pack.ready(app)) {
                        for (Model other : Model.values()) {
                            Pack alternative = other.preferred(app);
                            if (alternative.ready(app)) {
                                select(app, new Selection(alternative, current.mode));
                                return;
                            }
                        }
                    }
                    select(app, current);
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

    private static void transfer(Context app, Pack pack, Uri uri) throws IOException {
        File staging = pack.partial(app);
        long offset = uri == null ? staging.length() : 0;
        if (offset > pack.bytes) offset = 0;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        byte[] buffer = new byte[128 * 1024];
        HttpsURLConnection connection = null;
        try {
            if (uri == null && offset < pack.bytes) {
                connection = (HttpsURLConnection) new URL(pack.url).openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (offset > 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
                int code = connection.getResponseCode();
                if (code == 200) {
                    offset = 0;
                } else if (code != 206 || !("bytes " + offset + "-" + (pack.bytes - 1)
                        + "/" + pack.bytes).equals(connection.getHeaderField("Content-Range"))) {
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
            if (offset < pack.bytes) {
                try (InputStream input = uri == null ? connection.getInputStream()
                        : app.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法打开模型文件");
                    copy(pack, staging, input, offset, digest, buffer);
                }
            }
            checkCancelled();
            if (!MessageDigest.isEqual(digest.digest(), decodeHex(pack.sha256))) {
                Files.deleteIfExists(staging.toPath());
                throw new IOException("校验失败，请使用 " + pack.filename);
            }
            File verified = staging;
            if (pack.compressed()) {
                verified = pack.unpacking(app);
                try (InputStream input = new GZIPInputStream(new FileInputStream(staging));
                     FileOutputStream output = new FileOutputStream(verified)) {
                    long total = 0;
                    for (int n; (n = input.read(buffer)) != -1;) {
                        checkCancelled();
                        total += n;
                        if (total > pack.installedBytes) throw new IOException("模型解压大小异常");
                        output.write(buffer, 0, n);
                    }
                    if (total != pack.installedBytes) throw new IOException("模型解压不完整");
                }
                checkCancelled();
                Files.delete(staging.toPath());
            }
            Files.move(verified.toPath(), pack.file(app).toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (connection != null) connection.disconnect();
            if (pack.compressed()) Files.deleteIfExists(pack.unpacking(app).toPath());
            if (uri != null) Files.deleteIfExists(staging.toPath());
        }
    }

    private static void copy(Pack pack, File staging, InputStream input, long count,
                             MessageDigest digest, byte[] buffer) throws IOException {
        int lastPercent = -1;
        try (FileOutputStream output = new FileOutputStream(staging, count > 0)) {
            for (int n; (n = input.read(buffer)) != -1;) {
                checkCancelled();
                count += n;
                if (count > pack.bytes) throw new IOException("文件大小不匹配：" + pack.filename);
                output.write(buffer, 0, n);
                digest.update(buffer, 0, n);
                int percent = (int) (count * 100 / pack.bytes);
                if (percent != lastPercent) {
                    lastPercent = percent;
                    MAIN.post(() -> update(new Status(Operation.TRANSFER, percent, "正在安装 " + pack.title)));
                }
            }
        }
        if (count != pack.bytes) throw new IOException("模型文件不完整：" + pack.filename);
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
