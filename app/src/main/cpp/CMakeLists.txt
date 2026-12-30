cmake_minimum_required(VERSION 3.22.1)
project(vision_llama C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Cross-compilation: never probe the build host's CPU.
set(GGML_NATIVE OFF CACHE BOOL "disable native-arch detection" FORCE)
set(LLAMA_NATIVE OFF CACHE BOOL "disable native-arch detection" FORCE)

# Build the library only: no examples, tests, server, or network fetches.
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "vision: no llama.cpp tests" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "vision: no llama.cpp examples" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "vision: no llama.cpp tools" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "vision: no llama.cpp server" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "vision: no curl download" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "vision: static llama and ggml into one .so" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "vision: no OpenMP on Android" FORCE)

# The submodule is the only source of the engine, pinned by the gitlink in the repo.
if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/CMakeLists.txt")
    message(FATAL_ERROR "llama.cpp submodule is missing; run: git submodule update --init --recursive")
endif()

add_subdirectory(llama.cpp EXCLUDE_FROM_ALL)

add_library(vision_llama SHARED vision_llama_jni.cpp)
target_link_libraries(vision_llama llama ggml android log)
