# 端侧多语言 ASR 调研

目标是安卓端离线听写，重点关注普通话、英语和日语，以及模型大小、解码热词和响应时间。

## 选型结论

**0.4.0 使用 LiteRT-LM，默认 Qwen3‑ASR 0.6B、CPU 四线程。** 设置中可以选择 1.7B 或 GPU。两款模型都可自动识别语言或指定语种。权重版本和 SHA-256 见 [`ModelFiles.java`](../app/src/main/java/app/salt/asr/ModelFiles.java)。

| 模型 | 权重 | 音频输入 | GPU 模式 |
| --- | ---: | --- | --- |
| [0.6B](https://huggingface.co/litert-community/Qwen3-ASR-0.6B/tree/5028edc410addd0f9cf0b35a58a38aeb8bea4604) | 959,627,232 字节 | 5 秒，128 × 500 声学特征 | 音频编码、预填充和解码 |
| [1.7B](https://huggingface.co/litert-community/Qwen3-ASR-1.7B/tree/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c) | 2,701,459,456 字节 | 15 秒，1500 × 160 PCM 采样点 | CPU 计算声学特征和音频编码，GPU 预填充和解码 |

1.7B 的[发布方数据](https://huggingface.co/litert-community/Qwen3-ASR-1.7B/blob/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c/README.md)来自 Apple M4 Max、LiteRT-LM 0.18.0、FLEURS 测试集每种语言 50 条。15 秒版 CPU 的普通话字错率 6.19%、英语词错率 4.35%、日语字错率 5.84%；文字模型改用 GPU 后分别为 6.24%、4.44%、5.21%。下文另列安卓实测和早期 ONNX 选型对照。

| 候选 | 公开证据与部署判断 |
| --- | --- |
| [Qwen3‑ASR 0.6B / 1.7B](https://huggingface.co/Qwen/Qwen3-ASR-0.6B#evaluation) | 原始 0.6B 在 WenetSpeech net / meeting 的错误率为 **5.97% / 6.88%**，Whisper large‑v3 为 **9.86% / 19.11%**。12 语种 FLEURS 上分别为 **7.57% / 5.27%**，Whisper 领先。原始 1.7B 该项为 **4.90%**，社区 1.7B INT8 导出约 2.4 GB，主要代价是模型体积和内存。 |
| [Rumble‑2‑Flash](https://huggingface.co/blog/rumble-2-flash) | 0.5B、45 语种。发布方报告九语种平均错误率为 **6.96%**，在该榜单对比中领先 Whisper large‑v3。[sherpa-onnx 的 INT8 导出](https://k2-fsa.github.io/sherpa/onnx/qwen3-asr/pretrained.html#sherpa-onnx-rumble-2-flash-int8-2026-12-04)复测时，官方英文样本出现重复句，越南语样本输出“钻石”。显式传入上游默认控制标记后结果相同。[TypeWhisper 的 INT8 导出](https://huggingface.co/TypeWhisper/Rumble-2-Flash-sherpa-onnx-int8/tree/a8128305e8e8c4aa5bf6fcd0a8454347ff80d6d1)正确转写英文样本，越南语样本只输出“language Vietnamese”。下表记录了该导出在同批 FLEURS 样本上的结果。 |
| [Cohere Transcribe 2 Nano](https://cohere.com/blog/transcribe-2) | 0.45B、14 语种。Cohere 同表七个公开英文集合平均 **5.22% WER**，Rumble‑2‑Flash 为 **6.08%**，Qwen3‑ASR 0.6B 为 **6.60%**。[Cohere 的 14 语种 FLEURS 评测](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano)中，Nano 平均 **4.51%**，Whisper large‑v3 为 **5.31%**；普通话分别为 **8.83% / 7.61% CER**。Nano 是英语优先的候选；模型语种范围不含粤语，[社区移动端 ONNX 转换](https://huggingface.co/LucaR84/cohere-transcribe-2.0-nano-onnx)使用独立的解码实现。 |
| [FireRedASR2](https://github.com/FireRedTeam/FireRedASR2S) | 中文优先的候选。官方 AED 版在四个普通话集合平均 **3.05% CER**、十九个方言和口音集合平均 **11.67%**，同表 Qwen3‑ASR 1.7B 为 **3.76%** 和 **11.85%**。转写范围是中英及中文方言，覆盖范围与多语种输入需求不同。 |
| [Fun‑ASR‑MLT‑Nano](https://huggingface.co/FunAudioLLM/Fun-ASR-MLT-Nano-2512) | 0.8B、31 种语言，含普通话、粤语，并提供热词。在 [Qwen 的 12 语种 FLEURS 同表](https://github.com/QwenLM/Qwen3-ASR)中为 **10.03%**，Qwen3‑ASR 0.6B 为 **7.57%**。[sherpa-onnx 发布的安卓 INT8 包](https://k2-fsa.github.io/sherpa/onnx/funasr-nano/pretrained.html)对应标准 Nano 版，主要语种是中文、英语和日语。 |
| [Nemotron 3.5 ASR Streaming Multilingual 0.6B](https://huggingface.co/nvidia/NVIDIA-Nemotron-3.5-ASR-Streaming-Multilingual-0.6b) | 40 个语言区域、原生带缓存流式识别，适合对首字延迟敏感的输入场景。其公开推理路径以 NeMo 和 NVIDIA 部署为主；本项目使用已有的安卓量化模型和发布运行时。 |
| [Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) | 支持 25 种欧洲语言，是该语种范围内的候选；普通话、粤语、日语、韩语需要其他模型。 |
| [Omnilingual ASR CTC 300M](https://huggingface.co/facebook/omniASR-CTC-300M) | 覆盖 1,600 多种语言，[有安卓 INT8 部署](https://k2-fsa.github.io/sherpa/onnx/omnilingual-asr/android.html)。适合语言覆盖优先的项目。本次选型更看重目标语种质量与解码热词。 |
| [SenseVoice Small](https://github.com/QwenAudio/SenseVoice) | 开源 Small 支持普通话、粤语、英语、日语、韩语，体积小、解码快。是中文和低延迟的重要基线。 |
| [Whisper large‑v3](https://huggingface.co/openai/whisper-large-v3) | 语种覆盖广，部分多语言和英语基准仍优于 Qwen3‑ASR 0.6B。是识别质量基线。 |
| [Google 端侧语音识别](https://developers.google.com/ml-kit/genai/speech-recognition/android) | 系统提供模型。Google [发布文](https://developers.googleblog.com/en/on-device-speech-recognition-and-text-to-speech-in-google-ai-edge-gallery)报告 FLEURS 上 **8.0–9.0% WER**；高级模式依赖受支持的 Gemini Nano 设备，基础模式从 Android 12 起可用。Salt 以 Android 9 起、可手动导入模型为目标。 |

上表的原始模型结果来自各发布方指定的评测配置。不同语言范围、测试集或量化版本分别比较。

### NNAPI 和 GPU

测试环境：Android 16、骁龙 8 Gen 3、Adreno 750。用应用 UID 启动独立测量进程，直接读取本机已安装的模型。

- **NNAPI**：加载 0.3.0 APK 内的静态库并指定 `nnapi`，库报告 `This onnxruntime has no NNAPI support. Fallback to cpu!`。[sherpa-onnx 的 Android 实现](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.4/sherpa-onnx/csrc/session.cc)在编译时检查 NNAPI 支持。换用支持 NNAPI 的 ONNX Runtime Android 1.28.0 后，三个会话均报告 `Use nnapi`，短句转写成功。但 Android 只列出一个设备 `nnapi-reference`，类型为 CPU，系统的编译日志也指向它。应用默认直接用 CPU 四线程。
- **GPU**：系统提供 Qualcomm Vulkan 1.3.128 驱动。独立计算程序通过 Vulkan 在 Adreno 750 上执行一次 3072 × 1024 有符号 INT8 矩阵与向量相乘，3072 个结果与 CPU 逐项一致。0.3.x 使用的[识别库](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.4/sherpa-onnx/csrc/provider.h)没有把模型算子交给 Vulkan 执行的接口，完整听写走 CPU。

### LiteRT-LM 通用模型

在同一设备上用应用 UID 启动独立进程。通过 [LiteRT-LM Omni](https://github.com/google-ai-edge/LiteRT-LM/tree/a6284a6b47e54eb410e0551e4eb7357c18c085e7/omni) 的 `OmniEngine` 加载 [Qwen3-ASR 0.6B 通用 INT8 文件](https://huggingface.co/litert-community/Qwen3-ASR-0.6B/blob/5028edc410addd0f9cf0b35a58a38aeb8bea4604/qwen3_asr_0.6b_5s_i8.litertlm)。文件大小 959,627,232 字节，SHA-256 为 `d4444d51f0c08142f57e16097673150f3ea02900a00b29a58a41f6e7578db251`。测量程序用 Bazel 7.6.1、Android NDK r28c 编译，CPU 设为四线程。

**Adreno 750 可以执行完整转写中的主要计算。** 系统日志显示 `LITERT_CL` 接管音频编码图 311/311 个节点、`prefill_128` 图 1298/1298 个节点、`decode` 图 1244/1244 个节点。词嵌入小图和选词仍有 CPU 参与。使用的是系统 OpenCL 驱动。

首次建立缓存时，CPU 初始化用了 3.38 秒，GPU 用了 13.84 秒。模型以外的缓存分别约 754 MiB 和 181 MiB。初始化完成后，把同一段 4.02 秒普通话整段提交两次，第二次 CPU 用了 1.56 秒、GPU 用了 0.53 秒，都识别为「摩尔多瓦的主要宗教是东正教。」。

#### 原速回放

预热后分别回放 4.02、10.68、19.10、19.09 秒普通话，19.94 秒中英中，6.36 秒粤语和 6.00 秒英语。手机上的 0.3.2 用 `DictationSession` 处理录音，LiteRT-LM 用 `PushInputSource`、`ProcessNext()` 与 `Flush()`。两边每 32 毫秒投递一帧，在音频末尾手动结束。首字指开始回放到首次收到非空文字，包括预览；末尾等待指文件结束到收到完整文字。两项都取七段录音的中位数，不含加载、自动停顿判定和界面绘制。

| 运行方式 | 首字 | 末尾等待 | 普通话字符编辑数 |
|---|---:|---:|---:|
| 0.3.2，CPU | 2.01 秒 | 0.92 秒 | 6/207 |
| LiteRT-LM CPU，75% 重叠 | 1.75 秒 | 0.81 秒 | 8/207 |
| LiteRT-LM GPU，75% 重叠 | 1.64 秒 | 0.74 秒 | 8/207 |
| LiteRT-LM CPU，40% 重叠 | 3.63 秒 | 0.60 秒 | 7/207 |
| LiteRT-LM GPU，40% 重叠 | 3.55 秒 | 0.52 秒 | 5/207 |

同一引擎在不同窗口设置下差异明显。5 秒窗口重叠 75% 时每次推进 1.25 秒，40% 时推进 3 秒。前者首字早，后者重算较少。对 19.10、19.09、19.94 秒三段长句，0.3.2 的末尾等待分别为 0.67、0.92、0.92 秒，GPU 75% 为 0.65、0.65、0.74 秒，GPU 40% 为 0.49、0.50、0.75 秒。4.02 秒短句则是 0.3.2 更快：它提前算完结尾，文件结束后只等 0.06 秒，GPU 75% 等了 0.74 秒。

以上各组每段各测一次，主要在息屏时回放。GPU 75% 一轮在整段解码和原速回放交界处熄屏，0.3.2 一轮中途短暂亮屏约 10 秒。另一次从亮屏开始的 0.3.2 回放，首字和末尾等待中位数分别为 2.95 秒和 3.66 秒，设备运行状态带来的差异大于表中部分加速幅度。已有缓存时，息屏下独立进程重新初始化，LiteRT-LM CPU 为 0.44–0.61 秒，GPU 为 4.28–4.29 秒，0.3.2 预热为 3.84 秒。两种 LiteRT-LM 缓存文件在后续回放时大小和修改时间均保持不变。

#### 文字质量和接入判断

普通话对照去掉标点和空格，四段有重复内容。粤语样本中的「櫻花祭」在 0.3.2 正确，LiteRT-LM CPU 识别为「煙花祭」，GPU 75% 两次都把「櫻花祭是天皇」识别成「烟花只是天王」。直接连写每批 `confirmed_text` 会粘连英文单词。按[官方程序](https://github.com/google-ai-edge/LiteRT-LM/blob/a6284a6b47e54eb410e0551e4eb7357c18c085e7/omni/omni_runner_lib.cc#L173-L180)在批次间补空格复测，英语和混说里的 19 个英文单词均完整，但中文出现「其 次」。接入时需要根据相邻字符决定是否留空格。

以上对照使用自动语言和空词表。0.4.0 的 [JNI 识别器](../native/litert/recognizer.cc) 在 [Omni 的预填充步骤](https://github.com/google-ai-edge/LiteRT-LM/blob/a6284a6b47e54eb410e0551e4eb7357c18c085e7/omni/speech2text/lm_decoder.cc#L109-L120) 组装模型输入。0.6B 编码器输出的 73 个嵌入已经包含用户和助手标记，1.7B 输出的 195 个嵌入仅含音频。JNI 在前方添加热词所在的系统消息；指定语种时，在助手回答开头添加 `language Chinese<asr_text>` 等前缀。每次解码开始时重置取消信号，编码结束、预填充和逐词解码之间检查取消。批次衔接使用 Omni 的中日韩文字与标点规则。

## 早期 ONNX 量化模型对照

### FLEURS 抽样

在 Linux x86‑64、AMD Ryzen 7 5800H 上，用 sherpa-onnx 2.0.4 的 `sherpa-onnx-offline` 运行同批音频，CPU 四线程、自动语种。取 [FLEURS](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data) 的 `cmn_hans_cn`、`yue_hant_hk`、`en_us` 各自 `dev.tsv` 中最先出现的 10 个不同句子 ID，每个 ID 取第一条录音，共 30 段、316.4 秒。中文统一简体并忽略标点和空格后按字评分；英语统一大小写并去除大部分标点后按词评分。表中括号为编辑次数 / 参考字词数。

| 抽样指标（越低越好） | Qwen3‑ASR 0.6B INT8 | Qwen3‑ASR 1.7B INT8 | SenseVoice Small INT8 | Whisper large‑v3 INT8 | Rumble‑2‑Flash INT8（TypeWhisper） |
| --- | ---: | ---: | ---: | ---: | ---: |
| 普通话 CER | 8.90%（30/337） | 8.61%（29/337） | 10.39%（35/337） | **7.12%（24/337）** | 11.57%（39/337） |
| 粤语 CER | 8.47%（32/378） | **6.35%（24/378）** | 10.05%（38/378） | 11.11%（42/378） | 18.52%（70/378） |
| 美式英语 WER | 7.17%（16/223） | 6.73%（15/223） | 28.70%（64/223） | **4.93%（11/223）** | 7.62%（17/223） |
| Linux CPU 实时因子（解码耗时 / 音频时长） | 0.163 | 0.349 | **0.043** | 2.615 | 0.107 |

在这组样本里，Qwen3‑ASR 在三项识别指标都优于 SenseVoice Small，在粤语优于 Whisper large‑v3；普通话和美式英语仍由 Whisper large‑v3 领先。[1.7B 社区 INT8 导出](https://huggingface.co/thieunv-asilla/sherpa-onnx-qwen3-asr-1.7B-int8/tree/69eb686fd94a4a865bb5340a3d6ac0d7f1fec0d5)在粤语少 8 个编辑错误，普通话和英语各少 1 个，模型文件从 0.99 GB 增至 2.40 GB。同一 Linux 主机冷启动转写一段 11 秒英文时，两个版本的峰值常驻内存分别约为 1.62 GiB 和 3.26 GiB，因此移动端默认选 0.6B。

这组音频都是朗读，样本量适合筛选候选。CPU 实时因子来自该 Linux 主机，包含同一批音频的处理但不含模型加载。手机延迟应以目标设备的录音和输入场景为准。

### 随模型发布的听写短例

下表用同一运行时复测两套 ONNX 包附带的音频，CPU 三线程、自动语种。

| 输入 | Qwen3‑ASR 0.6B INT8 | SenseVoice Small INT8 | Whisper large‑v3 INT8 |
| --- | --- | --- | --- |
| 干净英语 | 完整转写 | 完整转写 | 完整转写 |
| 越南语 | 完整转写 | 越出模型语种范围 | 漏掉末尾的「đất nước」 |
| 粤语口语 | 保留粤语用词和英文，个别词有差异 | 保留粤语，漏词并误写英文专名 | 多处改写成普通话措辞 |
| 日语 | 与样本参考文本一致 | 漏词较多 | 与样本参考文本一致 |
| 多语混说（英法意西） | 四段均有输出，法语和意大利语短句误写 | 多处误写 | 本次只输出开头英文 |

**热词验证：** 在 Linux 对上游德语样本 `de.wav` 做两次解码。空热词时转写为 `Raptorium`、`Monroe`；传入 `Raptoreum,Monero` 后，同两处变为 `Raptoreum`、`Monero`。在 Android 15 x86‑64 模拟器上，把同一 WAV 直接送入原生识别，启用热词后得到 `Raptoreum`、`Monro`。纠错词典另外将 `Bergbau` 改成 `BERGBAU`。热词给模型提供上下文，词典则按规则替换已识别的文字。

### 安卓断网听写

在 Android 11 x86‑64 模拟器上关闭 Wi‑Fi 和移动数据，从 Trime 3.3.13 的语音键打开 Salt，并向模拟麦克风注入英语样本。停顿结束后，原文为 `And so, my fellow Americans.`。词典将 `fellow` 改为 `dear`；预览可切回原文，确认后纠错版写入原输入框，系统切回 Trime。
