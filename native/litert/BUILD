load("@rules_cc//cc:defs.bzl", "cc_binary")

cc_binary(
    name = "libsalt_litert.so",
    srcs = ["recognizer.cc", "speaker_features.cc"],
    linkshared = True,
    linkstatic = True,
    linkopts = [
        "-Wl,-z,max-page-size=16384",
        "-Wl,--exclude-libs,ALL",
    ],
    deps = [
        "//omni:omni_engine_header",
        "//omni:omni_session",
        "//omni/base:litert_lm_runner",
        "//omni/base:litert_runner",
        "//omni/base:model_utils",
        "//omni/speech2text:asr_session",
        "//omni/speech2text:lm_decoder",
        "//omni/utils:text_utils",
        "//runtime/executor:default_gpu_accelerator",
        "//runtime/executor:llm_executor_io_types",
        "//runtime/proto:llm_metadata_cc_proto",
        "//runtime/proto:speech2text_metadata_cc_proto",
        "//runtime/proto:speech2text_session_config_cc_proto",
        "//support/tokenizer",
        "@kissfft//:kissfftr",
        "@com_google_absl//absl/status",
        "@com_google_absl//absl/status:status_macros",
        "@com_google_absl//absl/status:statusor",
        "@litert//litert/cc:litert_macros",
        "@litert//litert/cc/options:litert_gpu_options",
    ],
)
