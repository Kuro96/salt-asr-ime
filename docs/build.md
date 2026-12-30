# 构建与开发

只想试用调试包时，可从仓库的 **Actions → Android CI** 打开一次成功的分支构建，下载 **Artifacts → debug-apk**，解压后安装 `app-debug.apk`。构建产物保留 7 天。安装后按[快速开始](../README.md#快速开始)准备听写模型。

## 从源码构建

在 Linux x86‑64 上准备以下工具：

| 工具 | 要求 |
| --- | --- |
| JDK | 17 或 21，CI 使用 21 |
| Android SDK | Platform 35、Build Tools 35.0.0 |
| Android NDK | r28c（28.2.13676358） |
| Bazel | 7.6.1，确保 `bazel` 在 `PATH` 中 |
| Rust | CI 使用 1.100.1，需安装 `aarch64-linux-android` 标准库 |
| 命令行工具 | Bash、curl（支持 `--parallel`）、tar、gzip、GNU coreutils |

在仓库根目录执行。将 `ANDROID_HOME` 改为本机 SDK 目录；单独安装 NDK 时，把 `LITERT_NDK` 改为解压目录。

```sh
export ANDROID_HOME=/path/to/android-sdk
export LITERT_NDK="$ANDROID_HOME/ndk/28.2.13676358"
rustup target add aarch64-linux-android
./gradlew :app:assembleDebug :app:lintDebug
```

输出文件为 `app/build/outputs/apk/debug/app-debug.apk`，目标架构为 `arm64-v8a`。APK 自带 Silero VAD、[3D-Speaker CAM++](https://www.modelscope.cn/models/iic/speech_campplus_sv_zh_en_16k-common_advanced) 和 ONNX Runtime。Qwen3-ASR 和 TinyASR 的识别权重在设备上[单独安装](configuration.md#安装模型)。

首次构建时，[原生构建脚本](../native/build-litert.sh)下载固定版本的 LiteRT-LM，校验源码 SHA-256，再用 Bazel 编译 ARM64 JNI 库。源码和 Bazel 缓存默认放在 `~/.cache/salt-asr-work/omni`。磁盘空间不足时，可将 `SALT_LITERT_BUILD` 指向其他目录；内存不足时，可调低 `SALT_JOBS` 限制并行编译任务数。

[TinyASR 构建脚本](../native/build-tinyasr.sh)下载固定版本的 [Rust 源码](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)、许可证和配套 Silero 文件，校验 SHA-256 后用 `rustc` 和 NDK 编译 `libsalt_tinyasr.so`。配套 Silero 嵌入该库，应用的停录和说话人过滤仍使用原检测流程。

## 项目结构

| 模块 | 入口 | 职责 |
| --- | --- | --- |
| 输入与上屏 | [VoiceIme](../app/src/main/java/app/salt/asr/VoiceIme.java)、[DictationActivity](../app/src/main/java/app/salt/asr/DictationActivity.java) | 连接输入框、独立听写、交付文字 |
| 草稿编辑 | [DictationPanel](../app/src/main/java/app/salt/asr/DictationPanel.java)、[DraftEditor](../app/src/main/java/app/salt/asr/DraftEditor.java)、[CorrectionActivity](../app/src/main/java/app/salt/asr/CorrectionActivity.java) | 操作面板、选区、撤销、键盘修正 |
| 录音与预览 | [DictationSession](../app/src/main/java/app/salt/asr/DictationSession.java)、[SpeechWindow](../app/src/main/java/app/salt/asr/SpeechWindow.java)、[SpeakerFilter](../app/src/main/java/app/salt/asr/SpeakerFilter.java) | 停顿检测、长句衔接、说话人过滤 |
| 离线识别 | [ModelFiles](../app/src/main/java/app/salt/asr/ModelFiles.java)、[Transcriber](../app/src/main/java/app/salt/asr/Transcriber.java)、[LiteRT-LM](../native/litert/recognizer.cc)、[TinyASR](../native/tinyasr/stream.rs) | 模型校验、加载和释放、解码与取消 |
| 设置与词表 | [DictationPrefs](../app/src/main/java/app/salt/asr/DictationPrefs.java)、[SharedConfig](../app/src/main/java/app/salt/asr/SharedConfig.java) | 听写偏好、热词、纠错和共享配置 |

### 模型与文件

`ModelFiles.Model` 定义设置页中的模型、运行时和下载目录。`Pack` 定义可独立安装的文件及其校验信息。Qwen3-ASR 每款模型使用一份多语文件。按语言拆分权重的模型为每份文件指定语言代码，设置页据此显示 **模型文件**，识别语言列表只提供已安装的文件。

默认文件按模型保存在本机。听写面板和外部调用可以临时指定语言。`Engine` 按实际文件和计算设备区分，同一个模型切换文件时会重新加载权重，沿用本次录音。

### 一次听写如何处理

1. 麦克风线程采集音频。检测线程用 Silero 每 512 个采样点判断一次人声。开启说话人过滤时，确认属于旁人的片段会替换成等长静音，再交给停录判断和识别。
2. 确认人声后开始加载模型，约 0.5 秒后尝试首次预览。Qwen3-ASR 连续说话时约每 3 秒尝试更新，长句按重叠字词衔接，必要时重新识别整段。TinyASR 约每 256 毫秒尝试更新，只送入新音频。停录时结束流式会话，若裁剪后的录音比上次预览短，则按最终长度重放。
3. 识别、预热和释放共用一个工作线程。取消时，Qwen3-ASR 在编码、预填充和逐词解码之间检查取消信号，TinyASR 在两批音频之间检查。
4. 面板把预览更新到本次录音对应的草稿选区。用户手动编辑后，整句结果保留作对照。确认上屏时再核对目标输入框并写入文字。

## 自动检查

[Android CI](../.github/workflows/ci.yml) 按整次推送或 PR 的文件变化决定是否构建。仅改文档或同文示例时跳过。若同时修改了应用源码、资源、原生代码、Gradle 构建文件或 `ci.yml`，则执行 Lint、单元测试任务和 Debug 构建，再检查签名、`arm64-v8a` 原生库和 16 KiB 对齐。也可从 Actions 手动运行。

同一分支有构建进行时，后续构建排队等待，只保留最新的待运行任务。CI 按原生构建脚本、源码和 NDK、Bazel 版本缓存 ARM64 动态库，命中时直接用于打包。
