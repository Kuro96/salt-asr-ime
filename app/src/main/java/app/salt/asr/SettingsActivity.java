package app.salt.asr;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SettingsActivity extends Activity {
    private static final int PICK_MODEL = 1;
    private static final int MIC_PERMISSION = 2;
    private static final int PICK_CONFIG = 3;
    private static final String MIC_REQUESTED = "mic_requested";
    private Ui ui;
    private SharedPreferences prefs;
    private TextView modelStatus;
    private TextView backend;
    private ModelFiles.Model importing;
    private TextView inputStatus;
    private TextView currentIme;
    private TextView lastEntry;
    private ProgressBar progress;
    private TextView permission;
    private TextView language;
    private TextView hotwords;
    private TextView corrections;
    private TextView directory;
    private TextView punctuation;
    private final Map<String, Switch> switches = new LinkedHashMap<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = DictationPrefs.get(this);
        if (state != null && state.containsKey("importing")) {
            importing = ModelFiles.Model.valueOf(state.getString("importing"));
        }
        ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.toolbar);
        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(16), ui.dp(4), ui.dp(4), ui.dp(4));
        TextView title = ui.text(getString(R.string.app_name), 20, 0xffffffff, true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        ui.cell(bar, title, 3);
        Button trial = ui.button("听写", false, () -> startActivity(
                new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, null, this, DictationActivity.class)));
        trial.setBackground(ui.selectable(ui.toolbar));
        trial.setTextColor(0xffffffff);
        ui.cell(bar, trial, 1);
        ui.add(root, bar, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(ui.background);
        root.addView(scroll, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        LinearLayout page = ui.column();
        page.setPadding(0, 0, 0, ui.dp(16));
        scroll.addView(page);
        modelStatus = setting(page, "离线模型", this::modelActions);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        ui.add(page, progress, 0);
        backend = setting(page, "计算设备", this::chooseBackend);
        permission = setting(page, "麦克风", this::askForMic);
        inputStatus = setting(page, "启用语音输入法", () -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        currentIme = setting(page, "切换键盘", () -> getSystemService(InputMethodManager.class).showInputMethodPicker());

        lastEntry = setting(page, "测试输入", this::testInput);

        section(page, "听写");
        language = setting(page, "识别语言", this::chooseLanguage);
        punctuation = setting(page, "标点", this::choosePunctuation);
        addSwitch(page, "切到语音输入时自动录音", DictationPrefs.AUTO_START);
        addSwitch(page, "说完自动停止录音", DictationPrefs.AUTO_STOP);
        addSwitch(page, "优先使用蓝牙耳机麦克风", DictationPrefs.BLUETOOTH_MIC);
        addSwitch(page, "仅识别最先说话的人", DictationPrefs.FIRST_SPEAKER);
        addSwitch(page, "上屏后切回原键盘", DictationPrefs.RETURN_TO_KEYBOARD);
        section(page, "配置与词表");
        directory = setting(page, "共享配置目录", this::directoryActions);
        hotwords = setting(page, "热词", this::showHotwords);
        addSwitch(page, "上屏后自动记住改说或修正的词", DictationPrefs.AUTO_LEARN);
        corrections = setting(page, "纠错词典", this::showRules);

        setContentView(root);
        ui.activityInsets(this, root);
    }

    private void section(LinearLayout page, String title) {
        View line = new View(this);
        line.setBackgroundColor(ui.strip);
        page.addView(line, new LinearLayout.LayoutParams(Ui.MATCH, ui.dp(1)));
        TextView header = ui.text(title, 14, ui.accent, true);
        header.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(4));
        ui.add(page, header, 0);
    }

    private TextView setting(LinearLayout page, String title, Runnable action) {
        LinearLayout row = ui.column();
        row.setBackground(ui.selectable(ui.background));
        row.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        row.setOnClickListener(view -> action.run());
        row.setFocusable(true);
        ui.add(row, ui.text(title, 16, ui.ink, false), 0);
        TextView summary = ui.text("", 14, ui.secondary, false);
        ui.add(row, summary, 2);
        ui.add(page, row, 0);
        return summary;
    }

    private void addSwitch(LinearLayout group, String label, String key) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setTextSize(16);
        toggle.setTextColor(ui.ink);
        toggle.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        toggle.setMinHeight(ui.dp(48));
        switches.put(key, toggle);
        toggle.setOnClickListener(button -> {
            prefs.edit().putBoolean(key, toggle.isChecked()).apply();
            DictationPrefs.invalidate();
            refreshPreferences();
        });
        ui.add(group, toggle, 2);
    }

    @Override protected void onResume() {
        super.onResume();
        ModelFiles.observe(this::refreshModel);
        SharedConfig.observe(this::refreshPreferences);
        refreshModel();
        refreshPermissions();
        refreshPreferences();
    }

    @Override protected void onPause() {
        ModelFiles.observe(null);
        SharedConfig.observe(null);
        super.onPause();
    }

    private void refreshModel() {
        ModelFiles.Status status = ModelFiles.status();
        ModelFiles.Selection selected = ModelFiles.selected(this);
        backend.setText(selected.mode().title);
        if (status.operation() == ModelFiles.Operation.TRANSFER) {
            modelStatus.setText(getString(R.string.transfer_progress, status.percent(), status.message()));
        } else if (!status.message().isEmpty()) {
            modelStatus.setText(status.message());
        } else {
            modelStatus.setText(selected.model().ready(this) ? selected.model().label : "选择模型，下载或导入");
        }
        modelStatus.setAccessibilityLiveRegion(status.busy()
                ? View.ACCESSIBILITY_LIVE_REGION_NONE : View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress.setVisibility(status.busy() ? View.VISIBLE : View.GONE);
        progress.setIndeterminate(status.operation() == ModelFiles.Operation.REMOVAL);
        progress.setProgress(status.percent());
    }

    private void modelActions() {
        ModelFiles.Status status = ModelFiles.status();
        if (status.operation() == ModelFiles.Operation.REMOVAL) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("离线模型")
                .setNegativeButton("返回", null);
        if (status.busy()) {
            dialog.setMessage(modelStatus.getText())
                    .setPositiveButton("停止传输", (d, which) -> ModelFiles.cancel());
        } else {
            ModelFiles.Model current = ModelFiles.selected(this).model();
            ModelFiles.Model[] models = ModelFiles.Model.values();
            String[] titles = new String[models.length];
            for (int i = 0; i < models.length; i++) {
                ModelFiles.Model model = models[i];
                String state = model.ready(this) ? (current == model ? "使用中" : "已安装")
                        : model.partial(this).exists() ? "未完成" : "未安装";
                titles[i] = model.label + "\n" + state;
            }
            dialog.setItems(titles, (d, which) -> manageModel(models[which]));
        }
        dialog.show();
    }

    private void manageModel(ModelFiles.Model model) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(model.label)
                .setNegativeButton("返回", null);
        if (!model.ready(this)) {
            String[] items = model.partial(this).exists()
                    ? new String[]{"继续下载（hf-mirror.com）", "导入文件", "清除下载"}
                    : new String[]{"下载并使用（hf-mirror.com）", "导入文件"};
            dialog.setItems(items, (d, which) -> {
                if (which == 0) ModelFiles.install(this, model, null);
                else if (which == 1) pickModel(model);
                else confirmRemoval(model);
            });
        } else if (model != ModelFiles.selected(this).model()) {
            dialog.setItems(new String[]{"使用此模型", "移除模型"}, (d, which) -> {
                if (which == 0) ModelFiles.select(this,
                        new ModelFiles.Selection(model, ModelFiles.selected(this).mode()));
                else confirmRemoval(model);
            });
        } else {
            boolean warm = Transcriber.isPrewarmed();
            String prewarm = "预热模型（" + ModelFiles.selected(this).engine(true).backend() + "）";
            String[] items = warm ? new String[]{"释放模型", "移除模型"}
                    : new String[]{prewarm, "释放模型", "移除模型"};
            dialog.setItems(items, (d, which) -> {
                if (which == items.length - 1) confirmRemoval(model);
                else ModelControlService.request(this, warm || which == 1
                        ? ModelControlService.RELEASE : ModelControlService.PREWARM, true);
            });
        }
        dialog.show();
    }

    private void chooseBackend() {
        if (ModelFiles.status().busy()) {
            Toast.makeText(this, "请先完成模型操作", Toast.LENGTH_SHORT).show();
            return;
        }
        ModelFiles.Selection selected = ModelFiles.selected(this);
        ModelFiles.DeviceMode[] modes = ModelFiles.DeviceMode.values();
        String[] titles = new String[modes.length];
        for (int i = 0; i < modes.length; i++) titles[i] = modes[i].title;
        new AlertDialog.Builder(this).setTitle("计算设备")
                .setSingleChoiceItems(titles, selected.mode().ordinal(), (d, which) -> {
                    ModelFiles.select(this, new ModelFiles.Selection(selected.model(), modes[which]));
                    d.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private void refreshPermissions() {
        List<InputMethodInfo> methods = getSystemService(InputMethodManager.class).getEnabledInputMethodList();
        boolean enabled = methods.stream().anyMatch(info -> getPackageName().equals(info.getPackageName()));
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        inputStatus.setText(enabled ? "已启用" : "未启用");
        permission.setText(mic ? "已授权" : "未授权");
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        currentIme.setText(methods.stream().filter(info -> info.getId().equals(current))
                .map(info -> info.loadLabel(getPackageManager()).toString()).findFirst().orElse("选择输入法"));
    }

    private void testInput() {
        EditText field = new EditText(this);
        field.setHint("输入文字");
        field.setMinLines(2);
        field.setSaveEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), 0, ui.dp(20), 0);
        ui.add(body, field, 4);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("测试输入").setView(body)
                .setNegativeButton("关闭", null).create();
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private void askForMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                || (prefs.getBoolean(MIC_REQUESTED, false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))) {
            Intent appDetails = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", getPackageName(), null));
            startActivity(appDetails);
        } else {
            prefs.edit().putBoolean(MIC_REQUESTED, true).apply();
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == MIC_PERMISSION) refreshPermissions();
    }

    private void refreshPreferences() {
        lastEntry.setText(getString(R.string.last_entry, prefs.getString(VoiceIme.LAST_ENTRY, "未收到输入请求")));
        SharedPreferences source = SharedConfig.active(this);
        DictationPrefs.Language selected = DictationPrefs.languageForTag(source.getString(DictationPrefs.LANGUAGE, ""));
        language.setText(selected.title());
        punctuation.setText(DictationPrefs.punctuation(source).title);
        directory.setText(SharedConfig.status());
        String words = DictationPrefs.options(this).hotwords();
        hotwords.setText(getString(R.string.dictionary_count, words.isEmpty() ? 0 : words.split(",").length));
        corrections.setText(entries(source, DictationPrefs.CORRECTIONS));
        switches.forEach((key, toggle) -> {
            boolean local = key.equals(DictationPrefs.AUTO_LEARN) || key.equals(DictationPrefs.FIRST_SPEAKER)
                    || key.equals(DictationPrefs.BLUETOOTH_MIC);
            toggle.setEnabled(local || SharedConfig.tree() == null);
            toggle.setChecked((local ? prefs : source).getBoolean(key, !local));
        });
    }

    private String entries(SharedPreferences source, String key) {
        String value = source.getString(key, "");
        long count = java.util.Arrays.stream(value.split("\\R")).filter(line -> !line.trim().isEmpty()).count();
        return getString(R.string.dictionary_count, count);
    }

    private void pickModel(ModelFiles.Model model) {
        importing = model;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_MODEL);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        if (importing != null) outState.putString("importing", importing.name());
        super.onSaveInstanceState(outState);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_MODEL && importing != null) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                ModelFiles.install(this, importing, data.getData());
            }
            importing = null;
        }
        if (request == PICK_CONFIG && result == RESULT_OK && data != null && data.getData() != null) {
            SharedConfig.reload(this, data.getData());
        }
    }

    private void confirmRemoval(ModelFiles.Model model) {
        boolean ready = model.ready(this);
        new AlertDialog.Builder(this).setTitle(ready ? "移除离线模型？" : "清除下载？")
                .setMessage(model.label + (ready ? "\n同时移除此模型的 CPU 和 GPU 缓存。" : "\n删除未完成的下载。"))
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (dialog, which) -> ModelFiles.remove(this, model))
                .show();
    }

    private void chooseLanguage() {
        if (managed()) return;
        List<DictationPrefs.Language> languages = DictationPrefs.languages();
        String tag = prefs.getString(DictationPrefs.LANGUAGE, "");
        int checked = 0;
        String[] titles = new String[languages.size()];
        for (int i = 0; i < languages.size(); i++) {
            DictationPrefs.Language entry = languages.get(i);
            titles[i] = entry.title();
            if (entry.tag().equals(tag)) checked = i;
        }
        new AlertDialog.Builder(this).setTitle("识别语言").setNegativeButton("取消", null)
                .setSingleChoiceItems(titles, checked, (dialog, index) -> {
                    prefs.edit().putString(DictationPrefs.LANGUAGE, languages.get(index).tag()).apply();
                    DictationPrefs.invalidate();
                    refreshPreferences();
                    dialog.dismiss();
                }).show();
    }

    private boolean managed() {
        if (SharedConfig.tree() == null) return false;
        Toast.makeText(this, "请编辑 config.yaml 后重新加载", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void choosePunctuation() {
        if (managed()) return;
        DictationPrefs.Punctuation[] modes = DictationPrefs.Punctuation.values();
        String[] titles = new String[modes.length];
        for (int i = 0; i < modes.length; i++) titles[i] = modes[i].title;
        new AlertDialog.Builder(this).setTitle("标点").setNegativeButton("取消", null)
                .setSingleChoiceItems(titles, DictationPrefs.punctuation(prefs).ordinal(), (dialog, i) -> {
                    prefs.edit().putString(DictationPrefs.PUNCTUATION_MODE, modes[i].name()).apply();
                    DictationPrefs.invalidate();
                    refreshPreferences();
                    dialog.dismiss();
                }).show();
    }

    private void directoryActions() {
        if (SharedConfig.tree() == null) {
            selectDirectory();
            return;
        }
        new AlertDialog.Builder(this).setTitle("共享配置目录")
                .setItems(new String[]{"重新加载", "打开目录", "更换目录", "恢复本机设置"}, (dialog, i) -> {
                    switch (i) {
                        case 0 -> SharedConfig.reload(this, null);
                        case 1 -> openDirectory();
                        case 2 -> selectDirectory();
                        case 3 -> SharedConfig.disconnect(this);
                    }
                }).show();
    }

    private void selectDirectory() {
        new AlertDialog.Builder(this).setTitle("选择配置目录")
                .setMessage("请选择专用文件夹。已有 config.yaml、hotwords.txt 和 corrections.txt 优先使用，缺少的文件从当前设置导出。恢复本机设置可找回原词表。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择目录", (d, i) -> startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(SharedConfig.ACCESS
                                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), PICK_CONFIG)).show();
    }

    private void openDirectory() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(SharedConfig.root(SharedConfig.tree()),
                    DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "请用文件管理器打开配置目录", Toast.LENGTH_SHORT).show();
        }
    }

    private void showHotwords() {
        String used = DictationPrefs.options(this).hotwords().replace(',', '\n');
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("热词")
                .setMessage("听写时优先识别这些词。开启自动记词后，选词改说或修正的新词会在上屏后加入。"
                        + "\n\n最多 16 个，共 160 字，先用 hotwords.txt 里的词。"
                        + "\n\n" + (used.isEmpty() ? "暂无热词" : used))
                .setPositiveButton("配置目录", (d, i) -> directoryActions()).setNegativeButton("关闭", null);
        if (!prefs.getString(DictationPrefs.PERSONAL, "").isEmpty()) {
            dialog.setNeutralButton("已记住的词", (d, i) -> showPersonal());
        }
        dialog.show();
    }

    private void showRules() {
        new AlertDialog.Builder(this).setTitle("纠错词典")
                .setMessage("corrections.txt 每行一条：原词 => 替换词\n\n"
                        + SharedConfig.active(this).getString(DictationPrefs.CORRECTIONS, ""))
                .setPositiveButton("配置目录", (d, i) -> directoryActions()).setNegativeButton("关闭", null).show();
    }

    private void showPersonal() {
        new AlertDialog.Builder(this).setTitle("已记住的词")
                .setMessage("仅保存在本机，保留最近 16 个。\n\n"
                        + prefs.getString(DictationPrefs.PERSONAL, ""))
                .setNegativeButton("关闭", null)
                .setNeutralButton("清除本机热词", (d, i) -> {
                    prefs.edit().remove(DictationPrefs.PERSONAL).apply();
                    DictationPrefs.invalidate();
                    refreshPreferences();
                }).show();
    }
}
