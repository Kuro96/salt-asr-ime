package app.salt.asr;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private final Context context;
    final int background;
    final int surface;
    final int ink;
    final int secondary;
    final int accent;
    final int strip;
    final int toolbar;

    Ui(Context context) {
        this.context = context;
        boolean dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? 0xff191a1b : 0xfffafafa;
        surface = dark ? 0xff2e3032 : 0xffeceff1;
        strip = dark ? 0xff232527 : 0xffe4e7e9;
        ink = dark ? 0xfff1f2f3 : 0xff263238;
        secondary = dark ? 0xffbfc5c8 : 0xff56636a;
        accent = dark ? 0xff80d4ed : 0xff006f92;
        toolbar = dark ? 0xff26282a : 0xff35383a;
    }

    int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    RippleDrawable selectable(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x405e899e), new ColorDrawable(color), null);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        return view;
    }

    TextView text(String label, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    Button button(String label, boolean primary, Runnable action) {
        Button view = new Button(context);
        view.setAllCaps(false);
        view.setText(label);
        view.setTextSize(16);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine();
        view.setAutoSizeTextTypeUniformWithConfiguration(12, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        view.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{secondary, primary ? accent : ink}));
        view.setStateListAnimator(null);
        view.setBackground(selectable(primary ? strip : surface));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(3), 0, dp(3), 0);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    Button actionButton(String label, boolean primary, Runnable action) {
        Button button = button(label, primary, action);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(10));
        shape.setColor(primary ? accent : surface);
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(0x405e899e), shape, null);
        button.setBackground(new InsetDrawable(ripple, 0, dp(4), 0, dp(4)));
        button.setTextColor(primary ? background : accent);
        button.setAutoSizeTextTypeUniformWithConfiguration(12, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        button.setPadding(dp(10), 0, dp(10), 0);
        return button;
    }

    void add(LinearLayout column, View child, int marginTop) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(marginTop);
        column.addView(child, params);
    }

    void cell(LinearLayout row, View child, float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), weight);
        if (row.getChildCount() > 0) params.setMarginStart(dp(2));
        row.addView(child, params);
    }

    void activityInsets(Activity activity, View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets borders = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(borders.left, borders.top, borders.right, Math.max(borders.bottom, keyboard.bottom));
                return insets;
            });
        }
    }
}
