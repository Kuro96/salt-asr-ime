package app.salt.asr;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.MimeTypeMap;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.salt.asr.DictationPrefs.*;

/** Reads one coherent snapshot. Only initial directory selection creates files. */
final class SharedConfig {
    static final String CONFIG = "config.yaml";
    static final String WORDS = "hotwords.txt";
    static final String RULES = "corrections.txt";
    static final int ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final String TREE = "tree";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static SharedPreferences cache;
    private static String error;
    private static boolean loading;
    private static Runnable observer;

    static void init(Context context) {
        cache = context.getSharedPreferences("shared_config", Context.MODE_PRIVATE);
        if (tree() != null) reload(context, null);
    }

    static Uri tree() {
        String uri = cache.getString(TREE, null);
        return uri == null ? null : Uri.parse(uri);
    }

    static SharedPreferences active(Context context) {
        return tree() == null ? get(context) : cache;
    }

    static String status() {
        if (loading) return "正在读取配置…";
        if (error != null) return error;
        Uri tree = tree();
        return tree == null ? "选择目录，导出设置和词表" : DocumentsContract.getTreeDocumentId(tree);
    }

    static void observe(Runnable listener) {
        observer = listener;
    }

    private static void notifySettings() {
        if (observer != null) observer.run();
    }

    static void disconnect(Context context) {
        if (loading) return;
        Uri old = tree();
        cache.edit().clear().apply();
        invalidate();
        error = null;
        if (old != null) release(context.getContentResolver(), old);
        notifySettings();
    }

    private static void release(ContentResolver resolver, Uri uri) {
        try {
            resolver.releasePersistableUriPermission(uri, ACCESS);
        } catch (SecurityException e) {
            // The user may already have revoked this grant.
        }
    }

    static void reload(Context context, Uri selection) {
        Uri old = tree();
        Uri uri = selection == null ? old : selection;
        if (loading || uri == null) return;
        loading = true;
        notifySettings();
        Context app = context.getApplicationContext();
        ContentResolver resolver = app.getContentResolver();
        IO.execute(() -> {
            try {
                if (selection != null) resolver.takePersistableUriPermission(uri, ACCESS);
                Snapshot next = read(resolver, uri, selection == null ? null : active(app));
                MAIN.post(() -> {
                    next.save(uri);
                    if (old != null && !old.equals(uri)) release(resolver, old);
                    finish(null);
                });
            } catch (IOException | IllegalArgumentException | IllegalStateException | SecurityException e) {
                if (selection != null && !uri.equals(old)) release(resolver, uri);
                String message = e instanceof SecurityException ? "请重新授权配置目录" : e.getMessage();
                MAIN.post(() -> finish("沿用上次配置：" + message));
            }
        });
    }

    private static void finish(String message) {
        loading = false;
        error = message;
        notifySettings();
    }

