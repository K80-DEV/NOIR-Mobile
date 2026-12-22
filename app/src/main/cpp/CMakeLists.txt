cmake_minimum_required(VERSION 3.22)
project("agora_llama" LANGUAGES C CXX)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../thirdparty/llama.cpp" CACHE PATH "llama.cpp source directory")
get_filename_component(LLAMA_CPP_DIR "${LLAMA_CPP_DIR}" REALPATH)

add_compile_options(
    -ffile-prefix-map=${CMAKE_SOURCE_DIR}=.
    -ffile-prefix-map=${LLAMA_CPP_DIR}=llama.cpp
    -g0
    -fno-ident
)

set(LLAMA_BUILD_NUMBER 0)
set(LLAMA_BUILD_COMMIT "unknown")
set(LLAMA_INSTALL_VERSION "0.0.0")
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "")
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "")
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "")
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
else()
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

# ── GPU of any phone (Vulkan), Snapdragon GPU (OpenCL) and NPU (Hexagon) ──
set(NOIR_THIRDPARTY "${CMAKE_CURRENT_SOURCE_DIR}/../../../../thirdparty")
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(Vulkan_INCLUDE_DIR "${NOIR_THIRDPARTY}/Vulkan-Headers/include" CACHE PATH "" FORCE)
    # Newer than minSdk, for Vulkan 1.1 functions. Phones without them are never offered Vulkan.
    set(Vulkan_LIBRARY "${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android/29/libvulkan.so" CACHE FILEPATH "" FORCE)
    file(GLOB NOIR_GLSLC "${ANDROID_NDK}/shader-tools/*/glslc*")
    set(Vulkan_GLSLC_EXECUTABLE "${NOIR_GLSLC}" CACHE FILEPATH "" FORCE)
    set(SPIRV-Headers_DIR "${CMAKE_CURRENT_SOURCE_DIR}/cmake" CACHE PATH "" FORCE)
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()
# The OpenCL backend needs nothing but these headers: phones bring their own libOpenCL.so. The NPU
# backend is built only when HEXAGON_SDK_ROOT names an installed Hexagon SDK.
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_HEXAGON OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Link-time stand-in, kept out of the output folder so that it is never packaged.
    set(NOIR_OPENCL_STUB_DIR ${CMAKE_CURRENT_BINARY_DIR}/opencl-stub)
    add_library(noir_opencl_stub SHARED opencl_stub.c)
    set_target_properties(noir_opencl_stub PROPERTIES
        OUTPUT_NAME OpenCL
        LIBRARY_OUTPUT_DIRECTORY ${NOIR_OPENCL_STUB_DIR}
    )
    set(OpenCL_INCLUDE_DIR "${NOIR_THIRDPARTY}/opencl-headers" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY "${NOIR_OPENCL_STUB_DIR}/libOpenCL.so" CACHE FILEPATH "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
    if(HEXAGON_SDK_ROOT)
        set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
        set(PREBUILT_LIB_DIR android_aarch64 CACHE STRING "" FORCE)
    endif()
endif()

add_subdirectory(${LLAMA_CPP_DIR} ${CMAKE_CURRENT_BINARY_DIR}/llama)
add_subdirectory(${LLAMA_CPP_DIR}/tools/mtmd ${CMAKE_CURRENT_BINARY_DIR}/mtmd)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(AGORA_ANDROID_CPU_BACKENDS
        ggml-cpu-android_armv8.0_1
        ggml-cpu-android_armv8.2_1
        ggml-cpu-android_armv8.2_2
        ggml-cpu-android_armv8.6_1
        ggml-cpu-android_armv9.0_1
        ggml-cpu-android_armv9.2_1
        ggml-cpu-android_armv9.2_2
    )
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(AGORA_ANDROID_CPU_BACKENDS ggml-cpu-x64)
else()
    message(FATAL_ERROR "Unsupported Android ABI: ${ANDROID_ABI}")
endif()
foreach(backend IN LISTS AGORA_ANDROID_CPU_BACKENDS)
    if(NOT TARGET ${backend})
        message(FATAL_ERROR "Required Android CPU backend target is missing: ${backend}")
    endif()
    set_target_properties(${backend} PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY}
    )
endforeach()

