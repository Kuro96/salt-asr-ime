package app.salt.asr;

import android.content.ComponentName;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;

public final class VoiceIme extends InputMethodService implements DictationPanel.Actions {
    static final String LAST_ENTRY = "last_voice_entry";
    private final Handler main = new Handler(Looper.getMainLooper());
    private DictationPanel panel;
    private DictationSession session;
    private InputConnection editor;
    private DictationPrefs.Language selected;
    private boolean returnAfterSubmit;
    private boolean awaitingFrame;
    private boolean visible;
    private boolean resumeReview;
    private boolean leaving;
    private boolean entering = true;

    private final Runnable retryShow = () -> {
        if (awaitingFrame && isSelected()) requestShowSelf(0);
    };

    private final Runnable missingWindow = () -> {
        if (!awaitingFrame || !isSelected()) return;
        if (!hasEditor()) {
            trace("未连接输入框");
            Toast.makeText(this, "语音输入：请先点选输入框", Toast.LENGTH_LONG).show();
            returnToKeyboard(false);
            return;
        }
        if (!canDictate(getCurrentInputEditorInfo())) {
            Toast.makeText(this, "此输入框不支持语音输入", Toast.LENGTH_SHORT).show();
            returnToKeyboard(false);
            return;
        }
        trace("键盘未显示，改用独立听写");
        Toast.makeText(this, "语音键盘未显示，改用独立听写", Toast.LENGTH_LONG).show();
        standalone();
    };

    private final Runnable afterHide = () -> {
        if (!leaving && !isInputViewShown() && isSelected()) returnToKeyboard(false);
    };

    @Override public View onCreateInputView() {
        resumeReview = false;
        if (session != null) session.cancel();
        panel = new DictationPanel(this, "上屏", this, this::correct);
        session = new DictationSession(this, panel);
        return panel;
    }

    @Override public boolean onEvaluateInputViewShown() {
        return super.onEvaluateInputViewShown() || getCurrentInputEditorInfo() != null;
    }

    @Override public boolean onShowInputRequested(int flags, boolean configChange) {
        return true;
    }

