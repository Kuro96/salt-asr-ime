#include <jni.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <vector>

#include "kiss_fftr.h"

namespace {
// CAM++ takes 80 mean-normalized log mel energies per 25 ms frame at 16 kHz.
constexpr int kFrame = 400;
constexpr int kHop = 160;
constexpr int kFft = 512;
constexpr int kBands = 80;

struct FilterBank {
  struct Bin {
    int left;
    float fraction;
  };
  std::array<float, kFrame> window;
  std::array<Bin, kFft / 2> bins;

  FilterBank() {
    for (int i = 0; i < kFrame; ++i) {
      window[i] = std::pow(0.5 - 0.5 * std::cos(2 * M_PI * i / (kFrame - 1)), 0.85);
    }
    // Each Fourier bin contributes to at most two adjacent mel triangles.
    const double low = std::log1p(20.0 / 700);
    const double step = (std::log1p(8000.0 / 700) - low) / (kBands + 1);
    for (int i = 0; i < kFft / 2; ++i) {
      double pos = (std::log1p(16000.0 * i / (kFft * 700)) - low) / step - 1;
      int left = static_cast<int>(std::floor(pos));
      bins[i] = {left, static_cast<float>(pos - left)};
    }
  }
};
}  // namespace

extern "C" JNIEXPORT jfloatArray JNICALL Java_app_salt_asr_SpeakerFilter_features(
    JNIEnv* env, jclass, jfloatArray audio, jint start, jint samples) {
  if (samples < kFrame || start < 0 || start > env->GetArrayLength(audio) - samples) {
    env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid speaker audio range");
    return nullptr;
  }
  static const FilterBank bank;
  std::vector<float> pcm(samples);
  env->GetFloatArrayRegion(audio, start, samples, pcm.data());
  if (env->ExceptionCheck()) return nullptr;
  int frames = 1 + (samples - kFrame) / kHop;
  std::vector<float> features(frames * kBands);
  float sums[kBands] = {};
  kiss_fftr_cfg fft = kiss_fftr_alloc(kFft, 0, nullptr, nullptr);
  if (!fft) {
    env->ThrowNew(env->FindClass("java/io/IOException"), "无法准备声纹计算");
    return nullptr;
  }
  float input[kFft] = {};
  kiss_fft_cpx spectrum[kFft / 2 + 1];
  for (int f = 0; f < frames; ++f) {
    const float* frame = pcm.data() + f * kHop;
    float mean = 0;
    for (int i = 0; i < kFrame; ++i) mean += frame[i];
    mean /= kFrame;
    float previous = frame[0] - mean;
    for (int i = 0; i < kFrame; ++i) {
      float value = frame[i] - mean;
      input[i] = (value - 0.97f * previous) * bank.window[i];
      previous = value;
    }
    kiss_fftr(fft, input, spectrum);
    float* row = features.data() + f * kBands;
    for (int i = 1; i < kFft / 2; ++i) {
      auto [left, fraction] = bank.bins[i];
      auto [real, imag] = spectrum[i];
      float power = real * real + imag * imag;
      if (left >= 0) row[left] += power * (1 - fraction);
      if (left + 1 < kBands) row[left + 1] += power * fraction;
    }
    for (int b = 0; b < kBands; ++b) {
      row[b] = std::log(std::max(row[b], std::numeric_limits<float>::epsilon()));
      sums[b] += row[b];
    }
  }
  kiss_fftr_free(fft);
  for (int f = 0; f < frames; ++f) {
    for (int b = 0; b < kBands; ++b) features[f * kBands + b] -= sums[b] / frames;
  }
  auto result = env->NewFloatArray(features.size());
  if (result) env->SetFloatArrayRegion(result, 0, features.size(), features.data());
  return result;
}
