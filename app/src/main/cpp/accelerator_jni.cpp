#include "accelerator.h"

#include <dlfcn.h>
#include <jni.h>
#include <string>

#include "jni_utf8.h"

namespace agora::accelerator {

struct Driver {
    const char * backend;
    const char * library;
};

// Null for the CPU and anything unknown.
static const Driver * driver(int processor) {
    static const Driver opencl{"OpenCL", "/libnoir_opencl.so"};
    static const Driver vulkan{"Vulkan", "/libnoir_vulkan.so"};
    static const Driver npu{"HTP", "/libnoir_npu.so"};
    switch (processor) {
        case OPENCL: return &opencl;
        case VULKAN: return &vulkan;
        case NPU:    return &npu;
        default:     return nullptr;
    }
}

ggml_backend_dev_t device(int processor) {
    const Driver * wanted = driver(processor);
    ggml_backend_reg_t reg = wanted ? ggml_backend_reg_by_name(wanted->backend) : nullptr;
    return reg && ggml_backend_reg_dev_count(reg) > 0 ? ggml_backend_reg_dev_get(reg, 0) : nullptr;
}

} // namespace agora::accelerator

// Loads the driver if needed. Returns the name of the device, or null if this phone has none.
extern "C" JNIEXPORT jstring JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeLoadAccelerator(
    JNIEnv * env, jclass /*clazz*/, jstring native_library_dir, jint processor) {

    using namespace agora::accelerator;
    const Driver * wanted = driver(processor);
    if (!wanted) return nullptr;
    if (!device(processor)) {
        std::string path;
        if (!agora::jni::read_java_path(env, native_library_dir, path)) return nullptr;
        path += wanted->library;
        ggml_backend_load(path.c_str());
    }
    ggml_backend_dev_t found = device(processor);
    return found ? env->NewStringUTF(ggml_backend_dev_description(found)) : nullptr;
}

// Whether the phone lets apps use one of its own libraries.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeCanOpenLibrary(
    JNIEnv * env, jclass /*clazz*/, jstring name) {

    std::string library;
    if (!agora::jni::read_java_path(env, name, library)) return JNI_FALSE;
    void * handle = dlopen(library.c_str(), RTLD_LAZY | RTLD_LOCAL);
    if (handle) dlclose(handle);
    return handle ? JNI_TRUE : JNI_FALSE;
}
