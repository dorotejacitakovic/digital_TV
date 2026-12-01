// JNI granica nativnog middleware-a (TR-N03): sve native metode i svi povratni pozivi pripadaju jednoj Java klasi,
// m11.nativecore.NativeBridge.
//
// Pravila (NFR-N04):
//  - Java objekat NativeBridge i njegova klasa čuvaju se kao globalne reference; brišu se u nativeDestroy, tek pošto
//    je nit petlje zaustavljena (posle toga nema više poziva u Javu).
//  - Povratni pozivi u Javu idu samo iz niti petlje middleware-a; ona se prikači na JVM pri startu i otkači pri kraju.
//    Svaki poziv radi u sopstvenom okviru lokalnih referenci (PushLocalFrame/PopLocalFrame), jer se nit nikad ne
//    vraća u Javu i lokalne reference se inače ne bi oslobađale.
//  - Posle svakog poziva u Javu proverava se izuzetak (beleži se i briše, da ne ostane na čekanju u niti).
//  - Čitanja bafera (nit playera) broje se; nativeDestroy čeka da se završe pre brisanja objekta.
#include <jni.h>
#include <android/log.h>

#include "m11/api/NativeIptv.h"

#include <atomic>
#include <chrono>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr const char *kTag = "M11"; // isti tag kao Java middleware, da filter tag:M11 prikazuje oba ulaza
JavaVM *gVm = nullptr;
thread_local JNIEnv *tlsEnv = nullptr; // JNIEnv niti petlje (prikačene na JVM)

#if defined(__x86_64__)
constexpr const char *kAbi = "x86_64";
#elif defined(__aarch64__)
constexpr const char *kAbi = "arm64-v8a";
#else
constexpr const char *kAbi = "nepoznat ABI";
#endif

std::string versionText() {
    return std::string("m11native 0.2 (C++") + std::to_string(__cplusplus) + ", " + kAbi + ", clang "
            + std::to_string(__clang_major__) + "." + std::to_string(__clang_minor__) + ")";
}

/** Dijagnostika u Logcat: tag M11, poruka „C++: TAG: tekst“ (NFR-N03). */
class AndroidLogDiag final : public m11::Diag {
public:
    void log(char level, const std::string &tag, const std::string &msg) override {
        int prio = level == 'E' ? ANDROID_LOG_ERROR : level == 'W' ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
        __android_log_print(prio, kTag, "C++: %s: %s", tag.c_str(), msg.c_str());
    }
};

AndroidLogDiag gDiag;

std::string toStd(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

/** Okvir lokalnih referenci za jedan povratni poziv iz nativne niti. */
class LocalFrame {
public:
    explicit LocalFrame(JNIEnv *env) : env_(env), ok_(env != nullptr && env->PushLocalFrame(32) == JNI_OK) {}
    ~LocalFrame() {
        if (ok_) env_->PopLocalFrame(nullptr);
    }
    bool ok() const { return ok_; }

private:
    JNIEnv *env_;
    bool ok_;
};

void checkException(JNIEnv *env, const char *where) {
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        gDiag.e("JNI", std::string("izuzetak u Java povratnom pozivu ") + where);
    }
}

/** Nativna strana jednog NativeBridge objekta: API, listener ka Javi i player (PAL u Javi). */
class Bridge final : public m11::ApiListener, public m11::NativePlayer {
public:
    jobject self = nullptr; // globalna referenca na NativeBridge
    jclass cls = nullptr;   // globalna referenca na klasu
    jmethodID mStatus{}, mServices{}, mFinished{}, mNotice{}, mEpg{}, mVolume{}, mStreamInfo{};
    jmethodID mPrepare{}, mPlay{}, mPause{}, mStop{}, mCurrentPts{};
    std::unique_ptr<m11::NativeIptv> api;
    std::atomic<int> inflight{0};
    std::atomic<bool> closing{false};

