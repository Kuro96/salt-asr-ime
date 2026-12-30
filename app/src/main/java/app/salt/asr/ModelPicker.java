package app.salt.asr;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.StringJoiner;
import java.util.function.Consumer;

final class ModelPicker {
    private final Context context;
    private final Ui ui;
    private final Consumer<ModelFiles.Pack> pickFile;
    private final ModelFiles.Selection selected;
    private final LinearLayout list;
    private final AlertDialog dialog;
    private final AlertDialog parent;

    ModelPicker(Context context, Ui ui, Consumer<ModelFiles.Pack> pickFile) {
        this(context, ui, pickFile, null);
    }

    private ModelPicker(Context context, Ui ui, Consumer<ModelFiles.Pack> pickFile, AlertDialog parent) {
        this.context = context;
        this.ui = ui;
        this.pickFile = pickFile;
        this.parent = parent;
        selected = ModelFiles.selected(context);
        list = ui.column();
        list.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(4));
        ScrollView scroll = new ScrollView(context);
        scroll.addView(list);
        dialog = new AlertDialog.Builder(context).setView(scroll)
                .setNegativeButton(parent == null ? "关闭" : "返回", null).create();
    }

    void showModels() {
        for (ModelFiles.Model model : ModelFiles.Model.values()) {
            ModelFiles.Pack pack = model.preferred(context);
            boolean ready = pack.ready(context);
            boolean active = ready && selected.model() == model;
            boolean separate = pack.language != null;
            String state = active ? "使用中" : ready ? "已安装" : "未安装";
            String detail = "";
            if (separate) {
                StringJoiner languages = new StringJoiner("、");
                for (ModelFiles.Pack file : model.files()) languages.add(file.language.title());
                detail = ready ? "默认语言：" + pack.language.title() : languages.toString();
            }
            LinearLayout actions = entry(separate ? model.title : pack.label, state, active, detail);
            if (separate) {
                action(actions, ready ? "管理文件" : "选择语言", !ready, model.title,
                        () -> new ModelPicker(context, ui, pickFile, dialog).showFiles(model));
            } else if (ready) {
                removeButton(actions, pack);
            } else {
                installButtons(actions, pack);
            }
            if (active) {
                if (Transcriber.canRelease()) control(actions, "释放", ModelControlService.RELEASE);
                if (!Transcriber.isPrewarmed()) {
                    control(actions, "预热（" + selected.engine(true).backend() + "）", ModelControlService.PREWARM);
                }
            } else if (ready) {
                useButton(actions, pack, "使用此模型");
            }
        }
        show("离线模型");
    }

    void showFiles(ModelFiles.Model model) {
        ModelFiles.Pack preferred = model.preferred(context);
        for (ModelFiles.Pack pack : model.files()) {
            boolean ready = pack.ready(context);
            boolean isDefault = ready && pack == preferred;
            String state = isDefault ? "默认语言" : ready ? "已安装" : "未安装";
            LinearLayout actions = entry(pack.label, state, isDefault, "");
            if (ready) {
                removeButton(actions, pack);
                if (selected.pack() != pack) {
                    useButton(actions, pack, selected.model() == model ? "设为默认语言" : "使用此语言");
                }
            } else {
                installButtons(actions, pack);
            }
        }
        show(model.title + " 模型文件");
    }

    private void show(String title) {
        ui.add(list, ui.text("下载源：" + ModelFiles.DOWNLOAD_HOST, 13, ui.secondary, false), 10);
        dialog.setTitle(title);
        dialog.show();
    }

    private void finish(Runnable action) {
        dialog.dismiss();
        if (parent != null) parent.dismiss();
        action.run();
    }

    private LinearLayout entry(String title, String state, boolean active, String detail) {
        if (list.getChildCount() > 0) {
            View line = new View(context);
            line.setBackgroundColor(ui.strip);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Ui.MATCH, ui.dp(1));
            params.topMargin = ui.dp(10);
            list.addView(line, params);
        }
        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = ui.text(title, 16, ui.ink, true);
        name.setPadding(0, 0, ui.dp(8), 0);
        header.addView(name, new LinearLayout.LayoutParams(0, Ui.WRAP, 1));
        header.addView(ui.text(state, 14, active ? ui.accent : ui.secondary, active));
        ui.add(list, header, 12);
        if (!detail.isEmpty()) ui.add(list, ui.text(detail, 14, ui.secondary, false), 3);
        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.END);
        ui.add(list, actions, 6);
        return actions;
    }

    private void action(LinearLayout row, String label, boolean primary, String target, Runnable run) {
        Button button = ui.actionButton(label, primary, run);
        button.setContentDescription(target + "，" + label);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        if (row.getChildCount() > 0) params.setMarginStart(ui.dp(8));
        row.addView(button, params);
    }

    private void installButtons(LinearLayout row, ModelFiles.Pack pack) {
        boolean resume = pack.partial(context).exists();
        if (resume) removeButton(row, pack);
        action(row, "导入", false, pack.title, () -> finish(() -> pickFile.accept(pack)));
        String label = resume ? "继续下载" : pack.activateOnInstall(context) ? "下载并使用" : "下载";
        action(row, label, true, pack.title, () -> finish(() -> ModelFiles.install(context, pack, null)));
    }

    private void useButton(LinearLayout row, ModelFiles.Pack pack, String label) {
        action(row, label, true, pack.title, () -> finish(() ->
                ModelFiles.select(context, new ModelFiles.Selection(pack, selected.mode()))));
    }

    private void control(LinearLayout row, String label, String command) {
        action(row, label, false, selected.model().title, () -> finish(() ->
                ModelControlService.request(context, command, true)));
    }

    private void removeButton(LinearLayout row, ModelFiles.Pack pack) {
        boolean ready = pack.ready(context);
        String label = ready ? "移除" : "清除下载";
        action(row, label, false, pack.title, () -> new AlertDialog.Builder(context)
                .setTitle(ready ? "移除模型文件？" : "清除下载？")
                .setMessage(pack.label + (!ready ? "\n删除未完成的下载。"
                        : pack.language != null ? "\n仅移除此语言的文件。" : "\n同时移除此模型的 CPU 和 GPU 缓存。"))
                .setNegativeButton("取消", null)
                .setPositiveButton(label, (d, which) -> finish(() -> ModelFiles.remove(context, pack)))
                .show());
    }
}
