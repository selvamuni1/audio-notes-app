cmake_minimum_required(VERSION 3.22.1)
project(audionotes C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# ---- whisper.cpp (fetched at build time, pinned to a release) ----
include(FetchContent)

set(WHISPER_VERSION_TAG "v1.9.5")

set(BUILD_SHARED_LIBS        OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS     OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP              OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE              OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS         OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES      OFF CACHE BOOL "" FORCE)

if (ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    # dotprod + fp16 are available on every recent Snapdragon / Exynos / Tensor chip
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

FetchContent_Declare(
    whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/${WHISPER_VERSION_TAG}.tar.gz
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(whisper)

# ---- our JNI bridge ----
add_library(audionotes SHARED whisper_jni.cpp)
target_link_libraries(audionotes PRIVATE whisper)

if (ANDROID)
    find_library(LOG_LIB log)
    target_link_libraries(audionotes PRIVATE ${LOG_LIB} android)
    target_compile_options(audionotes PRIVATE -O3)
    target_link_options(audionotes PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
else()
    # host build (used only for local compile checks)
    find_package(JNI REQUIRED)
    target_include_directories(audionotes PRIVATE ${JNI_INCLUDE_DIRS})
endif()
