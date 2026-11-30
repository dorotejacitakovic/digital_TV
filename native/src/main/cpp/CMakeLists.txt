# libm11native – nativni DTV middleware (C++17). Spoljne biblioteke: samo standardna biblioteka
# (i, od koraka 8, header-only JSON biblioteka).
cmake_minimum_required(VERSION 3.22.1)
project(m11native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_subdirectory(m11)

add_library(m11native SHARED
        jni/m11_jni.cpp)

target_compile_options(m11native PRIVATE -Wall -Wextra)
# m11core = nativno jezgro; log = Android Logcat (__android_log_print)
target_link_libraries(m11native PRIVATE m11core log)