# Under these names llama.cpp does not load the drivers by itself at startup. The app loads one
# when the user chooses that processor, so that a faulty driver cannot affect anyone else.
if(TARGET ggml-vulkan)
    set_target_properties(ggml-vulkan PROPERTIES
        OUTPUT_NAME noir_vulkan LIBRARY_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
endif()
if(TARGET ggml-opencl)
    add_dependencies(ggml-opencl noir_opencl_stub)
    set_target_properties(ggml-opencl PROPERTIES
        OUTPUT_NAME noir_opencl LIBRARY_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
endif()
if(TARGET ggml-hexagon)
    set_target_properties(ggml-hexagon PROPERTIES
        OUTPUT_NAME noir_npu LIBRARY_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
    # The part that runs on the NPU itself, one file per chip generation.
    add_custom_target(noir_htp)
    add_dependencies(ggml-hexagon noir_htp)
    foreach(version v73 v75 v79 v81 v85)
        add_custom_command(TARGET noir_htp POST_BUILD COMMAND ${CMAKE_COMMAND} -E copy_if_different
            ${CMAKE_CURRENT_BINARY_DIR}/llama/ggml/src/ggml-hexagon/libggml-htp-${version}.so
            ${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libggml-htp-${version}.so)
        add_dependencies(noir_htp htp-${version})
    endforeach()
endif()

foreach(cli llama-mtmd-cli llama-mtmd-debug
         llama-llava-cli llama-gemma3-cli llama-minicpmv-cli llama-qwen2vl-cli)
    if(TARGET ${cli})
        set_target_properties(${cli} PROPERTIES EXCLUDE_FROM_ALL TRUE)
    endif()
endforeach()
foreach(cli llama-llava-cli llama-gemma3-cli llama-minicpmv-cli llama-qwen2vl-cli)
    if(TARGET ${cli})
        target_include_directories(${cli} PRIVATE ${LLAMA_CPP_DIR}/common)
    endif()
endforeach()
if(TARGET llama-mtmd-cli)
    target_include_directories(llama-mtmd-cli PRIVATE ${LLAMA_CPP_DIR}/common ${LLAMA_CPP_DIR}/vendor)
endif()
if(TARGET llama-mtmd-debug)
    target_include_directories(llama-mtmd-debug PRIVATE ${LLAMA_CPP_DIR}/common ${LLAMA_CPP_DIR}/vendor)
endif()

target_compile_definitions(ggml-base PRIVATE GGML_COMMIT="unknown")

# Build llama JNI wrapper
add_library(agora_llama SHARED
    llama_jni.cpp
    llama_chat_jni.cpp
    llama_chat_vision_jni.cpp
    llama_chat_callbacks.cpp
    llama_chat_template.cpp
    llama_chat_generation.cpp
    accelerator_jni.cpp
)
target_link_libraries(agora_llama llama llama-common mtmd log)
target_include_directories(agora_llama PRIVATE ${LLAMA_CPP_DIR}/include ${LLAMA_CPP_DIR}/tools/mtmd)
target_link_options(agora_llama PRIVATE
    -Wl,--build-id=none -Wl,--hash-style=gnu -Wl,--icf=all -Wl,--threads=1
)

# ── objcopy for reproducible builds ──────────────────────
find_program(LLVM_OBJCOPY llvm-objcopy
    HINTS ${ANDROID_NDK}/toolchains/llvm/prebuilt/*/bin NO_DEFAULT_PATH
)

# ── Minimal JNI stub for proot ───────────────────────────
# System.loadLibrary("agora_proot") triggers APK extraction of native libs.
# Actual proot execution uses ProcessBuilder on libproot_exec.so (GNUmakefile-built).
# This lightweight library also owns atomic file publication without loading Llama.
add_library(agora_proot SHARED proot_jni.cpp atomic_file_jni.cpp
    managed_directory_files.cpp managed_directory_jni.cpp)
target_link_options(agora_proot PRIVATE
    -Wl,--build-id=none -Wl,--hash-style=gnu -Wl,--icf=all
)

# ── Reproducible: strip .comment ─────────────────────────
if(DEFINED ENV{SOURCE_DATE_EPOCH})
    add_definitions(-DSOURCE_DATE_EPOCH=$ENV{SOURCE_DATE_EPOCH})
endif()
if(LLVM_OBJCOPY)
    add_custom_command(TARGET agora_llama POST_BUILD
        COMMAND ${LLVM_OBJCOPY} --remove-section .comment $<TARGET_FILE:agora_llama>
    )
    add_custom_command(TARGET agora_proot POST_BUILD
        COMMAND ${LLVM_OBJCOPY} --remove-section .comment $<TARGET_FILE:agora_proot>
    )
endif()
