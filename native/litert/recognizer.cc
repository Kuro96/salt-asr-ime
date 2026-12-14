#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <memory>
#include <string>
#include <utility>
#include <variant>
#include <vector>

#include "absl/status/status.h"
#include "absl/status/status_macros.h"
#include "absl/status/statusor.h"
#include "litert/cc/litert_macros.h"
#include "litert/cc/options/litert_gpu_options.h"
#include "omni/base/litert_lm_runner.h"
#include "omni/base/litert_runner.h"
#include "omni/base/model_utils.h"
#include "omni/omni_session.h"
#include "omni/speech2text/asr_session.h"
#include "omni/speech2text/lm_decoder.h"
#include "omni/utils/text_utils.h"
#include "runtime/executor/llm_executor_io_types.h"
#include "runtime/proto/llm_metadata.pb.h"
#include "runtime/proto/speech2text_metadata.pb.h"
#include "runtime/proto/speech2text_session_config.pb.h"
#include "support/tokenizer/tokenizer.h"

namespace {
using namespace litert;
using namespace litert::omni;
using support::Tokenizer;
using Settings = OmniEngine::Settings;
constexpr int kMaxTokens = 192;
constexpr int kPcmWindow = 15 * 16000;
constexpr int kPcmOverlap = 3 * 16000;

// Omni drives the encoder and text merger. Intercept the LM inputs before
// prefill so that prompts, language and cancellation belong to one decode.
class Recognizer final : public asr::AsrSessionFactory, public LiteRtLmRunner {
 public:
  static absl::StatusOr<std::unique_ptr<Recognizer>> Open(
      const Settings& settings, bool large) {
    LITERT_ASSIGN_OR_RETURN(auto env, Environment::Create(
        EnvironmentOptions(std::vector<EnvironmentOptions::Option>{})));
    ABSL_ASSIGN_OR_RETURN(auto resources, CreateLmModelResources(settings.model_path));
    ABSL_ASSIGN_OR_RETURN(auto tokenizer, CreateTokenizer(resources.get(), ""));
    ABSL_ASSIGN_OR_RETURN(auto marker, tokenizer->TokenToId("<asr_text>"));
    auto options = ToLmModelOptions(settings);
    ABSL_ASSIGN_OR_RETURN(auto runner, CreateLmRunner(env, options, settings.model_path));

    // The 15 s encoder includes the PCM front end. Its LM can still use OpenCL.
    if (large) options.backend = lm::Backend::CPU;
    ABSL_ASSIGN_OR_RETURN(auto compile, CreateCompilationOptions(
        options, "audio", settings.model_path));
    if (options.backend == lm::Backend::GPU) {
      LITERT_ASSIGN_OR_RETURN(auto& gpu, compile.GetOptions<GpuOptions>());
      gpu.EnableAllowSrcQuantizedFcConvOps(true);
    }
    ABSL_ASSIGN_OR_RETURN(auto encoder, CreateCompiledModel(settings, env, compile,
        resources.get(), lm::proto::LlmMetadata::TF_LITE_AUDIO_ENCODER_HW));
    lm::proto::Speech2TextSessionConfig session;
    session.set_overlap_ratio(large ? static_cast<float>(kPcmOverlap) / kPcmWindow : 0.4f);
    lm::proto::Speech2TextMetadata metadata;
    metadata.set_input_milliseconds(large ? kPcmWindow / 16 : 5000);
    if (!large) {
      auto* mel = metadata.mutable_log_mel_spectrogram_config();
      mel->set_n_fft(400);
      mel->set_n_mels(128);
      mel->set_n_frames(500);
      mel->set_norm_type(lm::proto::LogMelSpectrogramConfig::NORM_TYPE_WHISPER);
      mel->set_slaney_mel(true);
      mel->set_power_spectrum(true);
      mel->set_mel_floor(1e-10f);
    }
    auto* tokens = tokenizer.get();
    return std::unique_ptr<Recognizer>(new Recognizer(
        settings, session, metadata, std::move(env), std::move(resources),
        std::move(tokenizer), tokens, std::move(encoder), std::move(runner), marker, large));
  }

  std::atomic<bool> cancelled{false};