    // ------------------------------------------------------------- niti petlje: prikačivanje na JVM
    static void attachLoopThread() {
        JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("m11-native-mw"), nullptr};
        JNIEnv *env = nullptr;
        if (gVm->AttachCurrentThread(&env, &args) == JNI_OK) {
            tlsEnv = env;
            gDiag.i("JNI", "nit petlje prikačena na JVM");
        } else {
            gDiag.e("JNI", "nit petlje nije prikačena na JVM");
        }
    }

    static void detachLoopThread() {
        if (tlsEnv != nullptr) {
            tlsEnv = nullptr;
            gVm->DetachCurrentThread();
            gDiag.i("JNI", "nit petlje otkačena od JVM-a");
        }
    }

    // ------------------------------------------------------------- ApiListener (nit petlje → Java)
    void onStatus(const m11::StatusSnapshot &s) override {
        JNIEnv *env = tlsEnv;
        LocalFrame f(env);
        if (!f.ok()) return;
        jstring sid = s.serviceId.empty() ? nullptr : env->NewStringUTF(s.serviceId.c_str());
        env->CallVoidMethod(self, mStatus, sid, jlong(s.sessionId), jlong(s.routeId), jint(s.mode), jlong(s.lagMs),
                            jboolean(s.atLive), jint(s.playingQuality), jint(s.selectedQuality), jint(s.pendingQuality),
                            jboolean(s.tuning), jint(s.volume), jboolean(s.muted), jboolean(s.videoAvailable),
                            jboolean(s.signalLost), jlong(s.bufferedMs));
        checkException(env, "onStatus");
    }

    void onServices(const std::vector<m11::Service> &list) override {
        JNIEnv *env = tlsEnv;
        LocalFrame f(env);
        if (!f.ok()) return;
        jsize n = jsize(list.size());
        jclass strCls = env->FindClass("java/lang/String");
        jobjectArray ids = env->NewObjectArray(n, strCls, nullptr);
        jobjectArray names = env->NewObjectArray(n, strCls, nullptr);
        jobjectArray locators = env->NewObjectArray(n * 3, strCls, nullptr);
        jintArray numbers = env->NewIntArray(n);
        jintArray programs = env->NewIntArray(n);
        std::vector<jint> num(static_cast<size_t>(n)), prog(static_cast<size_t>(n));
        for (jsize i = 0; i < n; i++) {
            const m11::Service &s = list[size_t(i)];
            // svaki element u sopstvenom podokviru: broj lokalnih referenci ne raste sa veličinom kataloga
            env->PushLocalFrame(8);
            env->SetObjectArrayElement(ids, i, env->NewStringUTF(s.id.c_str()));
            env->SetObjectArrayElement(names, i, env->NewStringUTF(s.name.c_str()));
            for (int q = 0; q < 3; q++) {
                const std::string &loc = s.locators[size_t(q)];
                env->SetObjectArrayElement(locators, i * 3 + q, loc.empty() ? nullptr : env->NewStringUTF(loc.c_str()));
            }
            env->PopLocalFrame(nullptr);
            num[size_t(i)] = s.number;
            prog[size_t(i)] = s.programNumber;
        }
        env->SetIntArrayRegion(numbers, 0, n, num.data());
        env->SetIntArrayRegion(programs, 0, n, prog.data());
        env->CallVoidMethod(self, mServices, ids, numbers, names, programs, locators);
        checkException(env, "onServices");
    }

    void onOperationFinished(int64_t id, m11::Command cmd, m11::Outcome o, std::optional<m11::ErrorCode> err) override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, mFinished, jlong(id), jint(cmd), jint(o), jint(err ? int(*err) : -1));
        checkException(env, "onOperationFinished");
    }

    void onNotice(m11::Notice n, bool active) override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, mNotice, jint(n), jboolean(active));
        checkException(env, "onNotice");
    }

    void onEpgChanged() override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, mEpg);
        checkException(env, "onEpgChanged");
    }

    void onVolumeOutput(float volume) override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, mVolume, jfloat(volume));
        checkException(env, "onVolumeOutput");
    }

    /**
     * Tehnički panel: PAT kao int[]{tsid, verzija, NIT PID, (program, PMT PID)…}, PMT kao
     * int[]{program, PMT PID, verzija, PCR PID, (stream_type, PID)…}; null = tabela još nije primljena.
     */
    void onStreamInfo(const m11::StreamInfoSnapshot &s) override {
        JNIEnv *env = tlsEnv;
        LocalFrame f(env);
        if (!f.ok()) return;
        jstring sid = s.serviceId.empty() ? nullptr : env->NewStringUTF(s.serviceId.c_str());
        jintArray pat = nullptr, pmt = nullptr;
        if (s.pat) {
            std::vector<jint> v{s.pat->transportStreamId, s.pat->version, s.pat->networkPid};
            for (const auto &p : s.pat->programs) {
                v.push_back(p.programNumber);
                v.push_back(p.pmtPid);
            }
            pat = env->NewIntArray(jsize(v.size()));
            env->SetIntArrayRegion(pat, 0, jsize(v.size()), v.data());
        }
        if (s.pmt) {
            std::vector<jint> v{s.pmt->programNumber, s.pmt->pmtPid, s.pmt->version, s.pmt->pcrPid};
            for (const auto &st : s.pmt->streams) {
                v.push_back(st.streamType);
                v.push_back(st.pid);
            }
            pmt = env->NewIntArray(jsize(v.size()));
            env->SetIntArrayRegion(pmt, 0, jsize(v.size()), v.data());
        }
        env->CallVoidMethod(self, mStreamInfo, sid, jint(s.quality), jint(s.psiState), pat, pmt,
                            jint(s.expectedProgramNumber), jint(s.crcErrors), jlong(s.rtpPackets), jlong(s.rtpLost),
                            jlong(s.bitrateBps), jlong(s.bufferedMs), jlong(s.bufferCapacityMs));
        checkException(env, "onStreamInfo");
    }

    // ------------------------------------------------------------- NativePlayer (nit petlje → Java player)
    void prepare(int64_t token, int64_t readerId, int64_t keyPts, bool play) override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, mPrepare, jlong(token), jlong(readerId), jlong(keyPts), jboolean(play));
        checkException(env, "playerPrepare");
    }

    void play() override { callVoid(mPlay, "playerPlay"); }
    void pause() override { callVoid(mPause, "playerPause"); }
    void stop() override { callVoid(mStop, "playerStop"); }

    int64_t currentPts() override {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return -1;
        jlong pts = env->CallLongMethod(self, mCurrentPts);
        if (env->ExceptionCheck()) {
            checkException(env, "playerCurrentPts");
            return -1;
        }
        return pts;
    }

