package app.salt.asr;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import java.text.BreakIterator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The field belongs to the panel. Only explicit submission changes the calling editor. */
@SuppressLint({"ViewConstructor", "AppCompatCustomView"})
final class DraftEditor extends EditText {
    private record Correction(int start, String word) {}

    // Keep corrections with the draft version that contains them. Edits elsewhere
    // shift their positions; replacing any part of a word drops that correction.
    private static List<Correction> afterEdit(List<Correction> previous, int start, int end, int delta) {
        List<Correction> kept = new ArrayList<>();
        for (Correction term : previous) {
            if (term.start + term.word.length() <= start) kept.add(term);
            else if (term.start >= end) kept.add(new Correction(term.start + delta, term.word));
        }
        return kept;
    }

    record Draft(String text, int start, int end, String ending, List<Correction> corrections) {
        private void addCorrection(List<Correction> kept, int at, String word) {
            String old = text.substring(start, end);
            if (!old.equals(word) && isTerm(old) && isTerm(word)) {
                kept.add(new Correction(at, word));
            }
        }

        Draft insert(String words, String newEnding, boolean learn) {
            String left = text.substring(0, start);
            String right = text.substring(end);
            if (start == text.length() && !words.isEmpty()) left += ending;
            if (!right.isEmpty() && !words.isEmpty()) {
                int last = words.length() - 1;
                if (".。!?！？".indexOf(words.charAt(last)) >= 0) words = words.substring(0, last);
            }
            if (needsSpace(left, words)) left += " ";
            String word = learn ? DictationPrefs.withoutEnding(words) : "";
            int cursor = left.length() + words.length();
            if (needsSpace(words, right)) words += " ";
            List<Correction> kept = afterEdit(corrections, start, end, left.length() + words.length() - end);
            if (learn) addCorrection(kept, left.length(), word);
            return new Draft(left + words + right, cursor, cursor, right.isEmpty() ? newEnding : ending, kept);
        }

        Draft revised(Draft edit, boolean learn) {
            if (text.equals(edit.text)) return new Draft(text, edit.start, edit.end, ending, corrections);
            // Only attribute a replacement to the original selection when
            // the surrounding text still matches. A cursor alone isn't a word.
            int right = edit.text.length() - (text.length() - end);
            if (!learn || start == end || right <= start || !edit.text.startsWith(text.substring(0, start))
                    || !edit.text.endsWith(text.substring(end))) return edit;
            List<Correction> kept = afterEdit(corrections, start, end, right - end);
            addCorrection(kept, start, edit.text.substring(start, right));
            return new Draft(edit.text, edit.start, edit.end, edit.ending, kept);
        }

        private static boolean needsSpace(String left, String right) {
            return !left.isEmpty() && !right.isEmpty()
                    && (Character.UnicodeScript.of(left.codePointBefore(left.length())) == Character.UnicodeScript.LATIN
                    || ".!?".indexOf(left.charAt(left.length() - 1)) >= 0)
                    && Character.UnicodeScript.of(right.codePointAt(0)) == Character.UnicodeScript.LATIN;
        }
    }

    record Saved(Draft current, List<Draft> history, Draft alternative, String currentLabel, String alternativeLabel) {}

    private final ArrayDeque<Draft> history = new ArrayDeque<>();
    private Draft before;
    private Draft range;
    private Draft alternative;
    private String ending = "";
    private List<Correction> corrections = Collections.emptyList();
    private String alternativeLabel;
    private String currentLabel;
    private boolean changed;
    private boolean previewShowing;
    private boolean selectionHeld;
    private boolean updating;
    private final GestureDetector panelTouches;
    private Runnable refresh;

