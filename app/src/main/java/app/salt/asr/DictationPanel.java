package app.salt.asr;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor")
final class DictationPanel extends LinearLayout implements DictationSession.Listener {
    interface Actions {
        void start();
        void stop();
        void discard();
        void cancel();
        void pickKeyboard();
        void settings();
        void language();
        void submit(String text, boolean enter);
    }

    private enum State { READY, SETUP, NO_EDITOR, UNAVAILABLE, STARTING, LISTENING, RECOGNIZING, REVIEW, ERROR }

    private final Ui ui;
    private final Actions actions;
    private final boolean activity;
    private final Button language;
    private final ScrollView languages;
    private String languageName;
    private final TextView status;
    private final ProgressBar meter;
    private final Levels levels;
    private final DraftEditor draft;
    private final LinearLayout editing;
    private final Button more;
    private final Button undo;
    private final LinearLayout tools;
    private final Button compare;
    private final Button keep;
    private final Button enter;
    private final Button manual;
    private final Button correct;
    private final Button record;
    private final Button submit;
    private State state;
    private long stoppedAt;
    private int elapsed;
    private Microphone.Input input;
    private boolean inputChanged;
    private boolean partial;
    private Runnable standalone;

    DictationPanel(Context context, String submitLabel, Actions actions, Runnable correctDraft) {
        super(context);
        this.actions = actions;
        activity = correctDraft == null;
        ui = new Ui(context);
        setOrientation(VERTICAL);
        setFocusableInTouchMode(true);
        setBackgroundColor(ui.background);
        if (!activity && Build.VERSION.SDK_INT >= 30) {
            setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, 0, bars.right, bars.bottom);
                return insets;
            });
        }

        LinearLayout header = ui.row();
        header.setBackgroundColor(ui.strip);
        language = ui.button("", true, () -> {
            if (languagesOpen()) {
                closeLanguages();
                updateButtons();
            } else {
                actions.language();
            }
        });
        ui.cell(header, language, 1);
        status = ui.text("语音输入", 16, ui.ink, true);
        status.setGravity(Gravity.CENTER);
        status.setSingleLine();
        status.setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        ui.cell(header, status, 2.7f);
        more = ui.button("设置", true, this::more);
        ui.cell(header, more, 1);
        ui.add(this, header, 0);
        meter = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        meter.setMax(100);
        meter.setProgressTintList(ColorStateList.valueOf(ui.accent));
        meter.setIndeterminateTintList(ColorStateList.valueOf(ui.accent));
        addView(meter, new LayoutParams(Ui.MATCH, ui.dp(8)));
        languages = new ScrollView(context);
        languages.setVisibility(GONE);
        addView(languages, new LayoutParams(Ui.MATCH, 0, 1));
        draft = new DraftEditor(context, ui, activity, this::updateButtons);
        addView(draft, new LayoutParams(Ui.MATCH, 0, 1));
        levels = new Levels(context, ui);
        addView(levels, new LayoutParams(Ui.MATCH, ui.dp(72)));

        editing = ui.column();
        tools = ui.row();
        key(tools, "全选");
        ui.cell(tools, ui.button("粘贴", false, this::paste), 1);
        key(tools, "换行");
        ui.cell(tools, ui.button("重录", false, () -> begin(true)), 1);
        compare = ui.button("", true, draft::swap);
        ui.cell(tools, compare, 1);
        ui.cell(tools, ui.button("设置", false, actions::settings), 1);
        tools.setVisibility(GONE);
        ui.add(editing, tools, 0);
        LinearLayout punctuation = ui.row();
        undo = key(punctuation, "撤销");
        for (String label : new String[]{"，", "。", "？", "空格", "退格"}) key(punctuation, label);
        ui.add(editing, punctuation, 2);
        ui.add(this, editing, 0);

        LinearLayout controls = ui.row();
        Button cancel = ui.button(activity ? "取消" : "返回", false, actions::cancel);
        if (!activity) cancel.setOnLongClickListener(view -> {
            actions.pickKeyboard();
            return true;
        });
        ui.cell(controls, cancel, 1);
        record = ui.button("", true, this::record);
        keep = ui.button("用这版", true, this::keepPreview);
        submit = ui.button(submitLabel, true, () -> submit(false));
        enter = ui.button("上屏↵", true, () -> submit(true));
        enter.setContentDescription("上屏后回车");
        manual = ui.button(activity ? "键盘输入" : "粘贴", false, activity ? this::type : this::paste);
        correct = activity ? null : ui.button("修正", true, correctDraft);
        ui.cell(controls, record, 1.1f);
        ui.cell(controls, keep, 1.1f);
        if (correct != null) ui.cell(controls, correct, 1);
        ui.cell(controls, submit, 1.1f);
        ui.cell(controls, manual, 1.1f);
        if (!activity) ui.cell(controls, enter, 1.1f);
        ui.add(this, controls, 2);
    }

    private void type() {
        render(State.REVIEW, "编辑文字", "输入文字");
        if (draft.requestFocus()) {
            getContext().getSystemService(InputMethodManager.class)
                    .showSoftInput(draft, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void paste() {
        ClipData clip = getContext().getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
        if (text == null || text.length() == 0) {
            showMessage("剪贴板没有文字");
            return;
        }
        if (state == State.READY || state == State.ERROR) render(State.REVIEW, "编辑文字", "");
        draft.replaceSelection(text.toString());
    }

    private static final class Levels extends View {
        private final int[] values = new int[40];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Levels(Context context, Ui ui) {
            super(context);
            setContentDescription("麦克风音量");
            paint.setColor(ui.accent);
            paint.setStrokeWidth(ui.dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void sample(int volume) {
            System.arraycopy(values, 1, values, 0, values.length - 1);
            values[values.length - 1] = volume;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float step = Math.min(getWidth() * .8f / values.length, paint.getStrokeWidth() * 3);
            float x = (getWidth() - step * (values.length - 1)) / 2;
            float mid = getHeight() * .4f;
            for (int value : values) {
                float half = Math.max(1f, mid * .85f * value / 100);
                canvas.drawLine(x, mid - half, x, mid + half, paint);
                x += step;
            }
        }
    }

    private Button key(LinearLayout row, String label) {
        Button button = ui.button(label, false, () -> draft.edit(label));
        ui.cell(row, button, 1);
        return button;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        if (!activity) {
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            int height = ui.dp(landscape ? 260 : 314) + getPaddingBottom();
            heightSpec = MeasureSpec.makeMeasureSpec(resolveSize(height, heightSpec), MeasureSpec.EXACTLY);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    void setLanguage(String name) {
        languageName = name;
        language.setText(name);
    }

    private boolean languagesOpen() {
        return languages.getVisibility() == VISIBLE;
    }

    private void closeLanguages() {
        if (!languagesOpen()) return;
        languages.setVisibility(GONE);
        languages.removeAllViews();
        language.setText(languageName);
    }

    void chooseLanguage(List<DictationPrefs.Language> choices, String selected,
                        Consumer<DictationPrefs.Language> listener) {
        // A focusable popup can restart the underlying editor when it closes.
        LinearLayout list = ui.column();
        for (DictationPrefs.Language choice : choices) {
            boolean active = choice.tag().equals(selected);
            Button button = ui.button((active ? "✓  " : "") + choice.title(), active, () -> {
                closeLanguages();
                if (!active) listener.accept(choice);
                updateButtons();
            });
            ui.add(list, button, 1);
        }
        if (choices.size() <= 1) {
            ui.add(list, ui.text("在设置 → 模型文件中添加其他语言", 14, ui.secondary, false), 4);
        }
        languages.addView(list);
        languages.scrollTo(0, 0);
        languages.setVisibility(VISIBLE);
        language.setText("收起");
        updateButtons();
    }

    void reset(boolean allowed) {
        draft.resetDraft();
        partial = false;
        if (!allowed) {
            render(State.UNAVAILABLE, "无法听写", "此输入框不支持语音输入");
        } else if (!ModelFiles.ready(getContext())) {
            render(State.SETUP, "未安装模型", "请在设置中下载或导入离线模型");
        } else if (!activity && getContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            render(State.SETUP, "未授权麦克风", "请在设置中允许使用麦克风");
        } else {
            render(State.READY, "语音输入", getContext().getString(R.string.record_limit, DictationSession.LIMIT_SECONDS));
        }
    }

    boolean ready() {
        return state == State.READY;
    }

    boolean reviewing() {
        return state == State.REVIEW;
    }

    void noEditor(Runnable standalone) {
        this.standalone = standalone;
        draft.resetDraft();
        partial = false;
        render(State.NO_EDITOR, "未连接输入框", "点选上方输入框，或独立听写后复制文字。");
    }

    boolean hasDraft() {
        return draft.length() > 0;
    }

    DraftEditor.Saved saveDraft() {
        return draft.saveDraft();
    }

    void restoreDraft(DraftEditor.Saved saved, DraftEditor.Draft edit) {
        draft.restoreDraft(saved, edit);
        partial = false;
        render(State.REVIEW, "检查文字", "内容为空");
    }

    void confirmWords() {
        DictationPrefs.remember(getContext(), draft.correctedWords());
    }

    private boolean busy() {
        return state == State.STARTING || state == State.LISTENING || state == State.RECOGNIZING;
    }

    private void render(State next, String title, String hint) {
        closeLanguages();
        tools.setVisibility(GONE);
        if (state != next) {
            for (Button button : new Button[]{record, more, keep, submit, enter}) {
                button.cancelPendingInputEvents();
                button.setPressed(false);
            }
        }
        state = next;
        status.setText(title);
        status.setTextColor(next == State.LISTENING ? ui.accent : ui.ink);
        draft.setHint(hint);
        meter.setVisibility(busy() ? VISIBLE : INVISIBLE);
        meter.setIndeterminate(next != State.LISTENING);
        meter.setContentDescription(next == State.LISTENING ? "麦克风音量" : title);
        setKeepScreenOn(busy());
        language.setEnabled(next != State.STARTING && next != State.RECOGNIZING);
        removeCallbacks(tick);
        if (next == State.RECOGNIZING) post(tick);
        updateButtons();
    }

    private void updateButtons() {
        if (state == null) return;
        boolean canEdit = partial || !busy() && (hasDraft() || draft.canUndo() || state == State.REVIEW);
        boolean choosing = languagesOpen();
        draft.setVisibility(choosing ? GONE : VISIBLE);
        levels.setVisibility(!choosing && state == State.LISTENING && !partial ? VISIBLE : GONE);
        draft.setGravity(!hasDraft() && !canEdit ? Gravity.CENTER : Gravity.TOP | Gravity.START);
        draft.setFocusableInTouchMode(canEdit);
        draft.setFocusable(canEdit);
        if (!activity && !choosing && canEdit && !draft.hasFocus()) draft.requestFocus();
        editing.setVisibility(!choosing && canEdit ? VISIBLE : GONE);
        undo.setEnabled(!busy() && draft.canUndo());
        compare.setVisibility(draft.alternative() == null ? GONE : VISIBLE);
        compare.setText(draft.alternative());
        more.setText(busy() ? "放弃" : canEdit && !choosing
                ? tools.getVisibility() == VISIBLE ? "收起" : "更多" : "设置");
        record.setVisibility(state == State.UNAVAILABLE ? GONE : VISIBLE);
        record.setEnabled(state != State.STARTING && state != State.RECOGNIZING);
        record.setText(switch (state) {
            case NO_EDITOR -> "独立听写";
            case SETUP -> "打开设置";
            case STARTING -> "准备中";
            case LISTENING -> "停止";
            case RECOGNIZING -> "识别中";
            case ERROR -> hasDraft() ? draft.speakLabel() : "重试";
            default -> draft.speakLabel();
        });
        boolean review = !choosing && canEdit && !busy();
        if (correct != null) correct.setVisibility(review ? VISIBLE : GONE);
        keep.setVisibility(busy() && !choosing && partial ? VISIBLE : GONE);
        keep.setEnabled(hasDraft());
        submit.setVisibility(review ? VISIBLE : GONE);
        manual.setVisibility(review || keep.getVisibility() == VISIBLE ? GONE :
                !choosing && (state == State.READY || state == State.ERROR) ? VISIBLE : INVISIBLE);
        boolean enabled = review && !draft.getText().toString().trim().isEmpty();
        submit.setEnabled(enabled);
        enter.setVisibility(review ? VISIBLE : INVISIBLE);
        enter.setEnabled(enabled);
        if (!canEdit) {
            record.setBackground(ui.selectable(record.isEnabled() ? ui.accent : ui.strip));
            record.setTextColor(record.isEnabled() ? ui.background : ui.secondary);
        } else {
            record.setBackground(ui.selectable(ui.strip));
            record.setTextColor(record.isEnabled() ? ui.ink : ui.secondary);
            Button primary = activity ? submit : enter;
            primary.setBackground(ui.selectable(enabled ? ui.accent : ui.strip));
            primary.setTextColor(enabled ? ui.background : ui.secondary);
        }
    }

    private void record() {
        switch (state) {
            case NO_EDITOR -> standalone.run();
            case LISTENING -> actions.stop();
            case SETUP -> actions.settings();
            case READY, REVIEW, ERROR -> begin(false);
            default -> { }
        }
    }

    private void begin(boolean replaceAll) {
        draft.begin(replaceAll);
        actions.start();
    }

    private void more() {
        if (busy()) {
            actions.discard();
            discardRecording();
        } else if (editing.getVisibility() == VISIBLE) {
            tools.setVisibility(tools.getVisibility() == VISIBLE ? GONE : VISIBLE);
            updateButtons();
        } else {
            actions.settings();
        }
    }

    private void keepPreview() {
        if (!busy() || !partial) return;
        actions.discard();
        draft.keepPreview();
        partial = false;
        render(State.REVIEW, "检查文字", "");
    }

    private void submit(boolean withEnter) {
        if (busy() || !submit.isEnabled() || (withEnter && activity)) return;
        String text = draft.getText().toString();
        if (!text.trim().isEmpty()) actions.submit(text, withEnter);
        else showMessage("内容为空");
    }

    void discardRecording() {
        if (!busy()) return;
        draft.revertSpeech();
        partial = false;
        if (hasDraft()) render(State.REVIEW, "检查文字", "");
        else reset(true);
    }

    @Override public void starting() {
        draft.begin(false);
        partial = false;
        inputChanged = false;
        render(State.STARTING, "正在打开麦克风", "麦克风就绪后请说话");
    }

    @Override public void connectingHeadset() {
        status.setText("正在连接蓝牙耳机…");
    }

    @Override public void listening(Microphone.Input input) {
        this.input = input;
        Arrays.fill(levels.values, 0);
        render(State.LISTENING, "正在录音", "请说话");
        elapsed = -1;
        level(0, 0);
    }

    @Override public void level(int deciseconds, int level) {
        if (state != State.LISTENING) return;
        if (partial) meter.setProgress(level);
        else {
            levels.sample(level);
            meter.setProgress(deciseconds * 10 / DictationSession.LIMIT_SECONDS);
        }
        int seconds = deciseconds / 10;
        if (elapsed == seconds) return;
        elapsed = seconds;
        String source = switch (input.source()) {
            case HEADSET -> "耳机录音";
            case PHONE -> "手机录音";
            case EXTERNAL -> "外接麦克风录音";
            case UNKNOWN -> "正在录音";
        };
        if (input.fallback() && seconds < 2) {
            status.setText(input.source() == Microphone.Source.PHONE
                    ? "耳机麦克风不可用，已切换至手机" : "蓝牙耳机不可用，" + source);
        } else {
            status.setText(String.format(Locale.ROOT, "%s  %02d / %d 秒", source, seconds, DictationSession.LIMIT_SECONDS));
        }
        if (!partial) draft.setHint(Transcriber.isLoading() ? "正在加载模型，可以继续说" : "请说话");
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long seconds = (SystemClock.elapsedRealtime() - stoppedAt) / 1000;
            String stage = Transcriber.isLoading() ? "加载模型" : "正在识别";
            status.setText(getResources().getString(R.string.recognizing, stage, seconds));
            postDelayed(this, 1000);
        }
    };

    @Override public void recognizing(boolean inputChanged) {
        this.inputChanged = inputChanged;
        if (state == State.RECOGNIZING) return;
        stoppedAt = SystemClock.elapsedRealtime();
        render(State.RECOGNIZING, "正在识别", "录音已结束");
    }

    @Override public void preview(DictationPrefs.Output output) {
        draft.updateSpeech(output, false);
        partial = true;
        updateButtons();
    }

    @Override public void result(DictationPrefs.Output output) {
        draft.updateSpeech(output, true);
        partial = false;
        render(State.REVIEW, inputChanged ? "麦克风已切换，可继续说" : "检查文字", "内容为空");
    }

    @Override public void failed(String message) {
        draft.revertSpeech();
        partial = false;
        render(State.ERROR, hasDraft() ? message : "听写失败", message);
    }

    void showMessage(String message) {
        status.setText(message);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