private:
    void callVoid(jmethodID m, const char *where) {
        JNIEnv *env = tlsEnv;
        if (env == nullptr) return;
        env->CallVoidMethod(self, m);
        checkException(env, where);
    }
};

Bridge *bridge(jlong h) { return reinterpret_cast<Bridge *>(h); }

/** Ack → long: > 0 = RequestId (prihvaćeno), inače −(ErrorCode + 1) (odbijeno). */
jlong ackToLong(const m11::Ack &a) { return a.ok() ? jlong(a.requestId) : -(jlong(a.error) + 1); }

template <class F>
jlong command(jlong h, F f) {
    Bridge *b = bridge(h);
    if (b == nullptr || b->closing) return -(jlong(m11::ErrorCode::InvalidState) + 1);
    try {
        return ackToLong(f(*b->api));
    } catch (const std::exception &e) {
        gDiag.w("JNI", std::string("komanda odbijena: ") + e.what());
        return -(jlong(m11::ErrorCode::InvalidState) + 1);
    }
}

} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    gVm = vm;
    __android_log_print(ANDROID_LOG_INFO, kTag, "C++: libm11native učitan – %s", versionText().c_str());
    return JNI_VERSION_1_6;
}

#define JNI_FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_m11_nativecore_NativeBridge_##name

JNI_FN(jstring, version)(JNIEnv *env, jclass) { return env->NewStringUTF(versionText().c_str()); }

