cmake_minimum_required(VERSION 3.22)
project(ears C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_BUILD_TYPE Release)            # listening is unusably slow without optimisation, even in debug APKs

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

# 64-bit: build the maths for several processor generations, the best one for the phone is picked when it starts
if (NOT ANDROID_ABI STREQUAL "armeabi-v7a")
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
endif ()

include(FetchContent)
FetchContent_Declare(whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.9.6.tar.gz
    URL_HASH SHA256=7ab15dc88022d2425ad94dcffd8abbf1b6d7018089b4e48d6b40780738e0b445)
FetchContent_MakeAvailable(whisper)

add_library(ears SHARED ears.cpp)
if (GGML_BACKEND_DL)
    target_compile_definitions(ears PRIVATE EARS_PICK_CPU)
endif ()
target_link_libraries(ears whisper)
