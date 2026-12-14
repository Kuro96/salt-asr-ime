# Salt 语音输入

安卓离线语音输入法。从常用键盘切到 Salt，等面板开始录音后说话。停顿或点 **停止** 结束录音。检查文字后，点 **上屏** 写入当前输入框，或点右下角的 **上屏↵** 写入后再回车。点 **返回** 或按系统返回键可取消。

## 首次设置

适用于 Android 9（API 28）及以上的 64 位 ARM 或 x86 设备。

1. 安装 APK，打开 **Salt 语音输入**。
2. 在 **离线模型** 中选 **0.6B** 或 **1.7B**，点 **下载并使用**。点 **麦克风** 授权。
3. 点 **启用语音输入法**，在系统设置中启用 Salt。点 **切换键盘** 选日常使用的键盘。
4. 点 **测试输入**，在输入框中用键盘的语音键或系统输入法选择器切到 Salt。右上角的 **听写** 可单独录音、用常用键盘编辑，再复制并返回。

## 说话和改字

1. 录音时，面板显示收音设备、计时和麦克风音量。长句会分段更新草稿，前后两段无法可靠衔接时重新识别整段。冷启动、短句或解码较慢时，可能只来得及显示整句。
2. 点草稿移动光标，长按选词。点 **修正** 用常用键盘改字，点 **改说** 重新说出选中的词。光标在中间时点 **插入语音**，在末尾时点 **继续说**。**更多** 中有全选、粘贴、草稿换行和重录。
3. 预览时可加标点、删除选区。点 **用这版** 停在眼前的草稿。选词或手改后整句识别才完成时，点 **更多 → 整句** 查看结果，点 **预览** 或 **改稿** 切回来。**撤销** 可退回上一次改动。
4. **上屏** 和 **上屏↵** 都会替换目标输入框的选区。**上屏↵** 在输入框允许用发送代替回车时执行一次发送，否则由应用处理回车，多行框通常会换行。点 **放弃** 取消本段录音或识别。

在独立听写里，点草稿可调出常用键盘。放弃录音或没有检测到语音时，可点 **键盘输入** 直接打字。点 **复制并返回** 后，在原输入框粘贴。

## 用常用键盘修正草稿

在语音面板点 **修正**，底部编辑窗口会带上全文和选区。直接打字替换选中的词，或在光标处插入文字。点 **完成** 保留改稿，点 **取消** 保留原稿。回到 Salt 后可以继续听写，也可以点一次 **撤销** 撤回这次修改。确认上屏后，文字才会写进原应用。

在修正窗口里按常用键盘的语音键，就能带着改稿回到 Salt。点 **完成** 或 **取消** 后想自动返回，可以用 ADB 授予 Salt 写入安全设置的权限。此权限允许修改多项系统设置，Salt 在修正窗口用它将当前输入法切回自己。

```sh
adb shell pm grant app.salt.asr android.permission.WRITE_SECURE_SETTINGS
```

要撤销授权，将命令中的 `grant` 换成 `revoke`。未授权时，点 **完成** 或 **取消** 后请在一分钟内从原输入框切回 Salt。

## 用蓝牙耳机听写

在手机蓝牙设置中连接耳机，确认它可用于通话。打开 **Salt 语音输入 → 听写 → 优先使用蓝牙耳机麦克风**。这个本机开关默认关闭，关闭时由系统选择麦克风。

看到 **正在连接蓝牙耳机…** 时先稍等，看到 **耳机录音** 再说话。连接失败时，Salt 会尝试切回手机并显示实际收音设备。只连接了音乐播放时，也可能使用手机收音。

连接期间可点 **放弃**。录音过程中如果耳机断开，Salt 会先识别已收到的语音，检查文字后可点 **继续说**。录音期间音乐可能暂停或音质发生变化，停录后 Salt 会释放耳机通话通道。

## 切换后看不到语音面板

- 显示 **未连接输入框**：点回要输入的位置。取得连接后可开始录音。也可点 **独立听写**，结束后复制并返回原应用粘贴。
- 切换后一直没有面板：打开 Salt，查看 **测试输入** 下的「上次切入」时间和阶段。时间没更新时，核对系统是否启用 Salt、原键盘首选的语音输入法是否为 Salt。时间更新了则可根据阶段区分连接、显示和上屏问题。
- 出现 **未授权麦克风** 或 **未安装模型** 时点 **打开设置**。密码框请使用普通键盘。

## 选择模型和计算设备