JNI_FN(jlong, nativeCreate)(JNIEnv *env, jclass, jobject self, jstring restUrl, jint restTimeoutMs, jint rtspTimeoutMs,
                          jlong tuneTimeoutMs, jlong receiveLossTimeoutMs, jlong bufferCapacityMs, jlong bufferMaxBytes,
                          jlong catalogRetryMs, jint volumeStep, jint initialVolume, jlong statusTickMs,
                          jlong liveThresholdMs, jlong qualityTimeoutMs, jlong retryFastMs, jlong retryFastWindowMs,
                          jlong retrySlowMs, jlong psiTimeoutMs) {
    auto *b = new Bridge();
    b->self = env->NewGlobalRef(self);
    jclass local = env->GetObjectClass(self);
    b->cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    b->mStatus = env->GetMethodID(b->cls, "onStatus", "(Ljava/lang/String;JJIJZIIIZIZZZJ)V");
    b->mServices = env->GetMethodID(b->cls, "onServices", "([Ljava/lang/String;[I[Ljava/lang/String;[I[Ljava/lang/String;)V");
    b->mFinished = env->GetMethodID(b->cls, "onOperationFinished", "(JIII)V");
    b->mNotice = env->GetMethodID(b->cls, "onNotice", "(IZ)V");
    b->mEpg = env->GetMethodID(b->cls, "onEpgChanged", "()V");
    b->mVolume = env->GetMethodID(b->cls, "onVolumeOutput", "(F)V");
    b->mStreamInfo = env->GetMethodID(b->cls, "onStreamInfo", "(Ljava/lang/String;II[I[IIIJJJJJ)V");
    b->mPrepare = env->GetMethodID(b->cls, "playerPrepare", "(JJJZ)V");
    b->mPlay = env->GetMethodID(b->cls, "playerPlay", "()V");
    b->mPause = env->GetMethodID(b->cls, "playerPause", "()V");
    b->mStop = env->GetMethodID(b->cls, "playerStop", "()V");
    b->mCurrentPts = env->GetMethodID(b->cls, "playerCurrentPts", "()J");
    if (env->ExceptionCheck() || !b->mStatus || !b->mServices || !b->mFinished || !b->mNotice || !b->mEpg
        || !b->mVolume || !b->mStreamInfo || !b->mPrepare || !b->mPlay || !b->mPause || !b->mStop || !b->mCurrentPts) {
        gDiag.e("JNI", "NativeBridge: povratna metoda nije pronađena");
        env->DeleteGlobalRef(b->self);
        env->DeleteGlobalRef(b->cls);
        delete b;
        return 0; // NoSuchMethodError ostaje na čekanju i prijavljuje se u Javi
    }
    m11::NativeConfig cfg;
    cfg.restBaseUrl = toStd(env, restUrl);
    cfg.restTimeoutMs = restTimeoutMs;
    cfg.rtspTimeoutMs = rtspTimeoutMs;
    cfg.tuneTimeoutMs = tuneTimeoutMs;
    cfg.receiveLossTimeoutMs = receiveLossTimeoutMs;
    cfg.bufferCapacityMs = bufferCapacityMs;
    cfg.bufferMaxBytes = bufferMaxBytes;
    cfg.catalogRetryMs = catalogRetryMs;
    cfg.volumeStep = volumeStep;
    cfg.initialVolume = initialVolume;
    cfg.statusTickMs = statusTickMs;
    cfg.liveThresholdMs = liveThresholdMs;
    cfg.qualityTimeoutMs = qualityTimeoutMs;
    cfg.retryFastMs = retryFastMs;
    cfg.retryFastWindowMs = retryFastWindowMs;
    cfg.retrySlowMs = retrySlowMs;
    cfg.psiTimeoutMs = psiTimeoutMs;
    b->api = std::make_unique<m11::NativeIptv>(cfg, *b, *b, gDiag, m11::Clock::system(), &Bridge::attachLoopThread,
                                               &Bridge::detachLoopThread);
    return reinterpret_cast<jlong>(b);
}

/** Gašenje (NFR-N04): release (rute zatvorene, niti zaustavljene i sačekane), pa čekanje čitanja u toku, pa brisanje. */
JNI_FN(void, nativeDestroy)(JNIEnv *env, jclass, jlong h) {
    Bridge *b = bridge(h);
    if (b == nullptr) return;
    b->closing = true;
    b->api->release(); // bafer zatvoren: čitanja u toku vraćaju CLOSED
    for (int i = 0; i < 500 && b->inflight > 0; i++) std::this_thread::sleep_for(std::chrono::milliseconds(10));
    b->api.reset();
    env->DeleteGlobalRef(b->self);
    env->DeleteGlobalRef(b->cls);
    gDiag.i("JNI", "NativeBridge oslobođen (globalne reference obrisane)");
    delete b;
}

JNI_FN(jint, nativeState)(JNIEnv *, jclass, jlong h) {
    Bridge *b = bridge(h);
    return b == nullptr ? jint(m11::ApiState::Closed) : jint(b->api->state());
}

JNI_FN(jlong, nativeInitialize)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.initialize(); });
}

JNI_FN(jlong, nativeRefreshServices)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.refreshServices(); });
}

JNI_FN(jlong, nativeRefreshEpg)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.refreshEpg(); });
}

JNI_FN(jlong, nativeEnsureEpgFresh)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.ensureEpgFresh(); });
}

JNI_FN(jboolean, nativeIsEpgStale)(JNIEnv *, jclass, jlong h) {
    Bridge *b = bridge(h);
    if (b == nullptr || b->closing) return JNI_FALSE;
    try {
        return b->api->isEpgStale() ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception &) {
        return JNI_FALSE;
    }
}