    @Override public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        if (CorrectionActivity.isEditor(info)) {
            if (leaving) return;
            leaving = true;
            closeEditor();
            CorrectionActivity.onEditorConnected(this);
            return;
        }
        if (restarting && connected() && canDictate(info) && (visible || awaitingFrame || resumeReview)) return;
        closeEditor();
        main.removeCallbacks(afterHide);
        leaving = false;
        editor = getCurrentInputConnection();
        // Android may initially bind only the fallback connection on an IME switch.
        // Offer recovery then, but don't pop up over subsequent non-editor windows.
        if (!hasEditor() && !entering) return;
        trace(hasEditor() ? "已连接，等待显示" : "未连接输入框");
        waitForPanel();
    }

    private void waitForPanel() {
        awaitingFrame = true;
        if (!isInputViewShown()) requestShowSelf(0);
        main.postDelayed(retryShow, 450);
        main.postDelayed(missingWindow, 2200);
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        main.removeCallbacks(afterHide);
        if (leaving || visible) return;
        // Returning from correction can hide and re-show the same input view
        // just after the first frame has consumed the saved draft.
        boolean resume = resumeReview && connected() && canDictate(info);
        resumeReview = false;
        editor = getCurrentInputConnection();
        if (!resume) refresh();
        awaitingFrame = true;
        // startInputView runs before Window.show(). A one-shot post can run while the
        // surface is still hidden. Wait for the actual panel to participate in a draw.
        DictationPanel view = panel;
        view.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (view == panel && awaitingFrame && (!view.isShown()
                        || view.getWindowVisibility() != View.VISIBLE || !isInputViewShown())) return true;
                view.getViewTreeObserver().removeOnPreDrawListener(this);
                if (view == panel && awaitingFrame && !leaving) {
                    stopWaiting();
                    visible = true;
                    entering = false;
                    trace(hasEditor() ? "面板已显示" : "未连接输入框");
                    if (resume || (hasEditor() && restoreCorrection())) return true;
                    if (view.ready() && SharedConfig.active(VoiceIme.this)
                            .getBoolean(DictationPrefs.AUTO_START, true)) start();
                }
                return true;
            }
        });
        view.invalidate();
    }

    private void trace(String stage) {
        String time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date());
        DictationPrefs.get(this).edit().putString(LAST_ENTRY, time + "  " + stage).apply();
    }

    private void stopWaiting() {
        awaitingFrame = false;
        main.removeCallbacks(retryShow);
        main.removeCallbacks(missingWindow);
    }

    private void closeEditor() {
        stopWaiting();
        if (session != null) session.cancel();
        editor = null;
        resumeReview = false;
        visible = false;
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        if (session != null) session.cancel();
        super.onFinishInputView(finishingInput);
    }

    @Override public void onFinishInput() {
        closeEditor();
        super.onFinishInput();
    }

    @Override public void onWindowHidden() {
        super.onWindowHidden();
        if (session != null) session.cancel();
        if (visible && !leaving) {
            resumeReview = panel.reviewing();
            // The closing editor can hide the IME after the original field
            // regained focus, especially when returning via the voice key.
            if (resumeReview && CorrectionActivity.isClosing()) waitForPanel();
            else main.postDelayed(afterHide, 300);
        }
        visible = false;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && (visible || awaitingFrame)) {
            event.startTracking();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking() && (visible || awaitingFrame)) {
            if (!event.isCanceled()) cancel();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override public void onDestroy() {
        leaving = true;
        main.removeCallbacksAndMessages(null);
        closeEditor();
        super.onDestroy();
    }

    private void refresh() {
        selected = null;
        returnAfterSubmit = SharedConfig.active(this).getBoolean(DictationPrefs.RETURN_TO_KEYBOARD, true);
        panel.setLanguage(preferredLanguage().title());
        if (!hasEditor()) panel.noEditor(this::standalone);
        else panel.reset(canDictate(getCurrentInputEditorInfo()));
    }

    private DictationPrefs.Language preferredLanguage() {
        return selected != null ? selected : DictationPrefs.languageForTag(
                SharedConfig.active(this).getString(DictationPrefs.LANGUAGE, ""));
    }

    private boolean connected() {
        return editor != null && editor == getCurrentInputConnection();
    }

    private boolean hasEditor() {
        EditorInfo info = getCurrentInputEditorInfo();
        return connected() && info != null && info.inputType != InputType.TYPE_NULL;
    }

    private static boolean canDictate(EditorInfo info) {
        if (info == null) return false;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        return switch (info.inputType & InputType.TYPE_MASK_CLASS) {
            case InputType.TYPE_CLASS_TEXT -> variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                    && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            case InputType.TYPE_CLASS_NUMBER -> variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            case InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> true;
            default -> false;
        };
    }

    private boolean validTarget() {
        return visible && !leaving && connected() && isInputViewShown() && canDictate(getCurrentInputEditorInfo());
    }

    @Override public void start() {
        if (!validTarget()) {
            panel.failed("请重新点选输入框");
            return;
        }
        returnAfterSubmit = SharedConfig.active(this).getBoolean(DictationPrefs.RETURN_TO_KEYBOARD, true);
        DictationPrefs.Language choice = preferredLanguage();
        panel.setLanguage(choice.title());
        session.start(DictationPrefs.options(this).withLanguage(choice.modelName()));
    }

    @Override public void stop() {
        session.stop();
    }

    @Override public void discard() {
        session.cancel();
    }

    @Override public void cancel() {
        returnToKeyboard(true);
    }

    private void correct() {
        if (!validTarget()) {
            panel.showMessage("输入框已切换");
            return;
        }
        // Switching away first revokes the IME's permission to open the editor.
        if (!CorrectionActivity.open(this, panel.saveDraft(), selected)) {
            panel.showMessage("无法打开修正窗口");
        }
    }

    private boolean restoreCorrection() {
        EditorInfo target = getCurrentInputEditorInfo();
        CorrectionActivity.Session result = CorrectionActivity.take(target);
        if (result == null || !canDictate(target)) return false;
        selected = result.language;
        panel.setLanguage(preferredLanguage().title());
        panel.restoreDraft(result.saved, result.edit);
        return true;
    }

    private void standalone() {
        Intent fallback = new Intent(this, DictationActivity.class)
                .setAction(DictationActivity.DICTATE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        startActivity(fallback);
        returnToKeyboard(false);
    }

    @Override public void settings() {
        returnToKeyboard(false);
        startActivity(new Intent(this, SettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override public void language() {
        panel.chooseLanguage(preferredLanguage().tag(), choice -> {
            selected = choice;
            session.language(choice.modelName());
            panel.setLanguage(choice.title());
        });
    }

    @Override public void submit(String text, boolean enter) {
        if (!validTarget()) {
            panel.showMessage("输入框已切换");
            return;
        }
        InputConnection target = editor;
        EditorInfo info = getCurrentInputEditorInfo();
        if (!target.commitText(text, 1)) {
            panel.showMessage("上屏失败，请重试");
            return;
        }
        if (editor != target || getCurrentInputEditorInfo() != info || !validTarget()) return;
        if (enter) {
            if ((info.imeOptions & (EditorInfo.IME_MASK_ACTION | EditorInfo.IME_FLAG_NO_ENTER_ACTION))
                    == EditorInfo.IME_ACTION_SEND) {
                target.performEditorAction(EditorInfo.IME_ACTION_SEND);
            } else {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
            }
        }
        trace("已上屏");
        panel.confirmWords();
        if (returnAfterSubmit) {
            returnToKeyboard(true);
        } else {
            refresh();
        }
    }

    private boolean isSelected() {
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return id != null && new ComponentName(this, VoiceIme.class).equals(ComponentName.unflattenFromString(id));
    }

    @Override public void pickKeyboard() {
        session.cancel();
        refresh();
        getSystemService(InputMethodManager.class).showInputMethodPicker();
    }

    private void returnToKeyboard(boolean interactive) {
        if (leaving) return;
        leaving = true;
        main.removeCallbacks(afterHide);
        stopWaiting();
        if (session != null) session.cancel();
        if (switchToPreviousInputMethod()) return;
        leaving = false;
        if (interactive) pickKeyboard();
    }
}