| Qwen3-ASR | 文件大小 | 手动下载 |
| --- | ---: | --- |
| 0.6B（默认） | 960 MB | [qwen3_asr_0.6b_5s_i8.litertlm](https://hf-mirror.com/litert-community/Qwen3-ASR-0.6B/resolve/5028edc410addd0f9cf0b35a58a38aeb8bea4604/qwen3_asr_0.6b_5s_i8.litertlm) |
| 1.7B | 2.70 GB | [Qwen3-ASR-1.7B-15s.litertlm](https://hf-mirror.com/litert-community/Qwen3-ASR-1.7B/resolve/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c/Qwen3-ASR-1.7B-15s.litertlm) |

应用内从 HF-Mirror 下载，传输中断后可继续下载。手动下载时，在 **离线模型** 中点对应规格 → **导入文件**，选择上表中的 `.litertlm` 文件。安装时校验 SHA-256，权重保存在应用私有目录。两款可以同时安装，点已安装的另一款 → **使用此模型** 即可切换。

**计算设备** 默认选 **自动加载用 CPU，手动预热用 GPU**。直接听写时用 CPU。手动预热完成后，每次听写都沿用 GPU；释放后，下次直接听写又用 CPU。也可以选 **始终用 CPU** 或 **始终用 GPU**。

GPU 需要手机支持 OpenCL。1.7B 的音频编码使用 CPU，选择 GPU 可加速后续文字解码。首次加载会为所选模型和设备建立缓存。切换模型或计算设备后，当前听写按开始时的选择完成，下一次听写使用新选择。

## 模型预热、释放和状态查询

检测到人声时开始加载模型。听写结束后，切回常用键盘或离开输入框仍可复用模型。单次听写后保留 60 秒，期间再次听写则从每次结束起保留 3 分钟。省电模式下保留 30 秒。熄屏、进入省电模式或内存紧张时会优先释放普通空闲模型。系统冻结进程时，释放可能推迟到进程恢复。

需要提前准备时，在 **离线模型** 中选择使用中的规格，点 **预热模型**。手动预热会保留模型，直到主动释放、切换计算设备或模型、移除模型或系统回收进程。**释放模型** 释放内存，**移除模型** 删除该规格的权重和缓存。

外部应用可用显式 Intent 启动 `app.salt.asr/.ModelControlActivity`，指定以下 action。预热和释放会立即显示提示，例如「0.6B · GPU · 正在预热」或「0.6B · GPU · 正在释放」。实际操作与识别串行执行，完成情况可用 `STATUS` 查看。查询会显示当前状态和本进程上次释放模型的原因（如有），不触发加载，也不延长模型保留时间。

```sh
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.PREWARM
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.RELEASE
adb shell am start -n app.salt.asr/.ModelControlActivity -a app.salt.asr.action.STATUS
```

## 从其他键盘调用

Salt 声明系统的 `voice` 输入法子类型，用当前 `InputConnection` 上屏。长按 **返回** 打开系统输入法选择器。键盘收起后，也可从 **Salt 语音输入 → 切换键盘** 选择原键盘。

- 在支持 `VOICE_ASSIST` 的 Trime 中，打开 **常规 → 首选语音输入法**，选择 **Salt 语音输入**。若列表里没有 Salt，先启用 Salt，再重新打开 Trime 设置。
- 使用 `trime.yaml` 主题时，先试试长按空格。若 `default`、`qwerty0` 或 `qwerty` 布局缺少语音入口，可将 [`trime.custom.yaml`](integrations/trime/trime.custom.yaml) 放入 Trime 用户资料目录。若已有此文件，把对应布局的键值合并到现有 `patch:` 下。确认按键索引指向空格键后重新部署。
- 自定义主题可给已有按键加 `long_click: VOICE_ASSIST`，或添加一个专用键。按键索引取决于主题布局。部署主题后使用，例如：

  ```yaml
  # 放入当前使用的 preset_keyboards/<布局>/keys 列表
  - {label: "语音", click: VOICE_ASSIST}
  ```

- 支持启动外部语音界面的调用方也可用 `android.speech.action.RECOGNIZE_SPEECH`，通过活动结果读取 `RecognizerIntent.EXTRA_RESULTS`。
- 只支持打开应用的调用方可用显式 Intent：`intent:#Intent;component=app.salt.asr/.DictationActivity;action=app.salt.asr.action.DICTATE;end`。独立听写可用 **复制并返回**，再在原输入框粘贴。

## 设置和共享配置

聊天时可在 **标点** 选择 **末尾不加标点**。例如「我到了。你在哪？」显示为「我到了。你在哪」。续说时会恢复句间标点。手动补上的标点随草稿提交。

点 **共享配置目录** 选择独立文件夹，例如 `SaltASR/`。已有文件优先，缺少的文件从当前设置导出。此后用文本编辑器修改文件，点 **共享配置目录 → 重新加载**，下一次听写生效。启动进程时也会在后台读取一次。遇到错误，设置页显示原因，继续使用上次有效配置。**恢复本机设置** 回到选择目录前的本机配置和词表。

`config.yaml` 使用 UTF-8，每行一个键值，下面五项均需填写。语言填写 `auto` 或语言代码，如 `zh`、`yue`、`en`、`ja`。

```yaml
language: auto
punctuation: trim_end  # keep 保留 / trim_end 末尾不加 / none 去掉标点
auto_start: true
auto_stop: true
return_to_keyboard: true
```

- **`hotwords.txt`**：一行一个，每个最多 32 字。按文件顺序选入最多 16 条、合计 160 字。点 **热词** 查看实际采用的词。写入 `USB 3.0` 后，可将「USB三点零」规范为 `USB 3.0`。
- **`corrections.txt`**（可选）：一行一条，例如 `输入发 => 输入法`。匹配后在本机替换，从左到右、同一位置优先长词；拉丁字母不区分大小写并按词边界匹配。右侧留空可删除匹配文字。点 **更多** 可切换 **原文** 和 **纠错**。
- **上屏后自动记住改说或修正的词**：默认关闭。开启后，选中一个词，点 **改说** 或 **修正** 替换它。上屏成功后，仍在草稿中的新词会加入本机热词。用键盘修正时，若只在光标处插字，或同时改了选区外的文字，这次修改只更新草稿。关闭后停止新增；在 **热词 → 已记住的词** 查看或清除最近 16 个词。手写词表优先。
- **识别语言**：面板左上角临时选择。长期使用的语言在设置或 `config.yaml` 中指定。
- **录音**：每次最长 25 秒。开启 **说完自动停止录音** 时，停顿约 0.2 秒就开始尝试识别结尾，检测到约 1.2 秒静音后再判断是否停录。想立即结束时点 **停止**。设置中可分别关闭自动开始、停顿结束和上屏后切回键盘。密码框使用普通键盘。
- **仅识别最先说话的人**：本机开关，默认关闭。开启后请先独自说一小句。听写会用开头的人声作参考，把判断为其他人的声音当作静音。开启 **说完自动停止录音** 时，旁人接话也会按你的停顿收尾。每次录音重新判断，结束后丢弃声纹。第一句话太短、声音相近或多人同时说话时可能误判。

## 构建

在 Linux x86‑64 上准备 JDK 17 或 21、Android SDK Platform 35、Build Tools 35.0.0、NDK r28c、Bazel 7.6.1、Bash、curl、tar 和 GNU coreutils。将 `bazel` 加入 `PATH`。

```sh
export ANDROID_HOME=/path/to/android-sdk
export LITERT_NDK=/path/to/android-ndk-r28c
./gradlew :app:assembleDebug :app:lintDebug
```

`native/build-litert.sh` 下载固定版本的 LiteRT-LM，校验源码 SHA-256，为 `arm64-v8a` 和 `x86_64` 编译 JNI 库。源码和 Bazel 缓存默认放在 `~/.cache/salt-asr-work/omni`，可通过 `SALT_LITERT_BUILD` 指定其他目录，用 `SALT_JOBS` 调整并行数。APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`，包含 Silero VAD、[3D-Speaker CAM++](https://www.modelscope.cn/models/iic/speech_campplus_sv_zh_en_16k-common_advanced) 和运行它们的 ONNX Runtime。听写模型在设备上单独安装。

参见 [从语音键到上屏](docs/voice-interaction.md) 和 [端侧多语言 ASR 调研](docs/model-selection.md)。

## GitHub Actions

[Android CI](.github/workflows/ci.yml) 在推送分支、提交 PR 或手动运行时执行 Lint、单元测试任务和 Debug 构建。通过签名、双架构原生库和 16 KiB 对齐检查后，可在工作流的 **Artifacts → debug-apk** 下载安装包，保留 7 天。首次运行会编译 LiteRT-LM，后续按 `native/` 和构建工作流内容复用两份原生库。