namespace {
/**
 * Emisije za Javu kao Object[]{String[] (id, serviceId, title, opis|null, slika|null po emisiji), long[] (početak, kraj po
 * emisiji)}; null element (nullptr) znači da emisije nema (npr. nema tekuće emisije). Poziva se iz Java niti.
 */
jobjectArray eventsToJava(JNIEnv *env, const std::vector<const m11::EpgEvent *> &events) {
    jsize n = jsize(events.size());
    jclass strCls = env->FindClass("java/lang/String");
    jclass objCls = env->FindClass("java/lang/Object");
    jobjectArray strs = env->NewObjectArray(n * 5, strCls, nullptr);
    jlongArray times = env->NewLongArray(n * 2);
    std::vector<jlong> t(size_t(n) * 2, 0);
    for (jsize i = 0; i < n; i++) {
        const m11::EpgEvent *e = events[size_t(i)];
        if (e == nullptr) continue;
        env->PushLocalFrame(8);
        env->SetObjectArrayElement(strs, i * 5, env->NewStringUTF(e->id.c_str()));
        env->SetObjectArrayElement(strs, i * 5 + 1, env->NewStringUTF(e->serviceId.c_str()));
        env->SetObjectArrayElement(strs, i * 5 + 2, env->NewStringUTF(e->title.c_str()));
        if (e->description) env->SetObjectArrayElement(strs, i * 5 + 3, env->NewStringUTF(e->description->c_str()));
        if (e->image) env->SetObjectArrayElement(strs, i * 5 + 4, env->NewStringUTF(e->image->c_str()));
        env->PopLocalFrame(nullptr);
        t[size_t(i) * 2] = e->startUtcMs;
        t[size_t(i) * 2 + 1] = e->endUtcMs;
    }
    env->SetLongArrayRegion(times, 0, n * 2, t.data());
    jobjectArray out = env->NewObjectArray(2, objCls, nullptr);
    env->SetObjectArrayElement(out, 0, strs);
    env->SetObjectArrayElement(out, 1, times);
    env->DeleteLocalRef(strs);
    env->DeleteLocalRef(times);
    env->DeleteLocalRef(strCls);
    env->DeleteLocalRef(objCls);
    return out;
}
} // namespace

JNI_FN(jobjectArray, nativeGetEpg)(JNIEnv *env, jclass, jlong h, jstring serviceId, jlong fromUtcMs, jlong toUtcMs) {
    Bridge *b = bridge(h);
    std::vector<m11::EpgEvent> events;
    if (b != nullptr && !b->closing) {
        try {
            events = b->api->getEpg(toStd(env, serviceId), fromUtcMs, toUtcMs);
        } catch (const std::exception &) {
        }
    }
    std::vector<const m11::EpgEvent *> ptrs;
    for (const auto &e : events) ptrs.push_back(&e);
    return eventsToJava(env, ptrs);
}

/** Tekuća i sledeća emisija: dva mesta (now, next) u formatu eventsToJava; stale je u nativeIsEpgStale. */
JNI_FN(jobjectArray, nativeGetNowNext)(JNIEnv *env, jclass, jlong h, jstring serviceId) {
    Bridge *b = bridge(h);
    m11::NowNext nn;
    if (b != nullptr && !b->closing) {
        try {
            nn = b->api->getNowNext(toStd(env, serviceId));
        } catch (const std::exception &) {
        }
    }
    return eventsToJava(env, {nn.now ? &*nn.now : nullptr, nn.next ? &*nn.next : nullptr});
}

JNI_FN(jlong, nativeTune)(JNIEnv *env, jclass, jlong h, jstring serviceId) {
    std::string id = toStd(env, serviceId);
    return command(h, [&](m11::NativeIptv &a) { return a.tune(id); });
}

JNI_FN(jlong, nativeTuneDefault)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.tuneDefault(); });
}

JNI_FN(jlong, nativeTuneNumber)(JNIEnv *, jclass, jlong h, jint number) {
    return command(h, [&](m11::NativeIptv &a) { return a.tuneNumber(number); });
}

JNI_FN(jlong, nativePause)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.pause(); });
}

JNI_FN(jlong, nativeResume)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.resume(); });
}

JNI_FN(jlong, nativeGoLive)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.goLive(); });
}

JNI_FN(jlong, nativeSetQuality)(JNIEnv *, jclass, jlong h, jint quality) {
    if (quality < 0 || quality > 2) return -(jlong(m11::ErrorCode::InvalidState) + 1);
    return command(h, [&](m11::NativeIptv &a) { return a.setQuality(m11::Quality(quality)); });
}