  absl::StatusOr<std::string> Transcribe(std::vector<float> pcm,
                                         std::string words, const std::string& language) {
    if (cancelled) return absl::CancelledError();
    forced_ = !language.empty();
    // The small encoder already wraps its 65 audio embeddings in the user
    // and assistant turns. The large encoder emits just 195 audio embeddings.
    std::string suffix = large_ ? "<|audio_end|><|im_end|><|im_start|>assistant\n" : "";
    if (forced_) suffix += "language " + language + "<asr_text>";
    ABSL_ASSIGN_OR_RETURN(after_, tokenizer_->TextToTokenIds(suffix));
    for (;;) {
      std::string prefix;
      if (!words.empty()) prefix = "<|im_start|>system\n" + words + "<|im_end|>\n";
      if (large_) prefix += "<|im_start|>user<|audio_start|>";
      ABSL_ASSIGN_OR_RETURN(before_, tokenizer_->TextToTokenIds(prefix));
      const int budget = (large_ ? 1024 - 195 : 512 - 73) - kMaxTokens;
      if (before_.size() + after_.size() <= budget) break;
      // Keep the higher-priority head of the list and drop only whole terms.
      auto cut = words.rfind(',');
      words.resize(cut == std::string::npos ? 0 : cut);
    }
    if (forced_ && (after_.empty() || after_.back() != marker_)) {
      return absl::InvalidArgumentError("ASR language prefix is not supported by this tokenizer");
    }
    if (large_) {
      // DummyPreprocessor fills a short last chunk from the preceding window.
      // Qwen has no timestamps to trim that extra speech. Zero-fill instead.
      size_t padded = kPcmWindow;
      while (padded < pcm.size()) padded += kPcmWindow - kPcmOverlap;
      pcm.resize(padded, 0.f);
    }
    auto input = std::make_unique<PushInputSource>();
    ABSL_RETURN_IF_ERROR(input->PushInput(OmniSession::AudioInputMetadata{
        .sample_rate_hz = 16000, .num_channels = 1}));
    ABSL_RETURN_IF_ERROR(input->PushInput(OmniSession::AudioInput{.pcm_samples = std::move(pcm)}));
    input->Finish();
    ABSL_ASSIGN_OR_RETURN(auto session, Create(std::move(input)));
    std::vector<std::string> pieces;
    auto collect = [&](const OmniSession::Output& out) {
      if (auto* part = std::get_if<OmniSession::TextOutput>(&out)) {
        if (!part->confirmed_text.empty()) pieces.push_back(part->confirmed_text);
      }
    };
    while (!cancelled) {
      auto out = session->ProcessNext();
      if (!out.ok()) {
        if (absl::IsNotFound(out.status()) || absl::IsOutOfRange(out.status())) break;
        return out.status();
      }
      collect(*out);
    }
    if (cancelled) return absl::CancelledError();
    ABSL_ASSIGN_OR_RETURN(auto tail, session->Flush());
    collect(tail);
    return JoinWithCjkAwareSpacing(pieces);
  }

 private:
  Recognizer(const Settings& settings, const lm::proto::Speech2TextSessionConfig& session,
             const lm::proto::Speech2TextMetadata& metadata, Environment env,
             std::shared_ptr<lm::ModelResources> resources, std::unique_ptr<Tokenizer> tokenizer,
             Tokenizer* tokens, std::unique_ptr<CompiledModel> encoder,
             std::unique_ptr<LiteRtLmRunner> runner, int marker, bool large)
      : AsrSessionFactory(settings, &session, &metadata, std::move(env),
                          std::move(resources), std::move(tokenizer)),
        tokenizer_(tokens), encoder_(std::move(encoder)), runner_(std::move(runner)),
        marker_(marker), large_(large) {}

  absl::StatusOr<std::unique_ptr<MultiStagedSession>> CreateWithAudioSource(
      std::unique_ptr<asr::AudioSource> source) override {
    ABSL_ASSIGN_OR_RETURN(auto decoder, asr::LmDecoder::Create(
        this, {}, -1, forced_ ? -1 : marker_, kMaxTokens));
    return CreateMultiStagedSession(std::move(source),
        std::make_unique<LiteRtRunnerImpl>(encoder_.get()), std::move(decoder));
  }

  lm::ModelResources* mutable_model_resources() override {
    return runner_->mutable_model_resources();
  }

  absl::Status Reset() override {
    if (cancelled) return absl::CancelledError();
    return runner_->Reset();
  }

