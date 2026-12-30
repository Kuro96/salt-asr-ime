# 键盘与应用接入

要把文字直接写入当前输入框，请使用系统语音输入法。需要在应用里接收一段文字时，使用[独立听写](#从应用调用听写)。

## 同文语音键

1. 按[快速开始](../README.md#快速开始)在系统中启用 Salt。
2. 打开同文（Trime）**常规 → 首选语音输入法**，选择 **Salt 语音输入**。如果列表里没有 Salt，确认已启用后重新打开同文设置。
3. 在输入框中试用语音键或长按空格。切到 Salt 后听写，点 **上屏** 写回原输入框。

### 给空格键添加长按操作

使用 `trime.yaml` 主题的 `default`、`qwerty0` 或 `qwerty` 布局时，可将 [trime.custom.yaml](../integrations/trime/trime.custom.yaml) 放入同文用户资料目录。如果已有这个文件，将对应布局的键值合并到现有 `patch:` 下。

部署前核对 `preset_keyboards/<布局>/keys` 中空格键的索引。示例里的 `@43` 或 `@33` 取决于布局。确认后重新部署。单击仍输入空格，长按触发 `VOICE_ASSIST`。

自定义主题可以直接为目标按键添加 `long_click: VOICE_ASSIST`，或在 `keys` 列表中添加专用键：

```yaml
- {label: "语音", click: VOICE_ASSIST}
```

## 从应用调用听写

| 调用方式 | 文字去向 |
| --- | --- |
| 切换到系统 `voice` 输入法子类型 | Salt 在确认上屏时通过 `InputConnection` 写入当前输入框。 |
| 以接收结果的方式启动 `android.speech.action.RECOGNIZE_SPEECH` | 用户点 **确定** 后，从 `RecognizerIntent.EXTRA_RESULTS` 读取文字。可用 `RecognizerIntent.EXTRA_LANGUAGE` 指定本次识别语言。TinyASR 优先使用已安装的对应文件，缺少该语言时使用默认语言。 |
| 只打开独立听写界面 | 用户点 **复制并返回** 后，在原输入框粘贴。 |

只支持打开应用的快捷键可使用以下显式 Intent：

```text
intent:#Intent;component=app.salt.asr/.DictationActivity;action=app.salt.asr.action.DICTATE;end
```

## 控制模型

键盘或其他应用可向 `app.salt.asr/.ModelControlActivity` 发送显式 Intent。下面是对应的 ADB 命令：

```sh
# 预热
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.PREWARM

# 查询状态
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.STATUS

# 释放
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.RELEASE
```

预热和释放会立即提示模型、计算设备和正在执行的操作。模型操作与识别依次执行，可用 `STATUS` 查看完成情况和本进程最近一次释放的原因。查询不会加载模型或延长保留时间。参见[计算设备和预热](configuration.md#计算设备和预热)。