JNI_FN(jlong, nativeZap)(JNIEnv *, jclass, jlong h, jint direction) {
    return command(h, [&](m11::NativeIptv &a) { return a.zap(direction); });
}

JNI_FN(jlong, nativeVolumeStep)(JNIEnv *, jclass, jlong h, jint direction) {
    return command(h, [&](m11::NativeIptv &a) { return a.volumeStep(direction); });
}

JNI_FN(jlong, nativeSetVolume)(JNIEnv *, jclass, jlong h, jint level) {
    return command(h, [&](m11::NativeIptv &a) { return a.setVolume(level); });
}

JNI_FN(jlong, nativeSetMuted)(JNIEnv *, jclass, jlong h, jboolean muted) {
    return command(h, [&](m11::NativeIptv &a) { return a.setMuted(muted == JNI_TRUE); });
}

JNI_FN(jlong, nativeToggleMute)(JNIEnv *, jclass, jlong h) {
    return command(h, [](m11::NativeIptv &a) { return a.toggleMute(); });
}

JNI_FN(void, nativeReportInvalidNumber)(JNIEnv *, jclass, jlong h) {
    Bridge *b = bridge(h);
    if (b != nullptr && !b->closing) b->api->reportInvalidNumber();
}

JNI_FN(void, nativeEndTvSession)(JNIEnv *, jclass, jlong h) {
    Bridge *b = bridge(h);
    if (b == nullptr || b->closing) return;
    try {
        b->api->endTvSession();
    } catch (const std::exception &e) {
        gDiag.w("JNI", std::string("endTvSession: ") + e.what());
    }
}

JNI_FN(void, nativeApplyVolume)(JNIEnv *, jclass, jlong h) {
    Bridge *b = bridge(h);
    if (b != nullptr && !b->closing) b->api->applyVolume();
}

JNI_FN(jstring, nativeAdjacentServiceId)(JNIEnv *env, jclass, jlong h, jstring from, jint direction) {
    Bridge *b = bridge(h);
    if (b == nullptr || b->closing) return nullptr;
    try {
        std::string id = b->api->adjacentServiceId(toStd(env, from), direction);
        return id.empty() ? nullptr : env->NewStringUTF(id.c_str());
    } catch (const std::exception &) {
        return nullptr;
    }
}

JNI_FN(jstring, nativeServiceIdByNumber)(JNIEnv *env, jclass, jlong h, jint number) {
    Bridge *b = bridge(h);
    if (b == nullptr || b->closing) return nullptr;
    try {
        std::string id = b->api->serviceIdByNumber(number);
        return id.empty() ? nullptr : env->NewStringUTF(id.c_str());
    } catch (const std::exception &) {
        return nullptr;
    }
}

/** Nit playera čita MPEG-TS iz nativnog Timeshift bafera (D7–D8). Blokira najviše timeoutMs. */
JNI_FN(jint, nativeRead)(JNIEnv *env, jclass, jlong h, jlong readerId, jbyteArray dst, jint off, jint len,
                        jlong timeoutMs) {
    Bridge *b = bridge(h);
    if (b == nullptr) return m11::TimeshiftBuffer::kReadClosed;
    b->inflight++;
    if (b->closing) {
        b->inflight--;
        return m11::TimeshiftBuffer::kReadClosed;
    }
    thread_local std::vector<uint8_t> tmp;
    if (tmp.size() < size_t(len)) tmp.resize(size_t(len));
    int n = b->api->read(readerId, tmp.data(), len, timeoutMs);
    if (n > 0) env->SetByteArrayRegion(dst, off, n, reinterpret_cast<const jbyte *>(tmp.data()));
    b->inflight--;
    return n;
}

JNI_FN(void, nativeOnFirstFrame)(JNIEnv *, jclass, jlong h, jlong token) {
    Bridge *b = bridge(h);
    if (b != nullptr && !b->closing) b->api->onFirstFrame(token);
}

JNI_FN(void, nativeOnReadExpired)(JNIEnv *, jclass, jlong h, jlong token) {
    Bridge *b = bridge(h);
    if (b != nullptr && !b->closing) b->api->onReadExpired(token);
}

JNI_FN(void, nativeOnPlaybackError)(JNIEnv *env, jclass, jlong h, jlong token, jstring message) {
    Bridge *b = bridge(h);
    if (b != nullptr && !b->closing) b->api->onPlaybackError(token, toStd(env, message));
}
