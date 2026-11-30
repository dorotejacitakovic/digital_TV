# m11core – nativno DTV jezgro bez JNI-ja (statička biblioteka). Koriste je libm11native.so i C++ testovi
# (native/src/test/cpp), pa se isti kod testira i pokreće u aplikaciji.
add_library(m11core STATIC
        platform/Clock.cpp
        platform/Diag.cpp
        platform/EventLoop.cpp
        platform/Http.cpp
        json/Json.cpp
        service/Epg.cpp
        service/Services.cpp
        api/NativeIptv.cpp
        buffer/TimeshiftBuffer.cpp
        rtsp/RtspClient.cpp
        rtp/RtpReceiver.cpp
        rtp/UdpRtpSource.cpp
        session/MediaRoute.cpp
        stream/StreamInfoTracker.cpp
        ts/Crc32Mpeg.cpp
        ts/SectionAssembler.cpp
        ts/PsiTables.cpp
        ts/PsiParser.cpp)

target_include_directories(m11core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/..)
target_compile_features(m11core PUBLIC cxx_std_17)
target_compile_options(m11core PRIVATE -Wall -Wextra)
