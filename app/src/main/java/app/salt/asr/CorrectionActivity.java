package app.salt.asr;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** The editor and the two instances of VoiceIme run on the same main thread. */
public final class CorrectionActivity extends Activity {
    private static final String EDITOR = "app.salt.asr.correction";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Session pending;
    private static Session closing;
    private static final Runnable EXPIRE = () -> pending = null;

    // Never carry the old InputConnection across a keyboard switch.
    static final class Session {
        final long id = SystemClock.elapsedRealtimeNanos();
        final String packageName;
        final int fieldId;
        final int inputType;
        final DraftEditor.Saved saved;
        final DictationPrefs.Language language;
        DraftEditor.Draft edit;
        Runnable complete;
        boolean keyboardRequested;
        boolean ready;

        Session(EditorInfo target, DraftEditor.Saved saved, DictationPrefs.Language language) {
            packageName = target.packageName;
            fieldId = target.fieldId;
            inputType = target.inputType;
            this.saved = saved;
            this.language = language;
        }
    }

    static boolean open(VoiceIme ime, DraftEditor.Saved saved, DictationPrefs.Language language) {
        MAIN.removeCallbacks(EXPIRE);
        pending = new Session(ime.getCurrentInputEditorInfo(), saved, language);
        Intent intent = new Intent(ime, CorrectionActivity.class)
                .putExtra(EDITOR, pending.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        try {
            ime.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            pending = null;
            Log.w("SaltAsr", "Could not open correction editor", e);
            return false;
        }
        // Android can silently block a launch. Keep the panel active until we connect.
        MAIN.postDelayed(EXPIRE, 60_000);
        return true;
    }

    static boolean isEditor(EditorInfo info) {
        return info != null && "app.salt.asr".equals(info.packageName) && EDITOR.equals(info.privateImeOptions);
    }

    static boolean isClosing() {
        return closing != null;
    }

    static void onEditorConnected(VoiceIme ime) {
        if (pending == null || pending.ready) return;
        if (!pending.keyboardRequested) {
            pending.keyboardRequested = true;
            if (!ime.switchToPreviousInputMethod()) {
                ime.getSystemService(InputMethodManager.class).showInputMethodPicker();
            }
        } else if (pending.complete != null) {
            // Selecting Salt again from the keyboard is a shortcut for Done.
            pending.complete.run();
        }
    }

    static Session take(EditorInfo target) {
        Session result = pending;
        if (result == null || !result.ready) return null;
        MAIN.removeCallbacks(EXPIRE);
        pending = null;
        return result.packageName.equals(target.packageName) && result.fieldId == target.fieldId
                && result.inputType == target.inputType ? result : null;
    }

    private Session session;
    private DraftEditor draft;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (pending == null || pending.ready || pending.id != getIntent().getLongExtra(EDITOR, -1)) {
            finish();
            return;
        }
        MAIN.removeCallbacks(EXPIRE);
        session = pending;
        Ui ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setGravity(Gravity.BOTTOM);
        root.setBackgroundColor(0x40000000);
        LinearLayout bar = ui.row();
        bar.setBackgroundColor(ui.strip);
        ui.cell(bar, ui.button("取消", false, () -> close(false, true)), 1);
        TextView title = ui.text(canSwitch() ? "修正" : "切回 Salt 完成修正", 16, ui.ink, true);
        title.setGravity(Gravity.CENTER);
        ui.cell(bar, title, 2.7f);
        ui.cell(bar, ui.button("完成", true, () -> close(true, true)), 1);
        ui.add(root, bar, 0);
        draft = new DraftEditor(this, ui, true, () -> {});
        draft.setBackgroundColor(ui.background);
        draft.setPrivateImeOptions(EDITOR);
        draft.setMinLines(3);
        draft.setMaxLines(6);
        ui.add(root, draft, 0);
        ui.activityInsets(this, root);
        setContentView(root);
        draft.requestFocus();
        DraftEditor.Draft retained = (DraftEditor.Draft) getLastNonConfigurationInstance();
        draft.display(retained == null ? session.saved.current() : retained);
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return draft == null ? null : draft.snapshot();
    }

    @Override protected void onResume() {
        super.onResume();
        if (session != null) session.complete = () -> close(true, false);
    }

    @Override protected void onPause() {
        if (session != null) {
            session.complete = null;
            if (isFinishing() && !session.ready) prepareReturn(false);
        }
        super.onPause();
    }

    @Override protected void onStop() {
        if (closing == session) closing = null;
        super.onStop();
    }

    private void prepareReturn(boolean accept) {
        session.edit = accept ? draft.snapshot() : null;
        session.ready = true;
        closing = session;
        MAIN.postDelayed(EXPIRE, 60_000);
    }

    private boolean canSwitch() {
        return checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean switchToSalt() {
        if (!canSwitch()) return false;
        String id = new ComponentName(this, VoiceIme.class).flattenToShortString();
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        if (manager.getEnabledInputMethodList().stream().noneMatch(ime -> id.equals(ime.getId()))) return false;
        try {
            return Settings.Secure.putString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD, id);
        } catch (SecurityException e) {
            Log.w("SaltAsr", "Could not switch back to voice input", e);
            return false;
        }
    }

    private void close(boolean accept, boolean switchKeyboard) {
        if (session != pending || session.ready) return;
        prepareReturn(accept);
        if (switchKeyboard && !switchToSalt()) {
            Toast.makeText(this, "请在原输入框切回 Salt 继续编辑", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
