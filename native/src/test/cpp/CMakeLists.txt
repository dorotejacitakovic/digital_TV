# C++ testovi nativnog jezgra (m11core). Prevode se NDK-om kao izvršni fajl i pokreću na emulatoru:
#   powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1
# Samo standardna biblioteka C++17 (TR-N05 b): sopstveni mali skup provera u test.h.
cmake_minimum_required(VERSION 3.22.1)
project(m11native_tests LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp/m11 m11core)

add_executable(m11native_tests
        test_main.cpp
        SynthTs.cpp
        Crc32MpegTest.cpp
        PsiParserTest.cpp
        TimeshiftBufferTest.cpp
        RtpReceiverTest.cpp
        RouteIntegrationTest.cpp
        NativeIptvTest.cpp
        JsonTest.cpp
        EpgTest.cpp
        RestClientTest.cpp)

target_compile_options(m11native_tests PRIVATE -Wall -Wextra)
target_link_libraries(m11native_tests PRIVATE m11core)