  absl::Status Prefill(const lm::ExecutorInputs& inputs) override {
    if (cancelled) return absl::CancelledError();
    if (before_.empty() && after_.empty()) return runner_->Prefill(inputs);
    ABSL_ASSIGN_OR_RETURN(auto audio, inputs.GetAudioDataPtr());
    ABSL_ASSIGN_OR_RETURN(auto copy, audio->Duplicate());
    ABSL_ASSIGN_OR_RETURN(auto ids, inputs.GetTextTokenIdsPtr());
    LITERT_ASSIGN_OR_RETURN(auto size, ids->PackedSize());
    std::vector<int> tokens = before_;
    tokens.insert(tokens.end(), size / sizeof(int32_t), lm::ExecutorAudioData::kSpecialToken);
    tokens.insert(tokens.end(), after_.begin(), after_.end());
    ABSL_ASSIGN_OR_RETURN(auto buffer, Tokenizer::TokenIdsToTensorBuffer(tokens));
    return runner_->Prefill(lm::ExecutorInputs(lm::ExecutorTextData(std::move(buffer)),
                                             std::nullopt, std::move(copy)));
  }

  absl::StatusOr<TensorBuffer> Decode(const lm::ExecutorInputs& inputs) override {
    if (cancelled) return absl::CancelledError();
    return runner_->Decode(inputs);
  }

  Tokenizer* tokenizer_;  // Owned by AsrSessionFactory.
  std::unique_ptr<CompiledModel> encoder_;
  std::unique_ptr<LiteRtLmRunner> runner_;
  int marker_;
  bool large_;
  bool forced_ = false;
  std::vector<int> before_, after_;
};

std::string Utf8(JNIEnv* env, jbyteArray bytes) {
  std::string s(env->GetArrayLength(bytes), '\0');
  env->GetByteArrayRegion(bytes, 0, s.size(), reinterpret_cast<jbyte*>(s.data()));
  return s;
}

void Fail(JNIEnv* env, const absl::Status& status, const char* message) {
  __android_log_print(ANDROID_LOG_ERROR, "SaltLiteRT", "%s", status.ToString().c_str());
  env->ThrowNew(env->FindClass("java/io/IOException"), message);
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_app_salt_asr_LiteRecognizer_open(
    JNIEnv* env, jclass, jbyteArray model, jbyteArray cache, jboolean large, jboolean gpu) {
  Settings settings;
  settings.model_path = Utf8(env, model);
  settings.cache_dir = Utf8(env, cache);
  settings.backend = gpu ? Settings::Backend::kGpu : Settings::Backend::kCpu;
  settings.num_threads = 4;
  auto result = Recognizer::Open(settings, large);
  if (!result.ok()) {
    Fail(env, result.status(), gpu ? "GPU 加载失败，请切换到 CPU。" : "模型加载失败，请检查可用内存和存储空间。");
    return 0;
  }
  return reinterpret_cast<jlong>(result->release());
}

extern "C" JNIEXPORT void JNICALL Java_app_salt_asr_LiteRecognizer_setCancelled(
    JNIEnv*, jclass, jlong handle, jboolean cancel) {
  reinterpret_cast<Recognizer*>(handle)->cancelled = cancel;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_app_salt_asr_LiteRecognizer_recognize(
    JNIEnv* env, jclass, jlong handle, jfloatArray audio, jbyteArray words, jbyteArray language) {
  std::vector<float> pcm(env->GetArrayLength(audio));
  env->GetFloatArrayRegion(audio, 0, pcm.size(), pcm.data());
  auto text = reinterpret_cast<Recognizer*>(handle)->Transcribe(
      std::move(pcm), Utf8(env, words), Utf8(env, language));
  if (!text.ok()) {
    if (absl::IsCancelled(text.status())) return env->NewByteArray(0);
    Fail(env, text.status(), "离线识别失败，请重试或切换模型。");
    return nullptr;
  }
  auto bytes = env->NewByteArray(text->size());
  if (bytes) env->SetByteArrayRegion(bytes, 0, text->size(),
                                     reinterpret_cast<const jbyte*>(text->data()));
  return bytes;
}

extern "C" JNIEXPORT void JNICALL Java_app_salt_asr_LiteRecognizer_close(
    JNIEnv*, jclass, jlong handle) {
  delete reinterpret_cast<Recognizer*>(handle);
}