    DraftEditor(Context context, Ui ui, boolean keyboard, Runnable refresh) {
        super(context);
        this.refresh = refresh;
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | (keyboard ? InputType.TYPE_TEXT_FLAG_CAP_SENTENCES : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        panelTouches = keyboard ? null : new GestureDetector(context, new PanelTouches());
        setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        setShowSoftInputOnFocus(keyboard);
        setSaveEnabled(false);
        setBackground(null);
        setGravity(Gravity.TOP | Gravity.START);
        setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(8));
        setTextSize(20);
        setTextColor(ui.ink);
        setHintTextColor(ui.secondary);
        setVerticalScrollBarEnabled(true);
        addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                if (!updating) {
                    if (before != null && !changed) remember(before);
                    remember(snapshot());
                    if (!corrections.isEmpty()) {
                        corrections = afterEdit(corrections, start, start + count, after - count);
                    }
                    if (start + count == s.length()) ending = "";
                    changed = true;
                }
            }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                if (!updating) refresh.run();
            }
        });
    }

    // A focusable text popup in an IME can cause the app to rebind its input
    // connection on dismissal. Keep selection inside the panel window.
    private final class PanelTouches extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent event) {
            return true;
        }

        @Override public boolean onSingleTapUp(MotionEvent event) {
            int at = getOffsetForPosition(event.getX(), event.getY());
            if (at < 0) return false;
            setSelection(at);
            return true;
        }

        @Override public void onLongPress(MotionEvent event) {
            int at = getOffsetForPosition(event.getX(), event.getY());
            if (!isFocusable() || at < 0) return;
            setSelection(at);
            edit("选词");
        }

        @Override public boolean onScroll(MotionEvent first, MotionEvent last, float dx, float dy) {
            int viewport = getHeight() - getTotalPaddingTop() - getTotalPaddingBottom();
            int bottom = Math.max(0, getLayout().getHeight() - viewport);
            scrollTo(0, Math.max(0, Math.min(bottom, getScrollY() + Math.round(dy))));
            return true;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (panelTouches == null) return super.onTouchEvent(event);
        if (!isFocusable() || getLayout() == null) return false;
        boolean handled = panelTouches.onTouchEvent(event);
        if (handled && event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        return handled;
    }

    @Override public boolean performClick() {
        boolean focused = panelTouches != null && requestFocus();
        return super.performClick() || focused;
    }

    @Override protected void onSelectionChanged(int start, int end) {
        super.onSelectionChanged(start, end);
        if (refresh == null || updating) return;
        if (before != null && previewShowing) selectionHeld = true;
        refresh.run();
    }

    Draft snapshot() {
        int a = Math.max(0, getSelectionStart());
        int b = Math.max(0, getSelectionEnd());
        return new Draft(getText().toString(), Math.min(a, b), Math.max(a, b), ending, corrections);
    }

    void display(Draft draft) {
        updating = true;
        ending = draft.ending;
        corrections = draft.corrections;
        Editable text = getText();
        int common = 0;
        while (common < text.length() && common < draft.text.length()
                && text.charAt(common) == draft.text.charAt(common)) common++;
        if (common > 0 && Character.isHighSurrogate(text.charAt(common - 1))) common--;
        text.replace(common, text.length(), draft.text, common, draft.text.length());
        setSelection(draft.start, draft.end);
        updating = false;
    }

    private void remember(Draft draft) {
        if (history.size() == 32) history.removeLast();
        history.push(draft);
    }

    Saved saveDraft() {
        return new Saved(snapshot(), new ArrayList<>(history), alternative, currentLabel, alternativeLabel);
    }

    void restoreDraft(Saved saved, Draft edit) {
        history.clear();
        history.addAll(saved.history);
        alternative = saved.alternative;
        currentLabel = saved.currentLabel;
        alternativeLabel = saved.alternativeLabel;
        before = range = null;
        Draft original = saved.current;
        if (edit == null) {
            display(original);
            return;
        }
        if (!original.text.equals(edit.text)) remember(original);
        display(original.revised(edit, DictationPrefs.get(getContext()).getBoolean(DictationPrefs.AUTO_LEARN, false)));
    }

    void resetDraft() {
        display(new Draft("", 0, 0, "", Collections.emptyList()));
        history.clear();
        before = range = alternative = null;
    }

    String speakLabel() {
        if (length() == 0) return "开始录音";
        if (hasSelection()) return "改说";
        return getSelectionEnd() < length() ? "插入语音" : "继续说";
    }

    void begin(boolean replaceAll) {
        if (before != null) return;
        before = snapshot();
        range = replaceAll ? new Draft(before.text, 0, before.text.length(), "", Collections.emptyList()) : before;
        changed = false;
        previewShowing = selectionHeld = false;
    }

    void updateSpeech(DictationPrefs.Output output, boolean complete) {
        boolean learn = complete && range == before && range.start != range.end
                && DictationPrefs.get(getContext()).getBoolean(DictationPrefs.AUTO_LEARN, false);
        Draft corrected = range.insert(output.corrected(), output.ending(), learn);
        if (!complete) {
            if (!changed && !selectionHeld) {
                display(corrected);
                previewShowing = true;
            }
            return;
        }
        if (!changed) remember(before);
        if (changed || selectionHeld) {
            // Keep the text and cursor the user is working on together.
            alternative = corrected;
            alternativeLabel = "整句";
            currentLabel = changed ? "改稿" : "预览";
        } else {
            display(corrected);
            alternative = output.corrected().equals(output.original()) ? null : range.insert(output.original(), "", learn);
            alternativeLabel = "原文";
            currentLabel = "纠错";
        }
        before = range = null;
    }

    private static boolean isTerm(String text) {
        return text.length() <= 32 && text.matches("[\\p{L}\\p{N}][\\p{L}\\p{N}._+-]*");
    }

    List<String> correctedWords() {
        List<String> words = new ArrayList<>();
        for (Correction term : corrections) words.add(term.word);
        return words;
    }

    void revertSpeech() {
        if (before != null && !changed) display(before);
        before = range = null;
    }

    void keepPreview() {
        if (!changed) remember(before);
        before = range = alternative = null;
    }

    String alternative() {
        return alternative == null ? null : alternativeLabel;
    }

    void swap() {
        Draft active = snapshot();
        display(alternative);
        alternative = active;
        String old = currentLabel;
        currentLabel = alternativeLabel;
        alternativeLabel = old;
        refresh.run();
    }

    boolean canUndo() {
        return !history.isEmpty();
    }

    void replaceSelection(String value) {
        requestFocus();
        Draft draft = snapshot();
        getText().replace(draft.start, draft.end, value);
        setSelection(draft.start + value.length());
    }

    void edit(String key) {
        requestFocus();
        Draft draft = snapshot();
        int start = draft.start;
        int end = draft.end;
        String text = draft.text;
        switch (key) {
            case "撤销" -> {
                if (!history.isEmpty()) {
                    display(history.pop());
                    alternative = null;
                    refresh.run();
                }
            }
            case "全选" -> selectAll();
            case "选词" -> {
                if (text.isEmpty()) return;
                BreakIterator words = BreakIterator.getWordInstance();
                words.setText(text);
                int at = start == text.length() ? text.offsetByCodePoints(start, -1) : start;
                int right = words.following(at);
                setSelection(words.previous(), right);
            }
            default -> {
                String value = switch (key) {
                    case "退格" -> "";
                    case "空格" -> " ";
                    case "换行" -> "\n";
                    default -> key;
                };
                if (value.isEmpty() && start == end) {
                    if (start == 0) return;
                    start = text.offsetByCodePoints(start, -1);
                }
                getText().replace(start, end, value);
                setSelection(start + value.length());
            }
        }
    }
}
