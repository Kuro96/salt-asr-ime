package app.salt.asr;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

import java.util.ArrayList;

public final class DictationActivity extends Activity implements DictationPanel.Actions {
    static final String DICTATE = "app.salt.asr.action.DICTATE";
    private static final int MIC_PERMISSION = 1;
    private DictationPanel panel;
    private DictationSession session;
    private DictationPrefs.Language selected;
    private boolean standalone;
    private boolean permissionPrompt;
    private boolean startOnFocus;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String action = getIntent().getAction();
        if (!RecognizerIntent.ACTION_RECOGNIZE_SPEECH.equals(action) && !DICTATE.equals(action)) {
            finish();
            return;
        }
        standalone = getCallingActivity() == null;
        startOnFocus = state == null && SharedConfig.active(this).getBoolean(DictationPrefs.AUTO_START, true);
        String tag = getIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        if (tag != null) selected = DictationPrefs.languageForTag(tag);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        panel = new DictationPanel(this, standalone ? "复制并返回" : "确定", this, null);
        panel.setLanguage(languageChoice().title());
        new Ui(this).activityInsets(this, panel);
        setContentView(panel);
        if (Build.VERSION.SDK_INT >= 30) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            getWindow().getInsetsController().setSystemBarsAppearance(dark ? 0 : mask, mask);
        }
        session = new DictationSession(this, panel);
        panel.reset(true);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && startOnFocus && panel != null) {
            startOnFocus = false;
            if (panel.ready()) start();
        }
    }

    @Override protected void onStop() {
        super.onStop();
        if (session != null) {
            session.cancel();
            panel.discardRecording();
        }
    }

    @Override public void start() {
        if (!ModelFiles.ready(this)) {
            panel.reset(true);
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionPrompt = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
        } else {
            DictationPrefs.Language choice = languageChoice();
            panel.setLanguage(choice.title());
            session.start(DictationPrefs.options(this).withLanguage(choice.modelName()));
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == MIC_PERMISSION && permissionPrompt) {
            permissionPrompt = false;
            if (grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED) {
                panel.failed("未授权麦克风");
            } else {
                start();
            }
        }
    }

    @Override public void stop() {
        session.stop();
    }

    @Override public void discard() {
        session.cancel();
    }

    @Override public void cancel() {
        session.cancel();
        finish();
    }

    @Override public void pickKeyboard() {
        getSystemService(android.view.inputmethod.InputMethodManager.class).showInputMethodPicker();
    }

    @Override public void settings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override protected void onRestart() {
        super.onRestart();
        if (panel != null && !panel.hasDraft()) panel.reset(true);
    }

    private DictationPrefs.Language languageChoice() {
        return selected != null ? selected : DictationPrefs.languageForTag(
                SharedConfig.active(this).getString(DictationPrefs.LANGUAGE, ""));
    }

    @Override public void language() {
        panel.chooseLanguage(languageChoice().tag(), choice -> {
            selected = choice;
            session.language(choice.modelName());
            panel.setLanguage(choice.title());
        });
    }

    @Override public void submit(String text, boolean enter) {
        if (standalone) {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("听写结果", text));
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, "已复制，可在原输入框粘贴", Toast.LENGTH_SHORT).show();
            }
            finish();
            return;
        }
        ArrayList<String> results = new ArrayList<>();
        results.add(text);
        setResult(RESULT_OK, new Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, results));
        finish();
    }
}
