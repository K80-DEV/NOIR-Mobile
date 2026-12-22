#pragma once

#include "ggml-backend.h"

namespace agora::accelerator {

// Same order as LocalProcessor in Kotlin.
constexpr int CPU = 0;
constexpr int OPENCL = 1;
constexpr int VULKAN = 2;
constexpr int NPU = 3;

// The device of an accelerator whose driver is loaded, or null.
ggml_backend_dev_t device(int processor);

} // namespace agora::accelerator