    static Uri root(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    private static Map<String, Uri> files(ContentResolver resolver, Uri tree) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Map<String, Uri> found = new HashMap<>();
        String[] columns = {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID};
        try (Cursor items = resolver.query(children, columns, null, null, null)) {
            if (items == null || items.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                    || items.getExtras().containsKey(DocumentsContract.EXTRA_ERROR)) {
                throw new IOException("目录暂不可读，请稍后重新加载");
            }
            while (items.moveToNext()) {
                String name = items.getString(0);
                if (!CONFIG.equals(name) && !WORDS.equals(name) && !RULES.equals(name)) continue;
                Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, items.getString(1));
                if (found.put(name, file) != null) throw new IOException("目录有多个 " + name);
            }
        }
        return found;
    }

    private static String load(ContentResolver resolver, Uri file, String name) throws IOException {
        try (InputStream in = resolver.openInputStream(file)) {
            if (in == null) throw new IOException("无法打开");
            InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder());
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[4096];
            for (int n; (n = reader.read(buffer)) != -1;) {
                if (text.length() + n > 65536) throw new IOException("最多 65536 个字符");
                text.append(buffer, 0, n);
            }
            return text.toString().replaceFirst("^\uFEFF", "");
        } catch (IOException e) {
            throw new IOException(name + "：" + e.getMessage(), e);
        }
    }

    private static void create(ContentResolver resolver, Uri tree, String name, String contents) throws IOException {
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1));
        Uri file = DocumentsContract.createDocument(resolver, root(tree),
                type == null ? "application/octet-stream" : type, name);
        if (file == null) throw new IOException("无法创建 " + name);
        try (OutputStream out = resolver.openOutputStream(file, "wt")) {
            if (out == null) throw new IOException("无法写入 " + name);
            out.write(contents.getBytes(StandardCharsets.UTF_8));
        }
        if (!file.equals(files(resolver, tree).get(name)) || !contents.equals(load(resolver, file, name))) {
            throw new IOException("请核对文件名与内容：" + name);
        }
    }

    private static Snapshot read(ContentResolver resolver, Uri tree, SharedPreferences migrate) throws IOException {
        Map<String, Uri> files = files(resolver, tree);
        if (migrate != null) {
            if (!files.containsKey(CONFIG)) create(resolver, tree, CONFIG, template(migrate));
            if (!files.containsKey(WORDS)) create(resolver, tree, WORDS, migrate.getString(HOTWORDS, ""));
            String rules = migrate.getString(CORRECTIONS, "");
            if (!files.containsKey(RULES) && !rules.isEmpty()) create(resolver, tree, RULES, rules);
            files = files(resolver, tree);
        }
        if (!files.containsKey(CONFIG)) throw new IOException("找不到 " + CONFIG);
        if (!files.containsKey(WORDS)) throw new IOException("找不到 " + WORDS);
        Map<String, String> values = parse(load(resolver, files.get(CONFIG), CONFIG));
        String words = load(resolver, files.get(WORDS), WORDS);
        String rules = files.containsKey(RULES) ? load(resolver, files.get(RULES), RULES) : "";
        hotwordsCsv(words);
        validateCorrections(rules);
        return new Snapshot(values, words, rules);
    }

    private record Snapshot(Map<String, String> values, String words, String rules) {
        void save(Uri tree) {
            SharedPreferences.Editor edit = cache.edit().putString(TREE, tree.toString())
                    .putString(HOTWORDS, words).putString(CORRECTIONS, rules)
                    .putString(LANGUAGE, values.get(LANGUAGE).equals("auto") ? "" : values.get(LANGUAGE))
                    .putString(PUNCTUATION_MODE, values.get(PUNCTUATION).toUpperCase(Locale.ROOT));
            for (String key : new String[]{AUTO_START, AUTO_STOP, RETURN_TO_KEYBOARD}) {
                edit.putBoolean(key, Boolean.parseBoolean(values.get(key)));
            }
            edit.apply();
            invalidate();
        }
    }

    private static String template(SharedPreferences prefs) {
        String language = prefs.getString(LANGUAGE, "");
        return "language: " + (language.isEmpty() ? "auto" : language)
                + "\npunctuation: " + punctuation(prefs).name().toLowerCase(Locale.ROOT)
                + "  # keep / trim_end / none"
                + "\nauto_start: " + prefs.getBoolean(AUTO_START, true)
                + "\nauto_stop: " + prefs.getBoolean(AUTO_STOP, true)
                + "\nreturn_to_keyboard: " + prefs.getBoolean(RETURN_TO_KEYBOARD, true) + "\n";
    }

    // The file is a flat mapping of five scalar settings. Require a complete snapshot.
    static Map<String, String> parse(String source) throws IOException {
        Map<String, String> values = new HashMap<>();
        String[] lines = source.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].split("#", 2)[0].trim();
            if (line.isEmpty()) continue;
            String[] pair = line.split(":", 2);
            String key = pair[0].trim();
            String value = pair.length == 2 ? pair[1].trim() : "";
            boolean valid = switch (key) {
                case LANGUAGE -> value.equals("auto") || !value.isEmpty() && value.equals(languageForTag(value).tag());
                case PUNCTUATION -> value.equals("keep") || value.equals("trim_end") || value.equals("none");
                case AUTO_START, AUTO_STOP, RETURN_TO_KEYBOARD -> value.equals("true") || value.equals("false");
                default -> false;
            };
            if (!valid || values.put(key, value) != null) {
                throw new IOException(CONFIG + " 第 " + (i + 1) + " 行无效或重复：" + key);
            }
        }
        for (String key : new String[]{LANGUAGE, PUNCTUATION, AUTO_START, AUTO_STOP, RETURN_TO_KEYBOARD}) {
            if (!values.containsKey(key)) throw new IOException(CONFIG + " 缺少 " + key);
        }
        return values;
    }
}
