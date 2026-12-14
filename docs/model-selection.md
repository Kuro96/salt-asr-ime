# 离线听写模型选型

Salt 使用 LiteRT-LM 运行 Qwen3‑ASR，默认选 **0.6B**。两款模型都支持自动检测语言、指定语种和解码热词。0.6B 的文件更小，在[同一台 Android 设备](benchmarks.md#加载和识别耗时)上加载和识别短句也更快。需要比较特定语种或词汇时，可以同时[安装两款模型](configuration.md#安装模型)，用相同的录音和词表比较。

## 两款模型的区别

| 模型 | 权重 | 音频输入 | GPU 模式 |
| --- | ---: | --- | --- |
| [0.6B](https://huggingface.co/litert-community/Qwen3-ASR-0.6B/tree/5028edc410addd0f9cf0b35a58a38aeb8bea4604) | 959,627,232 字节 | 5 秒，128 × 500 声学特征 | 音频编码、预填充和解码 |
| [1.7B](https://huggingface.co/litert-community/Qwen3-ASR-1.7B/tree/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c) | 2,701,459,456 字节 | 15 秒，1500 × 160 PCM 采样点 | CPU 计算声学特征和音频编码，GPU 预填充和解码 |

权重来源和 SHA-256 见 [ModelFiles.java](../app/src/main/java/app/salt/asr/ModelFiles.java)。音频窗口表示一次送入模型的长度，长句可以分段处理。

1.7B 的[发布方数据](https://huggingface.co/litert-community/Qwen3-ASR-1.7B/blob/cb8ee0db6220e082b71cd685172de0b1a1e9ba1c/README.md)来自 Apple M4 Max、LiteRT-LM 0.18.0、FLEURS 测试集每种语言 50 条。使用 15 秒窗口时，CPU 的普通话字错率为 6.19%、英语词错率为 4.35%、日语字错率为 5.84%；文字模型使用 GPU 时分别为 6.24%、4.44%、5.21%。

## 热词、语言和分段衔接

[JNI 识别器](../native/litert/recognizer.cc)在 [Omni 的预填充步骤](https://github.com/google-ai-edge/LiteRT-LM/blob/a6284a6b47e54eb410e0551e4eb7357c18c085e7/omni/speech2text/lm_decoder.cc#L109-L120)组装模型输入。0.6B 编码器输出的 73 个嵌入已经包含用户和助手标记，1.7B 输出的 195 个嵌入仅含音频。JNI 在前方添加热词所在的系统消息；指定语种时，在助手回答开头添加 `language Chinese<asr_text>` 等前缀。

直接连写每批 `confirmed_text` 会粘连英文单词。按[官方程序](https://github.com/google-ai-edge/LiteRT-LM/blob/a6284a6b47e54eb410e0551e4eb7357c18c085e7/omni/omni_runner_lib.cc#L173-L180)在批次间补空格，英语和混说里的 19 个英文单词均完整，但中文出现「其 次」。Salt 使用 Omni 的中日韩文字与标点规则，根据相邻字符决定是否留空格。

## 候选模型与公开评测

选型优先考虑普通话、英语和日语，同时比较语种覆盖、解码热词、模型体积和移动端部署条件。下表引用各发布方的评测，比较错误率时以同一测试集和配置为准。统一样本的对照见[下方 FLEURS 抽样](#fleurs-抽样)。

### 普通话和多语种表现

在 [Qwen3‑ASR 的公开评测](https://huggingface.co/Qwen/Qwen3-ASR-0.6B#evaluation)中，0.6B 在两个 WenetSpeech 测试集上优于 [Whisper large‑v3](https://huggingface.co/openai/whisper-large-v3)，在 12 语种 FLEURS 上则由 Whisper 领先。下表列出错误率，越低越好。

| 测试集 | Qwen3‑ASR 0.6B | Whisper large‑v3 |
| --- | ---: | ---: |
| WenetSpeech net | **5.97%** | 9.86% |
| WenetSpeech meeting | **6.88%** | 19.11% |
| FLEURS 12 语种 | 7.57% | **5.27%** |

同一组 FLEURS 评测中，Qwen3‑ASR 1.7B 为 **4.90%**。[Fun‑ASR‑MLT‑Nano](https://huggingface.co/FunAudioLLM/Fun-ASR-MLT-Nano-2512) 为 [10.03%](https://github.com/QwenLM/Qwen3-ASR)。后者为 0.8B，支持 31 种语言，含普通话、粤语和热词。[sherpa-onnx 的安卓 INT8 包](https://k2-fsa.github.io/sherpa/onnx/funasr-nano/pretrained.html)对应标准 Nano 版，主要语种是中文、英语和日语。

### 中文或英语优先的选择

**中文和方言。** [FireRedASR2](https://github.com/FireRedTeam/FireRedASR2S) 的 AED 模型在四个普通话集合上的平均字错率为 **3.05%**，十九个方言和口音集合为 **11.67%**，同表 Qwen3‑ASR 1.7B 分别为 **3.76%** 和 **11.85%**。FireRedASR2 的转写范围是中英及中文方言。

**英语。** [Cohere Transcribe 2 Nano](https://cohere.com/blog/transcribe-2) 为 0.45B，覆盖 14 种语言。七个公开英文集合的平均词错率为 **5.22%**，同表 Rumble‑2‑Flash 为 **6.08%**，Qwen3‑ASR 0.6B 为 **6.60%**。[Cohere 的 14 语种 FLEURS 评测](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano)中，Nano 平均 **4.51%**，Whisper large‑v3 为 **5.31%**；普通话字错率分别为 **8.83%** 和 **7.61%**。Nano 不含粤语，[社区移动端 ONNX 转换](https://huggingface.co/LucaR84/cohere-transcribe-2.0-nano-onnx)使用独立的解码实现。

### 延迟、语种覆盖和部署条件

| 候选 | 特点及限制 |
| --- | --- |
| [Nemotron 3.5 ASR Streaming Multilingual 0.6B](https://huggingface.co/nvidia/NVIDIA-Nemotron-3.5-ASR-Streaming-Multilingual-0.6b) | 40 个语言区域、原生带缓存流式识别，适合对首字延迟敏感的输入场景。其公开推理路径以 NeMo 和 NVIDIA 部署为主；本项目使用已有的安卓量化模型和发布运行时。 |
| [Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) | 支持 25 种欧洲语言，是该语种范围内的候选；普通话、粤语、日语、韩语需要其他模型。 |
| [Omnilingual ASR CTC 300M](https://huggingface.co/facebook/omniASR-CTC-300M) | 覆盖 1,600 多种语言，[有安卓 INT8 部署](https://k2-fsa.github.io/sherpa/onnx/omnilingual-asr/android.html)。适合语言覆盖优先的项目。本次选型更看重目标语种质量与解码热词。 |
| [SenseVoice Small](https://github.com/QwenAudio/SenseVoice) | 开源 Small 支持普通话、粤语、英语、日语、韩语，体积小、解码快。是中文和低延迟的重要基线。 |
| [Google 端侧语音识别](https://developers.google.com/ml-kit/genai/speech-recognition/android) | 系统提供模型。Google [发布文](https://developers.googleblog.com/en/on-device-speech-recognition-and-text-to-speech-in-google-ai-edge-gallery)报告 FLEURS 上 **8.0–9.0% WER**；高级模式依赖受支持的 Gemini Nano 设备，基础模式从 Android 12 起可用。Salt 以 Android 9 起、可手动导入模型为目标。 |

## Linux 上的 ONNX 量化模型对照

### Rumble‑2‑Flash 的导出差异

[Rumble‑2‑Flash](https://huggingface.co/blog/rumble-2-flash) 为 0.5B，覆盖 45 种语言。发布方报告九语种平均错误率为 **6.96%**，在该榜单上领先 Whisper large‑v3。两种 INT8 文件在官方样本上的转写结果不同：

- [sherpa-onnx 导出](https://k2-fsa.github.io/sherpa/onnx/qwen3-asr/pretrained.html#sherpa-onnx-rumble-2-flash-int8-2026-12-04)：英文出现重复句，越南语输出「钻石」。显式传入上游默认控制标记后结果相同。
- [TypeWhisper 导出](https://huggingface.co/TypeWhisper/Rumble-2-Flash-sherpa-onnx-int8/tree/a8128305e8e8c4aa5bf6fcd0a8454347ff80d6d1)：英文正确，越南语只输出「language Vietnamese」。下表使用该文件。

### FLEURS 抽样

在 Linux x86‑64、AMD Ryzen 7 5800H 上，用 sherpa-onnx 2.0.4 的 `sherpa-onnx-offline` 运行同批音频，CPU 四线程、自动语种。取 [FLEURS](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data) 的 `cmn_hans_cn`、`yue_hant_hk`、`en_us` 各自 `dev.tsv` 中最先出现的 10 个不同句子 ID，每个 ID 取第一条录音，共 30 段、316.4 秒。中文统一简体并忽略标点和空格后按字评分；英语统一大小写并去除大部分标点后按词评分。表中括号为编辑次数 / 参考字词数。

| 抽样指标（越低越好） | Qwen3‑ASR 0.6B INT8 | Qwen3‑ASR 1.7B INT8 | SenseVoice Small INT8 | Whisper large‑v3 INT8 | Rumble‑2‑Flash INT8（TypeWhisper） |
| --- | ---: | ---: | ---: | ---: | ---: |
| 普通话 CER | 8.90%（30/337） | 8.61%（29/337） | 10.39%（35/337） | **7.12%（24/337）** | 11.57%（39/337） |
| 粤语 CER | 8.47%（32/378） | **6.35%（24/378）** | 10.05%（38/378） | 11.11%（42/378） | 18.52%（70/378） |
| 美式英语 WER | 7.17%（16/223） | 6.73%（15/223） | 28.70%（64/223） | **4.93%（11/223）** | 7.62%（17/223） |
| Linux CPU 实时因子（解码耗时 / 音频时长） | 0.163 | 0.349 | **0.043** | 2.615 | 0.107 |

在这组样本里，Qwen3‑ASR 在三项识别指标上都优于 SenseVoice Small，在粤语上优于 Whisper large‑v3；普通话和美式英语由 Whisper large‑v3 领先。与 0.6B 相比，[1.7B 社区 INT8 导出](https://huggingface.co/thieunv-asilla/sherpa-onnx-qwen3-asr-1.7B-int8/tree/69eb686fd94a4a865bb5340a3d6ac0d7f1fec0d5)在粤语上少 8 个编辑错误，普通话和英语各少 1 个。两款 ONNX 模型文件分别为 0.99 GB 和 2.40 GB。同一 Linux 主机冷启动转写一段 11 秒英文时，0.6B 和 1.7B 的峰值常驻内存分别约为 1.62 GiB 和 3.26 GiB。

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

**热词验证：** 在 Linux 对上游德语样本 `de.wav` 做两次解码。空热词时转写为 `Raptorium`、`Monroe`；传入 `Raptoreum,Monero` 后，同两处变为 `Raptoreum`、`Monero`。
