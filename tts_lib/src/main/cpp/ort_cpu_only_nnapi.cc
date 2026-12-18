// CPU-only ONNX Runtime 1.28.2 does not export the NNAPI registration API.
// sherpa-onnx 1.13.8 references it on Android API >= 27 even for CPU sessions.
// Return a real ORT error (never success); sherpa logs it and falls back to CPU.
#include "nnapi_provider_factory.h"

extern "C" ORT_API_STATUS_IMPL(OrtSessionOptionsAppendExecutionProvider_Nnapi,
                                OrtSessionOptions*, uint32_t) {
  const OrtApi* api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
  return api->CreateStatus(ORT_NOT_IMPLEMENTED,
                           "NNAPI is unavailable in this CPU-only ONNX Runtime build");
}
