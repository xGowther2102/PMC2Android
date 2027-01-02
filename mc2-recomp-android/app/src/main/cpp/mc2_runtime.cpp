// ---------------------------------------------------------------------------
//  mc2rt — runtime Android del port de Midnight Club II (PC, PE32) a ARM64.
//
//  Responsabilidades:
//    * Mapear mc2.exe en el espacio de direcciones invitado de 512 MB.
//    * Ejecutar el codigo recompilado en un hilo propio con pila de 16 MB.
//    * Traducir los lotes D3D9 generados por pc_runtime.c a OpenGL ES 3.x
//      en un unico hilo de render con contexto EGL propio.
//    * Exponer un contrato JNI estrecho y no bloqueante para la capa Java.
//
//  Reglas de ciclo de vida:
//    * detach() solo senaliza; nunca hace join desde el UI thread.
//    * shutdown() es el unico punto que une hilos y libera memoria invitada.
//    * El hilo de render es el propietario exclusivo de ANativeWindow y EGL.
// ---------------------------------------------------------------------------

#include <jni.h>

#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>

#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>

#include <dlfcn.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <unistd.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cerrno>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>
#include <pthread.h>
#include <aaudio/AAudio.h>

#include "pc_runtime.h"

// --- GL_EXT_disjoint_timer_query (medicion de tiempo real de GPU) ---
// Constantes de la extension; se usan literales para no depender del header.
#define MC2GL_TIME_ELAPSED_EXT       0x88BF
#define MC2GL_QUERY_RESULT_AVAILABLE 0x8867
#define MC2GL_QUERY_RESULT_EXT       0x8866
#define MC2GL_GPU_DISJOINT_EXT       0x8FBB
typedef void (*MC2PFN_GEN_QUERIES)(GLsizei, GLuint *);
typedef void (*MC2PFN_DEL_QUERIES)(GLsizei, const GLuint *);
typedef void (*MC2PFN_BEGIN_QUERY)(GLenum, GLuint);
typedef void (*MC2PFN_END_QUERY)(GLenum);
typedef void (*MC2PFN_GET_QUERYIV)(GLuint, GLenum, GLint *);
typedef void (*MC2PFN_GET_QUERYUI64V)(GLuint, GLenum, GLuint64 *);

#define LOG_TAG "MC2RT"
#ifdef NDEBUG
#define LOGI(...) do { if (0) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__); } while (0)
#define PORTDBG(...) do { if (0) __android_log_print(ANDROID_LOG_INFO, "PortDebug", __VA_ARGS__); } while (0)
#else
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
/* Tag unico de diagnostico: adb logcat -s PortDebug */
#define PORTDBG(...) __android_log_print(ANDROID_LOG_INFO, "PortDebug", __VA_ARGS__)
#endif
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifndef EGL_OPENGL_ES3_BIT_KHR
#define EGL_OPENGL_ES3_BIT_KHR 0x0040
#endif

// ---------------------------------------------------------------------------
// Estado global
// ---------------------------------------------------------------------------

namespace {

void mc2LogEventf(const char *fmt, ...) {
    char buf[384];
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    mc2_pc_log_event(buf);
    PORTDBG("%s", buf);
}

std::atomic<bool> gRunning{false};
std::atomic<bool> gAttached{false};
std::atomic<bool> gRenderThreadAlive{false};
std::atomic<bool> gShuttingDown{false};
std::atomic<int> gFps{0};
std::atomic<int> gGameFps{0};
std::atomic<int> gFrameTenthsMs{0};   // pared por frame: trabajo + espera de vsync
std::atomic<int> gRenderTenthsMs{0};  // trabajo de CPU sin contar eglSwapBuffers
std::atomic<int> gGpuTenthsMs{0};     // GPU real via GL_EXT_disjoint_timer_query
std::atomic<int> gFrames{0};
std::atomic<int> gWidth{0};
std::atomic<int> gHeight{0};

std::atomic<int> gRenderer{0};   // 0 = GLES3, 1 = GLES2
std::atomic<int> gScale{100};    // 50..100 (%)
std::atomic<int> gFpsCap{60};    // 0 = sin limite
std::atomic<bool> gLinear{true};
std::atomic<bool> gVsync{true};
std::atomic<int> gAnisoLevel{8};
std::atomic<bool> gDepth24{true};
std::atomic<bool> gFogEnabled{true};
std::atomic<int> gMsaaSamples{0};
std::atomic<bool> gBloomEnabled{true};
std::atomic<bool> gFxaaEnabled{true};
std::atomic<bool> gNightEnhance{true};
std::atomic<bool> gMc2HookShader{false};
std::atomic<float> gMc2HookFogMult{1.0f};
std::atomic<bool> gMipmapsEnabled{true};
std::atomic<int> gAspectMode{0};        // 0 = 16:9, 1 = Pantalla completa, 2 = 4:3
std::atomic<int> gWidescreenFix{1};     // 1 = Hor+ correction enabled
std::atomic<int> gWidescreenFov{100};   // 85..125 (%)
std::atomic<int> gBloomStrength{42};    // 10..100 (%)
std::atomic<int> gGammaPercent{100};    // 80..130 (%)
std::atomic<bool> gDitherEnabled{false};
std::atomic<bool> gHwVtxEnabled{true};
std::atomic<int> gAudioSampleRate{44100};
std::atomic<int> gAudioChannels{2};

std::mutex gMutex;
std::string gError;
std::string gGlInfo;
std::string gWorkDir;
std::string gDataDir;
std::string gLaunchArgs = "-skipintro";

std::thread gThread;
ANativeWindow *gWindow = nullptr;   // propiedad exclusiva del hilo de render

std::atomic<bool> gPcImageLoaded{false};
std::atomic<bool> gPcThreadRunning{false};
std::atomic<bool> gPcExited{false};
std::atomic<int> gPcExitCode{0};
pthread_t gPcThread = 0;
bool gPcThreadCreated = false;

/* gWorkDir/gDataDir se escriben desde el UI thread (init) y se leen desde el
   hilo del juego. Las copias bajo mutex eliminan el use-after-free del
   gWorkDir.c_str() original, que se guardaba en un array de const char*. */
std::string snapshotDataDir() {
    std::lock_guard<std::mutex> lock(gMutex);
    return gDataDir;
}

std::string snapshotWorkDir() {
    std::lock_guard<std::mutex> lock(gMutex);
    return gWorkDir;
}

bool hasGameAssets(const std::string &dir) {
    if (dir.empty()) return false;
    struct stat st{};
    return stat((dir + "/assets_p.dat").c_str(), &st) == 0;
}

static char gCrashLogPath[512] = {};
static char gCrashGlInfo[128] = "unknown";
static std::atomic<bool> gCrashInstalled{false};

static void crashWriteStr(int fd, const char *s) {
    if (!s) return;
    size_t n = 0;
    while (s[n]) n++;
    if (n > 0) (void)write(fd, s, n);
}

static void crashWriteDec(int fd, long long v) {
    char buf[32];
    int i = 0;
    unsigned long long u;
    if (v < 0) {
        crashWriteStr(fd, "-");
        u = (unsigned long long)(-(v + 1)) + 1ULL;
    } else {
        u = (unsigned long long)v;
    }
    if (u == 0) {
        crashWriteStr(fd, "0");
        return;
    }
    while (u > 0 && i < 31) {
        buf[i++] = (char)('0' + (u % 10ULL));
        u /= 10ULL;
    }
    char out[32];
    for (int j = 0; j < i; j++) out[j] = buf[i - 1 - j];
    (void)write(fd, out, (size_t)i);
}

static void crashWriteHex(int fd, uintptr_t v) {
    static const char kHex[] = "0123456789abcdef";
    char buf[18];
    buf[0] = '0';
    buf[1] = 'x';
    for (int i = 0; i < 16; i++) {
        buf[2 + i] = kHex[(v >> ((15 - i) * 4)) & 0xFu];
    }
    (void)write(fd, buf, 18);
}

static void mc2CrashSignalHandler(int sig, siginfo_t *info, void *) {
    if (gCrashLogPath[0] != '\0') {
        int fd = open(gCrashLogPath, O_WRONLY | O_CREAT | O_TRUNC, 0644);
        if (fd >= 0) {
            uint32_t g_esp_s = 0u, last_icall = 0u, bi_mask = 0u, tr_mask = 0u;
            int mc2h_on = 0, mod_fds = 0;
            const char *ring_tail = mc2_pc_get_crash_snapshot(
                    &g_esp_s, &last_icall, &bi_mask, &tr_mask, &mc2h_on, &mod_fds);
            crashWriteStr(fd, "[CRASH] build=mc2rt signal=");
            crashWriteDec(fd, sig);
            crashWriteStr(fd, " addr=");
            crashWriteHex(fd, info ? (uintptr_t)info->si_addr : 0u);
            crashWriteStr(fd, " frames=");
            crashWriteDec(fd, gFrames.load(std::memory_order_relaxed));
            crashWriteStr(fd, " draws=");
            crashWriteDec(fd, mc2_pc_get_draw_calls());
            crashWriteStr(fd, " fps=");
            crashWriteDec(fd, gFps.load(std::memory_order_relaxed));
            crashWriteStr(fd, " esp=");
            crashWriteHex(fd, g_esp_s);
            crashWriteStr(fd, " last_icall=");
            crashWriteHex(fd, last_icall);
            crashWriteStr(fd, " mc2h=");
            crashWriteDec(fd, mc2h_on);
            crashWriteStr(fd, " mod_fds=");
            crashWriteDec(fd, mod_fds);
            crashWriteStr(fd, " cheat_bi=");
            crashWriteHex(fd, bi_mask);
            crashWriteStr(fd, " cheat_tr=");
            crashWriteHex(fd, tr_mask);
            crashWriteStr(fd, " gl=");
            crashWriteStr(fd, gCrashGlInfo);
            crashWriteStr(fd, "\n--- RING TAIL ---\n");
            if (ring_tail && ring_tail[0] != '\0') {
                crashWriteStr(fd, ring_tail);
            }
            close(fd);
        }
    }
    raise(sig);
}

static void installCrashHandler(const std::string &workDir) {
    if (workDir.empty() || gCrashInstalled.exchange(true)) return;
    const std::string logsDir = workDir + "/logs";
    mkdir(logsDir.c_str(), 0770);
    const std::string curLog = logsDir + "/mc2_crash.log";
    const std::string prevLog = logsDir + "/mc2_crash.prev.log";
    rename(curLog.c_str(), prevLog.c_str());
    std::snprintf(gCrashLogPath, sizeof(gCrashLogPath), "%s", curLog.c_str());
    struct sigaction sa{};
    sa.sa_sigaction = mc2CrashSignalHandler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_SIGINFO | SA_RESETHAND;
    const int sigs[] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL};
    for (int s : sigs) {
        sigaction(s, &sa, nullptr);
    }
}

static void pinCurrentThreadBigCores(const char *tag) {
    prctl(PR_SET_TIMERSLACK, 1UL, 0, 0, 0);
    unsigned long freqs[16] = {};
    unsigned long minFreq = ~0UL;
    unsigned long maxFreq = 0UL;
    int valid = 0;
    for (int cpu = 0; cpu < 16; cpu++) {
        char path[96];
        std::snprintf(path, sizeof(path),
                      "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
        FILE *f = fopen(path, "r");
        if (!f) continue;
        unsigned long val = 0;
        if (fscanf(f, "%lu", &val) == 1 && val > 0) {
            freqs[cpu] = val;
            if (val < minFreq) minFreq = val;
            if (val > maxFreq) maxFreq = val;
            valid++;
        }
        fclose(f);
    }
    if (valid >= 2 && maxFreq > minFreq) {
        cpu_set_t set;
        CPU_ZERO(&set);
        unsigned int mask = 0;
        for (int cpu = 0; cpu < 16; cpu++) {
            if (freqs[cpu] > minFreq) {
                CPU_SET(cpu, &set);
                mask |= (1u << cpu);
            }
        }
        if (mask != 0) {
            int rc = sched_setaffinity(0, sizeof(set), &set);
            PORTDBG("[SCHED] %s pinned mask=0x%x rc=%d", tag, mask, rc);
        }
    }
}

struct AdpfHelper {
    using FnGetManager = void *(*)();
    using FnCreateSession = void *(*)(void *, const int32_t *, size_t, int64_t);
    using FnReportWork = int (*)(void *, int64_t);
    using FnUpdateTarget = int (*)(void *, int64_t);
    using FnCloseSession = void (*)(void *);

    void *lib = nullptr;
    void *mgr = nullptr;
    void *session = nullptr;
    FnGetManager pGetManager = nullptr;
    FnCreateSession pCreateSession = nullptr;
    FnReportWork pReportWork = nullptr;
    FnUpdateTarget pUpdateTarget = nullptr;
    FnCloseSession pCloseSession = nullptr;
    int64_t lastTargetNs = 0;

    void open(int32_t tid, int64_t targetNs) {
        lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
        if (!lib) return;
        pGetManager = reinterpret_cast<FnGetManager>(dlsym(lib, "APerformanceHint_getManager"));
        pCreateSession = reinterpret_cast<FnCreateSession>(dlsym(lib, "APerformanceHint_createSession"));
        pReportWork = reinterpret_cast<FnReportWork>(dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
        pUpdateTarget = reinterpret_cast<FnUpdateTarget>(dlsym(lib, "APerformanceHint_updateTargetWorkDuration"));
        pCloseSession = reinterpret_cast<FnCloseSession>(dlsym(lib, "APerformanceHint_closeSession"));
        if (!pGetManager || !pCreateSession || !pReportWork || !pCloseSession) return;
        mgr = pGetManager();
        if (!mgr) return;
        session = pCreateSession(mgr, &tid, 1, targetNs);
        if (session) {
            lastTargetNs = targetNs;
            PORTDBG("[ADPF] sesion activa tid=%d target=%lld us", (int)tid, (long long)(targetNs / 1000LL));
        }
    }

    void updateTarget(int64_t targetNs) {
        if (!session || !pUpdateTarget || targetNs == lastTargetNs || targetNs <= 0) return;
        if (pUpdateTarget(session, targetNs) == 0) {
            lastTargetNs = targetNs;
        }
    }

    void report(int64_t workNs) {
        if (!session || !pReportWork) return;
        (void)pReportWork(session, std::max<int64_t>(100000LL, workNs));
    }

    void close() {
        if (session && pCloseSession) {
            pCloseSession(session);
            session = nullptr;
        }
        if (lib) {
            dlclose(lib);
            lib = nullptr;
        }
    }
};

void *pcGameThreadEntry(void *) {
    pinCurrentThreadBigCores("pc-game");
    const std::string work = snapshotWorkDir();
    std::string data = snapshotDataDir();

    if (!hasGameAssets(data)) {
        /* Compatibilidad con instalaciones anteriores que aun conservan el
           permiso MANAGE_EXTERNAL_STORAGE. En un dispositivo limpio (API 30+)
           estas rutas no existen: lo acabamos de verificar en un POCO F3. */
        const std::string legacy[] = {
                "/sdcard/Games/Midnight Club II",
                "/storage/emulated/0/Games/Midnight Club II"
        };
        for (const std::string &cand : legacy) {
            if (hasGameAssets(cand)) {
                data = cand;
                break;
            }
        }
    }
    if (!hasGameAssets(data)) {
        LOGW("No se encontro assets_p.dat. Ruta de datos: %s", data.c_str());
        if (data.empty()) data = work;
    }

    LOGI("Using game data directory: %s", data.c_str());
    PORTDBG("[DATA] directorio efectivo del juego: %s", data.c_str());
    mc2_pc_set_paths(data.c_str(), work.c_str());
    /* Win32 siempre incluye el ejecutable como argv[0]. Se restaura por
       fidelidad a la API. VERIFICADO: el juego imprime sus propios
       "ARGS: mc.exe -path=. -archive=assets_p.dat" y NO consume GetCommandLineA,
       por lo que -skipintro NO suprime las cinematicas. Los 6 errores de Bink
       siguen apareciendo y se documentan como limitacion de la Etapa 3. */
    std::string extraArgs;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        extraArgs = gLaunchArgs;
    }
    std::string cmd = "mc2.exe -path=. -archive=assets_p.dat";
    if (!extraArgs.empty()) {
        cmd += " ";
        cmd += extraArgs;
    }
    mc2_pc_set_cmdline(cmd.c_str());
    int rc = mc2_pc_run_loaded();
    gPcExitCode = rc;
    gPcThreadRunning = false;
    if (!gShuttingDown.load()) {
        gPcExited = true;
    }
    LOGI("PC recompiled game thread finished with rc=%d", rc);
    return nullptr;
}

void startPcGameThreadIfNeeded() {
    if (!gPcImageLoaded.load() || gPcThreadCreated || gPcExited.load()) return;
    bool expected = false;
    if (!gPcThreadRunning.compare_exchange_strong(expected, true)) return;
    gPcExited = false;

    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 16u * 1024u * 1024u);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_JOINABLE);
    if (pthread_create(&gPcThread, &attr, pcGameThreadEntry, nullptr) != 0) {
        gPcThreadRunning = false;
        LOGE("pthread_create failed for pcGameThreadEntry");
    } else {
        gPcThreadCreated = true;
    }
    pthread_attr_destroy(&attr);
}

void setError(const std::string &e) {
    std::lock_guard<std::mutex> lock(gMutex);
    gError = e;
    LOGE("%s", e.c_str());
}

// ---------------------------------------------------------------------------
// EGL / GLES
// ---------------------------------------------------------------------------

EGLConfig chooseConfig(EGLDisplay dpy, int version, EGLint surfaceType) {
    EGLint renderBit = version >= 3 ? EGL_OPENGL_ES3_BIT_KHR : EGL_OPENGL_ES2_BIT;
    EGLConfig cfg = nullptr;
    EGLint n = 0;
    if (gDepth24.load()) {
        EGLint attribs24[] = {
                EGL_RENDERABLE_TYPE, renderBit,
                EGL_SURFACE_TYPE, surfaceType,
                EGL_RED_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_BLUE_SIZE, 8,
                EGL_ALPHA_SIZE, 8,
                EGL_DEPTH_SIZE, 24,
                EGL_STENCIL_SIZE, 8,
                EGL_NONE
        };
        if (eglChooseConfig(dpy, attribs24, &cfg, 1, &n) && n >= 1) {
            return cfg;
        }
    }
    EGLint attribsStencil[] = {
            EGL_RENDERABLE_TYPE, renderBit,
            EGL_SURFACE_TYPE, surfaceType,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_DEPTH_SIZE, 16,
            EGL_STENCIL_SIZE, 8,
            EGL_NONE
    };
    if (eglChooseConfig(dpy, attribsStencil, &cfg, 1, &n) && n >= 1) {
        return cfg;
    }
    EGLint attribs[] = {
            EGL_RENDERABLE_TYPE, renderBit,
            EGL_SURFACE_TYPE, surfaceType,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_DEPTH_SIZE, 16,
            EGL_NONE
    };
    if (!eglChooseConfig(dpy, attribs, &cfg, 1, &n) || n < 1) {
        return nullptr;
    }
    return cfg;
}

EGLContext createContext(EGLDisplay dpy, EGLConfig cfg, int version) {
    const EGLint a2[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
    const EGLint a3[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT,
                                      version >= 3 ? a3 : a2);
    if (ctx == EGL_NO_CONTEXT && version >= 3) {
        ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, a2);
    }
    return ctx;
}

static const char *kVertexShader =
        "attribute vec2 aPos;\n"
        "varying vec2 vUv;\n"
        "void main() {\n"
        "  vUv = aPos * 0.5 + 0.5;\n"
        "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
        "}\n";

static const char *kFragmentShader =
        "precision mediump float;\n"
        "varying vec2 vUv;\n"
        "uniform float uTime;\n"
        "uniform vec2 uRes;\n"
        "void main() {\n"
        "  vec2 p = vUv;\n"
        "  float wave = 0.5 + 0.5 * sin(uTime * 0.8 + p.x * 6.2831);\n"
        "  vec3 base = mix(vec3(0.03, 0.05, 0.09), vec3(0.10, 0.22, 0.55), p.y);\n"
        "  base *= 0.65 + 0.35 * wave;\n"
        "  float diag = fract((p.x + p.y) * 1.6 - uTime * 0.12);\n"
        "  float band = smoothstep(0.46, 0.50, diag) * (1.0 - smoothstep(0.50, 0.54, diag));\n"
        "  base += vec3(1.0, 0.35, 0.22) * band * 0.22;\n"
        "  vec2 g = abs(fract(p * uRes / 48.0) - 0.5);\n"
        "  base += vec3(0.045) * step(0.47, max(g.x, g.y));\n"
        "  gl_FragColor = vec4(base, 1.0);\n"
        "}\n";

static const char *kD3DVertexShader =
        "attribute vec4 aPos;\n"
        "attribute vec4 aCol;\n"
        "attribute vec2 aUv;\n"
        "attribute vec2 aUv1;\n"
        "uniform float uFlipY;\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying vec2 vUv1;\n"
        "varying float vFogDepth;\n"
        "void main() {\n"
        "  vCol = aCol;\n"
        "  vUv = aUv;\n"
        "  vUv1 = aUv1;\n"
        "  vFogDepth = aPos.w;\n"
        "  gl_Position = vec4(aPos.x, aPos.y * uFlipY, aPos.z, aPos.w);\n"
        "}\n";

static const char *kD3DFragmentShader =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        "precision highp float;\n"
        "#else\n"
        "precision mediump float;\n"
        "#endif\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying vec2 vUv1;\n"
        "varying float vFogDepth;\n"
        "uniform sampler2D uTex;\n"
        "uniform sampler2D uTex1;\n"
        "uniform samplerCube uCubeTex1;\n"
        "uniform float uUseTexRgb;\n"
        "uniform float uUseTexA;\n"
        "uniform float uHasTex1;\n"
        "uniform float uHasCube1;\n"
        "uniform float uColorOp1;\n"
        "uniform float uAlphaOp1;\n"
        "uniform float uColor1Arg1;\n"
        "uniform float uColor1Arg2;\n"
        "uniform float uAlpha1Arg1;\n"
        "uniform float uAlpha1Arg2;\n"
        "uniform vec4 uTFactor;\n"
        "uniform float uAlphaTest;\n"
        "uniform float uAlphaFunc;\n"
        "uniform float uAlphaRef;\n"
        "uniform float uColorkeyDiscard;\n"
        "uniform float uFogEnable;\n"
        "uniform float uFogMode;\n"
        "uniform vec3 uFogColor;\n"
        "uniform float uFogStart;\n"
        "uniform float uFogEnd;\n"
        "uniform float uFogDensity;\n"
        "uniform float uMc2HookShader;\n"
        "vec3 selectRgb(int arg, vec4 cur, vec4 t1, vec4 dif, vec4 tf) {\n"
        "  int base = arg - (arg / 16) * 16;\n"
        "  vec4 s = cur;\n"
        "  if (base == 0) s = dif;\n"
        "  else if (base == 2) s = t1;\n"
        "  else if (base == 3) s = tf;\n"
        "  vec3 res = (arg >= 32) ? vec3(s.a) : s.rgb;\n"
        "  int hi = arg - (arg / 32) * 32;\n"
        "  if (hi >= 16) res = vec3(1.0) - res;\n"
        "  return res;\n"
        "}\n"
        "float selectA(int arg, float cur, float t1, float dif, float tf) {\n"
        "  int base = arg - (arg / 16) * 16;\n"
        "  float res = cur;\n"
        "  if (base == 0) res = dif;\n"
        "  else if (base == 2) res = t1;\n"
        "  else if (base == 3) res = tf;\n"
        "  int hi = arg - (arg / 32) * 32;\n"
        "  if (hi >= 16) res = 1.0 - res;\n"
        "  return res;\n"
        "}\n"
        "void main() {\n"
        "  vec4 c = vCol;\n"
        "  if (uUseTexRgb > 0.5 || uUseTexA > 0.5) {\n"
        "    vec4 tc = texture2D(uTex, vUv);\n"
        "    if (uUseTexRgb > 0.5) c.rgb = tc.rgb * vCol.rgb;\n"
        "    if (uUseTexA > 0.5) c.a = tc.a * vCol.a;\n"
        "  }\n"
        "  int cop1 = int(uColorOp1 + 0.5);\n"
        "  int aop1 = int(uAlphaOp1 + 0.5);\n"
        "  if (cop1 > 1 || aop1 > 1) {\n"
        "    vec2 cn = clamp(vec2(vUv1.x * 2.0 - 1.0, 1.0 - vUv1.y * 2.0), -1.0, 1.0);\n"
        "    float cz = -sqrt(max(0.08, 1.0 - dot(cn, cn) * 0.72));\n"
        "    vec3 cubeDir = normalize(vec3(cn, cz));\n"
        "    vec4 t1 = (uHasCube1 > 0.5) ? textureCube(uCubeTex1, cubeDir)\n"
        "            : ((uHasTex1 > 0.5) ? texture2D(uTex1, vUv1) : vec4(1.0));\n"
        "    vec4 cur = c;\n"
        "    if (cop1 > 1) {\n"
        "      vec3 a1 = selectRgb(int(uColor1Arg1 + 0.5), cur, t1, vCol, uTFactor);\n"
        "      vec3 a2 = selectRgb(int(uColor1Arg2 + 0.5), cur, t1, vCol, uTFactor);\n"
        "      if (cop1 == 2) c.rgb = a1;\n"
        "      else if (cop1 == 3) c.rgb = a2;\n"
        "      else if (cop1 == 4) c.rgb = a1 * a2;\n"
        "      else if (cop1 == 5) c.rgb = clamp(a1 * a2 * 2.0, 0.0, 1.0);\n"
        "      else if (cop1 == 6) c.rgb = clamp(a1 * a2 * 4.0, 0.0, 1.0);\n"
        "      else if (cop1 == 7) c.rgb = clamp(a1 + a2, 0.0, 1.0);\n"
        "      else if (cop1 == 11) c.rgb = clamp(a1 + a2 * (1.0 - a1), 0.0, 1.0);\n"
        "      else if (cop1 == 12) c.rgb = mix(a2, a1, vCol.a);\n"
        "      else if (cop1 == 13) c.rgb = mix(a2, a1, t1.a);\n"
        "      else if (cop1 == 14) c.rgb = mix(a2, a1, uTFactor.a);\n"
        "      else if (cop1 == 16) c.rgb = mix(a2, a1, cur.a);\n"
        "      else c.rgb = a1 * a2;\n"
        "    }\n"
        "    if (uMc2HookShader > 0.5 && (uHasCube1 > 0.5 || cop1 == 7 || cop1 == 11)) {\n"
        "      float lum = dot(c.rgb, vec3(0.299, 0.587, 0.114));\n"
        "      float specBoost = pow(max(clamp(lum, 0.0, 1.0), 1e-4), 1.65) * 0.22;\n"
        "      c.rgb = clamp(c.rgb * 1.08 + vec3(specBoost), 0.0, 1.0);\n"
        "    }\n"
        "    if (aop1 > 1) {\n"
        "      float aa1 = selectA(int(uAlpha1Arg1 + 0.5), cur.a, t1.a, vCol.a, uTFactor.a);\n"
        "      float aa2 = selectA(int(uAlpha1Arg2 + 0.5), cur.a, t1.a, vCol.a, uTFactor.a);\n"
        "      if (aop1 == 2) c.a = aa1;\n"
        "      else if (aop1 == 3) c.a = aa2;\n"
        "      else if (aop1 == 4) c.a = aa1 * aa2;\n"
        "      else if (aop1 == 5) c.a = clamp(aa1 * aa2 * 2.0, 0.0, 1.0);\n"
        "      else if (aop1 == 7) c.a = clamp(aa1 + aa2, 0.0, 1.0);\n"
        "      else if (aop1 == 11) c.a = clamp(aa1 + aa2 * (1.0 - aa1), 0.0, 1.0);\n"
        "      else if (aop1 == 12) c.a = mix(aa2, aa1, vCol.a);\n"
        "      else if (aop1 == 13) c.a = mix(aa2, aa1, t1.a);\n"
        "      else if (aop1 == 14) c.a = mix(aa2, aa1, uTFactor.a);\n"
        "      else if (aop1 == 16) c.a = mix(aa2, aa1, cur.a);\n"
        "      else c.a = aa1 * aa2;\n"
        "    }\n"
        "  }\n"
        "  if (uAlphaTest > 0.5) {\n"
        "    int fn = int(uAlphaFunc + 0.5);\n"
        "    bool pass = true;\n"
        "    if (fn == 1) pass = false;\n"
        "    else if (fn == 2) pass = (c.a < uAlphaRef - 0.002);\n"
        "    else if (fn == 3) pass = (abs(c.a - uAlphaRef) < 0.004);\n"
        "    else if (fn == 4) pass = (c.a <= uAlphaRef + 0.002);\n"
        "    else if (fn == 5) pass = (c.a > uAlphaRef + 0.002);\n"
        "    else if (fn == 6) pass = (abs(c.a - uAlphaRef) >= 0.004);\n"
        "    else if (fn == 7) pass = (c.a >= uAlphaRef - 0.002);\n"
        "    if (!pass) discard;\n"
        "  } else if (uColorkeyDiscard > 0.5 && c.a < 0.05) {\n"
        "    discard;\n"
        "  }\n"
        "  if (uFogEnable > 0.5) {\n"
        "    float d = max(0.0, vFogDepth);\n"
        "    float f = 1.0;\n"
        "    int fm = int(uFogMode + 0.5);\n"
        "    if (fm == 3) {\n"
        "      float denom = max(0.001, uFogEnd - uFogStart);\n"
        "      f = clamp((uFogEnd - d) / denom, 0.0, 1.0);\n"
        "    } else if (fm == 1) {\n"
        "      f = clamp(exp(-uFogDensity * d), 0.0, 1.0);\n"
        "    } else if (fm == 2) {\n"
        "      float dd = uFogDensity * d;\n"
        "      f = clamp(exp(-(dd * dd)), 0.0, 1.0);\n"
        "    }\n"
        "    c.rgb = mix(uFogColor, c.rgb, f);\n"
        "  }\n"
        "  gl_FragColor = c;\n"
        "}\n";

/* Variante sin discard ni Stage 1: permite Hardware Early-Z / LRZ en Adreno/Mali
   para toda la geometria opaca del mundo (carreteras, edificios, cielo). */
static const char *kD3DVertexShaderOpaque =
        "attribute vec4 aPos;\n"
        "attribute vec4 aCol;\n"
        "attribute vec2 aUv;\n"
        "uniform float uFlipY;\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying float vFogDepth;\n"
        "void main() {\n"
        "  vCol = aCol;\n"
        "  vUv = aUv;\n"
        "  vFogDepth = aPos.w;\n"
        "  gl_Position = vec4(aPos.x, aPos.y * uFlipY, aPos.z, aPos.w);\n"
        "}\n";

static const char *kD3DFragmentShaderOpaque =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        "precision highp float;\n"
        "#else\n"
        "precision mediump float;\n"
        "#endif\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying float vFogDepth;\n"
        "uniform sampler2D uTex;\n"
        "uniform float uUseTexRgb;\n"
        "uniform float uUseTexA;\n"
        "uniform float uFogEnable;\n"
        "uniform float uFogMode;\n"
        "uniform vec3 uFogColor;\n"
        "uniform float uFogStart;\n"
        "uniform float uFogEnd;\n"
        "uniform float uFogDensity;\n"
        "void main() {\n"
        "  vec4 c = vCol;\n"
        "  if (uUseTexRgb > 0.5 || uUseTexA > 0.5) {\n"
        "    vec4 tc = texture2D(uTex, vUv);\n"
        "    if (uUseTexRgb > 0.5) c.rgb = tc.rgb * vCol.rgb;\n"
        "    if (uUseTexA > 0.5) c.a = tc.a * vCol.a;\n"
        "  }\n"
        "  if (uFogEnable > 0.5) {\n"
        "    float d = max(0.0, vFogDepth);\n"
        "    float f = 1.0;\n"
        "    int fm = int(uFogMode + 0.5);\n"
        "    if (fm == 3) {\n"
        "      float denom = max(0.001, uFogEnd - uFogStart);\n"
        "      f = clamp((uFogEnd - d) / denom, 0.0, 1.0);\n"
        "    } else if (fm == 1) {\n"
        "      f = clamp(exp(-uFogDensity * d), 0.0, 1.0);\n"
        "    } else if (fm == 2) {\n"
        "      float dd = uFogDensity * d;\n"
        "      f = clamp(exp(-(dd * dd)), 0.0, 1.0);\n"
        "    }\n"
        "    c.rgb = mix(uFogColor, c.rgb, f);\n"
        "  }\n"
        "  gl_FragColor = c;\n"
        "}\n";

/* Vertex shaders para Hardware Vertex Transform en GPU (decl0 20B / decl1 28B + stream1 CPV).
   Aplica la matriz WVP en GPU y convierte CPV BGRA->RGBA (forzando alpha 0 -> 1 igual que CPU). */
static const char *kD3DVertexShaderHwFull =
        "attribute vec3 aPos;\n"
        "attribute vec4 aCol;\n"
        "attribute vec2 aUv;\n"
        "attribute vec2 aUv1;\n"
        "uniform float uFlipY;\n"
        "uniform float uHasCpv;\n"
        "uniform vec4 uWvp0;\n"
        "uniform vec4 uWvp1;\n"
        "uniform vec4 uWvp2;\n"
        "uniform vec4 uWvp3;\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying vec2 vUv1;\n"
        "varying float vFogDepth;\n"
        "void main() {\n"
        "  vec4 p = vec4(aPos, 1.0);\n"
        "  vec4 clip = vec4(dot(p, uWvp0), dot(p, uWvp1) * uFlipY, dot(p, uWvp2), dot(p, uWvp3));\n"
        "  float cpvA = (aCol.a < 0.002) ? 1.0 : aCol.a;\n"
        "  if (uHasCpv < 0.5) vCol = vec4(1.0);\n"
        "  else if (uHasCpv < 1.5) vCol = vec4(aCol.b, aCol.g, aCol.r, cpvA);\n"
        "  else if (uHasCpv < 2.5) vCol = vec4(aCol.b, aCol.g, aCol.r, 1.0);\n"
        "  else vCol = vec4(1.0, 1.0, 1.0, cpvA);\n"
        "  vUv = aUv;\n"
        "  vUv1 = aUv1;\n"
        "  vFogDepth = clip.w;\n"
        "  gl_Position = clip;\n"
        "}\n";

static const char *kD3DVertexShaderHwOpaque =
        "attribute vec3 aPos;\n"
        "attribute vec4 aCol;\n"
        "attribute vec2 aUv;\n"
        "uniform float uFlipY;\n"
        "uniform float uHasCpv;\n"
        "uniform vec4 uWvp0;\n"
        "uniform vec4 uWvp1;\n"
        "uniform vec4 uWvp2;\n"
        "uniform vec4 uWvp3;\n"
        "varying vec4 vCol;\n"
        "varying vec2 vUv;\n"
        "varying float vFogDepth;\n"
        "void main() {\n"
        "  vec4 p = vec4(aPos, 1.0);\n"
        "  vec4 clip = vec4(dot(p, uWvp0), dot(p, uWvp1) * uFlipY, dot(p, uWvp2), dot(p, uWvp3));\n"
        "  float cpvA = (aCol.a < 0.002) ? 1.0 : aCol.a;\n"
        "  if (uHasCpv < 0.5) vCol = vec4(1.0);\n"
        "  else if (uHasCpv < 1.5) vCol = vec4(aCol.b, aCol.g, aCol.r, cpvA);\n"
        "  else if (uHasCpv < 2.5) vCol = vec4(aCol.b, aCol.g, aCol.r, 1.0);\n"
        "  else vCol = vec4(1.0, 1.0, 1.0, cpvA);\n"
        "  vUv = aUv;\n"
        "  vFogDepth = clip.w;\n"
        "  gl_Position = clip;\n"
        "}\n";

static const char *kBloomExtractShader =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        "precision highp float;\n"
        "#else\n"
        "precision mediump float;\n"
        "#endif\n"
        "varying vec2 vUv;\n"
        "uniform sampler2D uTex;\n"
        "void main() {\n"
        "  vec3 c = texture2D(uTex, vUv).rgb;\n"
        "  float mx = max(c.r, max(c.g, c.b));\n"
        "  float luma = dot(c, vec3(0.299, 0.587, 0.114));\n"
        "  float energy = mix(luma, mx, 0.55);\n"
        "  float w = smoothstep(0.60, 0.94, energy);\n"
        "  gl_FragColor = vec4(c * w, 1.0);\n"
        "}\n";

static const char *kBloomBlurShader =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        "precision highp float;\n"
        "#else\n"
        "precision mediump float;\n"
        "#endif\n"
        "varying vec2 vUv;\n"
        "uniform sampler2D uTex;\n"
        "uniform vec2 uStep;\n"
        "void main() {\n"
        "  vec3 acc = texture2D(uTex, vUv).rgb * 0.227027;\n"
        "  acc += texture2D(uTex, vUv + uStep * 1.384615).rgb * 0.316216;\n"
        "  acc += texture2D(uTex, vUv - uStep * 1.384615).rgb * 0.316216;\n"
        "  acc += texture2D(uTex, vUv + uStep * 3.230769).rgb * 0.070270;\n"
        "  acc += texture2D(uTex, vUv - uStep * 3.230769).rgb * 0.070270;\n"
        "  gl_FragColor = vec4(acc, 1.0);\n"
        "}\n";

static const char *kPostShader =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        "precision highp float;\n"
        "#else\n"
        "precision mediump float;\n"
        "#endif\n"
        "varying vec2 vUv;\n"
        "uniform sampler2D uSceneTex;\n"
        "uniform sampler2D uBloomTex;\n"
        "uniform vec2 uTexel;\n"
        "uniform float uFxaa;\n"
        "uniform float uBloom;\n"
        "uniform float uEnhance;\n"
        "uniform float uGamma;\n"
        "float luma3(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }\n"
        "void main() {\n"
        "  vec3 c = texture2D(uSceneTex, vUv).rgb;\n"
        "#if defined(POST_FXAA) || defined(POST_ENHANCE)\n"
        "  vec3 n = texture2D(uSceneTex, vUv + vec2(0.0, uTexel.y)).rgb;\n"
        "  vec3 s = texture2D(uSceneTex, vUv - vec2(0.0, uTexel.y)).rgb;\n"
        "  vec3 e = texture2D(uSceneTex, vUv + vec2(uTexel.x, 0.0)).rgb;\n"
        "  vec3 w = texture2D(uSceneTex, vUv - vec2(uTexel.x, 0.0)).rgb;\n"
        "#endif\n"
        "#ifdef POST_FXAA\n"
        "  if (uFxaa > 0.5) {\n"
        "    float lc = luma3(c), ln = luma3(n), ls = luma3(s), le = luma3(e), lw = luma3(w);\n"
        "    float lMin = min(lc, min(min(ln, ls), min(le, lw)));\n"
        "    float lMax = max(lc, max(max(ln, ls), max(le, lw)));\n"
        "    float range = lMax - lMin;\n"
        "    if (range >= max(0.045, lMax * 0.14)) {\n"
        "      vec2 dir = vec2(-(ln - ls), (le - lw));\n"
        "      float dirReduce = max((ln + ls + le + lw) * 0.03125, 0.0078125);\n"
        "      float rcpDirMin = 1.0 / (min(abs(dir.x), abs(dir.y)) + dirReduce);\n"
        "      dir = clamp(dir * rcpDirMin, vec2(-3.5), vec2(3.5)) * uTexel;\n"
        "      vec3 rgbA = 0.5 * (texture2D(uSceneTex, vUv + dir * (1.0 / 3.0 - 0.5)).rgb +\n"
        "                         texture2D(uSceneTex, vUv + dir * (2.0 / 3.0 - 0.5)).rgb);\n"
        "      vec3 rgbB = rgbA * 0.5 + 0.25 * (texture2D(uSceneTex, vUv + dir * -0.5).rgb +\n"
        "                                       texture2D(uSceneTex, vUv + dir * 0.5).rgb);\n"
        "      float lb = luma3(rgbB);\n"
        "      c = (lb < lMin || lb > lMax) ? rgbA : rgbB;\n"
        "    }\n"
        "  }\n"
        "#endif\n"
        "#ifdef POST_ENHANCE\n"
        "  if (uEnhance > 0.5) {\n"
        "    vec3 blur4 = 0.25 * (n + s + e + w);\n"
        "    c = clamp(c + (c - blur4) * 0.28, 0.0, 1.0);\n"
        "    float lum = luma3(c);\n"
        "    vec3 sat = mix(vec3(lum), c, 1.12);\n"
        "    vec3 curve = mix(sat, sat * sat * (3.0 - 2.0 * sat), 0.28);\n"
        "    c = clamp(curve, 0.0, 1.0);\n"
        "  }\n"
        "#endif\n"
        "  if (uBloom > 0.01) {\n"
        "    vec3 bm = texture2D(uBloomTex, vUv).rgb;\n"
        "    c = clamp(c + bm * uBloom * (1.0 - c * 0.30), 0.0, 1.0);\n"
        "  }\n"
        "  if (abs(uGamma - 1.0) > 0.01) {\n"
        "    c = pow(max(c, vec3(0.0)), vec3(1.0 / uGamma));\n"
        "  }\n"
        "  gl_FragColor = vec4(c, 1.0);\n"
        "}\n";

GLuint compileShader(GLenum type, const char *src) {
    GLuint sh = glCreateShader(type);
    glShaderSource(sh, 1, &src, nullptr);
    glCompileShader(sh);
    GLint ok = 0;
    glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        glGetShaderInfoLog(sh, sizeof(log), &len, log);
        mc2LogEventf("[GFX] shader FAIL (tipo=0x%X): %.280s", (unsigned)type, len > 0 ? log : "?");
        setError(std::string("shader: ") + std::string(log, (size_t) len));
        glDeleteShader(sh);
        return 0;
    }
    PORTDBG("[GFX] shader GLSL compilado (tipo=0x%X)", type);
    return sh;
}

GLuint buildSimpleProgramWithDefines(const char *fsSrc, const char *defines);

/* Compila un programa con defines opcionales antepuestos al fragment shader. */
GLuint buildSimpleProgramWithDefines(const char *fsSrc, const char *defines) {
    GLuint vs = compileShader(GL_VERTEX_SHADER, kVertexShader);
    if (!vs) return 0;
    std::string src;
    if (defines && *defines) {
        src += defines;
        src += "\n";
    }
    src += fsSrc;
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, src.c_str());
    if (!fs) {
        glDeleteShader(vs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glBindAttribLocation(prog, 0, "aPos");
    glLinkProgram(prog);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    glDeleteShader(vs);
    glDeleteShader(fs);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        glGetProgramInfoLog(prog, sizeof(log), &len, log);
        setError(std::string("link: ") + std::string(log, (size_t) len));
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

GLuint buildSimpleProgram(const char *fsSrc) {
    return buildSimpleProgramWithDefines(fsSrc, nullptr);
}

GLuint buildProgram() {
    return buildSimpleProgram(kFragmentShader);
}

GLuint buildD3DProgram() {
    GLuint vs = compileShader(GL_VERTEX_SHADER, kD3DVertexShader);
    if (!vs) return 0;
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, kD3DFragmentShader);
    if (!fs) {
        glDeleteShader(vs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glBindAttribLocation(prog, 0, "aPos");
    glBindAttribLocation(prog, 1, "aCol");
    glBindAttribLocation(prog, 2, "aUv");
    glBindAttribLocation(prog, 3, "aUv1");
    glLinkProgram(prog);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    glDeleteShader(vs);
    glDeleteShader(fs);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        glGetProgramInfoLog(prog, sizeof(log), &len, log);
        mc2LogEventf("[GFX] d3d link FAIL: %.280s", len > 0 ? log : "?");
        setError(std::string("d3d link: ") + std::string(log, (size_t) len));
        glDeleteProgram(prog);
        return 0;
    }
    PORTDBG("[GFX] programa D3D9->GLES enlazado (alpha test + blending)");
    return prog;
}

GLuint buildD3DProgramVariant(const char *vsSrc, const char *fsSrc, bool bindUv1, const char *label) {
    GLuint vs = compileShader(GL_VERTEX_SHADER, vsSrc);
    if (!vs) return 0;
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, fsSrc);
    if (!fs) {
        glDeleteShader(vs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glBindAttribLocation(prog, 0, "aPos");
    glBindAttribLocation(prog, 1, "aCol");
    glBindAttribLocation(prog, 2, "aUv");
    if (bindUv1) glBindAttribLocation(prog, 3, "aUv1");
    glLinkProgram(prog);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    glDeleteShader(vs);
    glDeleteShader(fs);
    if (!ok) {
        char log[1024];
        GLsizei len = 0;
        glGetProgramInfoLog(prog, sizeof(log), &len, log);
        mc2LogEventf("[GFX] link FAIL (%s): %.280s", label ? label : "?", len > 0 ? log : "?");
        glDeleteProgram(prog);
        return 0;
    }
    PORTDBG("[GFX] programa D3D9->GLES enlazado (%s)", label);
    return prog;
}

GLuint buildD3DProgramOpaque() {
    return buildD3DProgramVariant(kD3DVertexShaderOpaque, kD3DFragmentShaderOpaque, false, "opaco Early-Z/LRZ");
}

static GLenum mapD3DBlend(uint8_t d3dBlend, GLenum fallback) {
    switch (d3dBlend) {
        case 1: return GL_ZERO;
        case 2: return GL_ONE;
        case 3: return GL_SRC_COLOR;
        case 4: return GL_ONE_MINUS_SRC_COLOR;
        case 5: return GL_SRC_ALPHA;
        case 6: return GL_ONE_MINUS_SRC_ALPHA;
        case 7: return GL_DST_ALPHA;
        case 8: return GL_ONE_MINUS_DST_ALPHA;
        case 9: return GL_DST_COLOR;
        case 10: return GL_ONE_MINUS_DST_COLOR;
        default: return fallback;
    }
}

static GLint mapD3DWrap(uint8_t d3dAddr, uint8_t zEnable) {
    switch (d3dAddr) {
        case 1: return GL_REPEAT;
        case 2: return GL_MIRRORED_REPEAT;
        case 3:
        case 4: return GL_CLAMP_TO_EDGE;
        default: return zEnable ? GL_REPEAT : GL_CLAMP_TO_EDGE;
    }
}

static GLenum mapD3DPrim(uint32_t primType) {
    switch (primType) {
        case 1: return GL_POINTS;
        case 2: return GL_LINES;
        case 3: return GL_LINE_STRIP;
        case 4: return GL_TRIANGLES;
        case 5: return GL_TRIANGLE_STRIP;
        case 6: return GL_TRIANGLE_FAN;
        default: return GL_TRIANGLES;
    }
}

static GLenum mapD3DCmpFunc(uint8_t d3dCmp) {
    switch (d3dCmp) {
        case 1: return GL_NEVER;
        case 2: return GL_LESS;
        case 3: return GL_EQUAL;
        case 4: return GL_LEQUAL;
        case 5: return GL_GREATER;
        case 6: return GL_NOTEQUAL;
        case 7: return GL_GEQUAL;
        case 8:
        default: return GL_ALWAYS;
    }
}

static GLenum mapD3DBlendOp(uint8_t d3dBlendOp) {
    switch (d3dBlendOp) {
        case 2: return GL_FUNC_SUBTRACT;
        case 3: return GL_FUNC_REVERSE_SUBTRACT;
        default: return GL_FUNC_ADD;
    }
}

static GLenum mapD3DStencilOp(uint8_t d3dOp) {
    switch (d3dOp) {
        case 1: return GL_KEEP;
        case 2: return GL_ZERO;
        case 3: return GL_REPLACE;
        case 4: return GL_INCR_WRAP;
        case 5: return GL_DECR_WRAP;
        case 6: return GL_INVERT;
        case 7: return GL_INCR;
        case 8: return GL_DECR;
        default: return GL_KEEP;
    }
}

struct GlTexCacheEntry {
    GLuint texId = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t version = 0;
    long lastUsedFrame = 0;
    bool isRt = false;
    bool hasMipmaps = false;
    GLenum lastMinFilter = 0;
    GLenum lastMagFilter = 0;
    float lastAniso = -1.0f;
    GLint lastWrapS = 0;
    GLint lastWrapT = 0;
};

struct GlTexBindCache {
    int activeUnit = -1;
    GLuint bound2D[2] = {0, 0};
    GLuint boundCube2 = 0;
    uint32_t lastVa[2] = {0, 0};
    GlTexCacheEntry *lastEntry[2] = {nullptr, nullptr};
};

struct GlBufCacheEntry {
    GLuint bufId = 0;
    uint32_t size = 0;
    uint32_t ver = 0;
    long lastUsedFrame = 0;
};

static GLuint getOrUploadD3DBuf(std::unordered_map<uint32_t, GlBufCacheEntry> &bufCache,
                                GLenum target, uint32_t va, const uint8_t *ptr,
                                uint32_t size, uint32_t ver, long frame, GLuint &curBound) {
    GlBufCacheEntry &be = bufCache[va];
    if (be.bufId == 0) {
        glGenBuffers(1, &be.bufId);
    }
    be.lastUsedFrame = frame;
    if (curBound != be.bufId) {
        glBindBuffer(target, be.bufId);
        curBound = be.bufId;
    }
    if (be.size != size || be.ver != ver) {
        glBufferData(target, (GLsizeiptr)size, ptr, GL_STATIC_DRAW);
        be.size = size;
        be.ver = ver;
    }
    return be.bufId;
}

static void bindStageTexture(std::unordered_map<uint32_t, GlTexCacheEntry> &texCache,
                             GlTexBindCache &tbc,
                             int unit, uint32_t va, uint32_t w, uint32_t h, uint32_t ver,
                             const uint8_t *rgba, uint8_t isRt, uint8_t wrapU, uint8_t wrapV,
                             uint8_t zEnable, GLint filter, bool allowMips, float maxAniso,
                             float reqAniso, long frame) {
    GlTexCacheEntry *tep = (tbc.lastVa[unit] == va && tbc.lastEntry[unit] != nullptr)
                           ? tbc.lastEntry[unit]
                           : nullptr;
    if (!tep) {
        tep = &texCache[va];
        tbc.lastVa[unit] = va;
        tbc.lastEntry[unit] = tep;
    }
    GlTexCacheEntry &te = *tep;
    if (te.texId == 0) {
        glGenTextures(1, &te.texId);
    }
    te.lastUsedFrame = frame;
    if (isRt) te.isRt = true;

    const bool isNpot = ((w & (w - 1u)) != 0u) || ((h & (h - 1u)) != 0u);
    const bool needUpload = isRt
                            ? (te.width != w || te.height != h)
                            : (te.width != w || te.height != h || te.version != ver);
    const bool needMip = (allowMips && !isNpot && !isRt && rgba && filter != GL_NEAREST && (!te.hasMipmaps || needUpload));
    const GLenum magFilter = (filter == GL_NEAREST) ? GL_NEAREST : GL_LINEAR;
    const bool willHaveMips = allowMips && (te.hasMipmaps || needMip);
    const GLenum minFilter = (filter == GL_NEAREST)
                             ? GL_NEAREST
                             : ((willHaveMips && !isNpot && !isRt) ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR);
    const float activeAniso = (maxAniso > 1.0f) ? std::min(maxAniso, reqAniso) : 1.0f;
    const float targetAniso = (maxAniso > 1.0f && filter != GL_NEAREST && willHaveMips && !isNpot && !isRt && reqAniso > 1.0f)
                              ? activeAniso : 1.0f;
    const GLint wrapS = (isRt || isNpot) ? GL_CLAMP_TO_EDGE : mapD3DWrap(wrapU, zEnable);
    const GLint wrapT = (isRt || isNpot) ? GL_CLAMP_TO_EDGE : mapD3DWrap(wrapV, zEnable);
    const bool needParam = (te.lastMinFilter != minFilter || te.lastMagFilter != magFilter ||
                            (maxAniso > 1.0f && te.lastAniso != targetAniso) ||
                            te.lastWrapS != wrapS || te.lastWrapT != wrapT);

    if (tbc.bound2D[unit] != te.texId || needUpload || needMip || needParam) {
        if (tbc.activeUnit != unit) {
            glActiveTexture(unit == 0 ? GL_TEXTURE0 : GL_TEXTURE1);
            tbc.activeUnit = unit;
        }
        if (tbc.bound2D[unit] != te.texId) {
            glBindTexture(GL_TEXTURE_2D, te.texId);
            tbc.bound2D[unit] = te.texId;
        }
    } else {
        return;
    }

    if (isRt) {
        te.hasMipmaps = false;
        if (te.width != w || te.height != h) {
            te.width = w;
            te.height = h;
            te.version = 1;
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei)w, (GLsizei)h, 0,
                         GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        }
    } else if (te.width != w || te.height != h) {
        te.width = w;
        te.height = h;
        te.version = ver;
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei)w, (GLsizei)h, 0,
                     GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        te.hasMipmaps = false;
    } else if (te.version != ver) {
        te.version = ver;
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, (GLsizei)w, (GLsizei)h,
                        GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        te.hasMipmaps = false;
    }
    if (allowMips && !isNpot && !isRt && rgba && filter != GL_NEAREST && !te.hasMipmaps) {
        glGenerateMipmap(GL_TEXTURE_2D);
        te.hasMipmaps = true;
    }
    if (te.lastMinFilter != minFilter) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, minFilter);
        te.lastMinFilter = minFilter;
    }
    if (te.lastMagFilter != magFilter) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, magFilter);
        te.lastMagFilter = magFilter;
    }
    if (maxAniso > 1.0f && te.lastAniso != targetAniso) {
        glTexParameterf(GL_TEXTURE_2D, 0x84FE /* GL_TEXTURE_MAX_ANISOTROPY_EXT */, targetAniso);
        te.lastAniso = targetAniso;
    }
    if (te.lastWrapS != wrapS) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrapS);
        te.lastWrapS = wrapS;
    }
    if (te.lastWrapT != wrapT) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrapT);
        te.lastWrapT = wrapT;
    }
}

static aaudio_data_callback_result_t aaudioDataCallback(
        AAudioStream *stream, void *userData, void *audioData, int32_t numFrames) {
    (void)stream;
    (void)userData;
    if (!audioData || numFrames <= 0) return AAUDIO_CALLBACK_RESULT_CONTINUE;
    int16_t *pcm = (int16_t *)audioData;
    const int sr = gAudioSampleRate.load(std::memory_order_relaxed);
    const int ch = gAudioChannels.load(std::memory_order_relaxed);
    int dm_peak = 0;
    if (ch == 2) {
        mc2_audio_mix(pcm, (int)numFrames, sr);
        dm_peak = mc2_dm_mix_pcm(pcm, (int)numFrames, sr);
    } else {
        int16_t stereoBuf[2048 * 2];
        int32_t done = 0;
        while (done < numFrames) {
            int chunk = (int)std::min<int32_t>(numFrames - done, 2048);
            mc2_audio_mix(stereoBuf, chunk, sr);
            int p = mc2_dm_mix_pcm(stereoBuf, chunk, sr);
            if (p > dm_peak) dm_peak = p;
            if (ch == 1) {
                for (int i = 0; i < chunk; i++) {
                    pcm[done + i] = (int16_t)(((int)stereoBuf[i * 2] + (int)stereoBuf[i * 2 + 1]) >> 1);
                }
            } else {
                for (int i = 0; i < chunk; i++) {
                    int base = (done + i) * ch;
                    pcm[base + 0] = stereoBuf[i * 2];
                    pcm[base + 1] = stereoBuf[i * 2 + 1];
                    for (int c = 2; c < ch; c++) pcm[base + c] = 0;
                }
            }
            done += chunk;
        }
    }
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static std::atomic<bool> gAudioNeedReopen{false};

static void aaudioErrorCallback(AAudioStream *, void *, aaudio_result_t) {
    gAudioNeedReopen.store(true, std::memory_order_release);
}

static AAudioStream *openAAudioStream() {
    const aaudio_performance_mode_t modes[2] = {
            AAUDIO_PERFORMANCE_MODE_LOW_LATENCY,
            AAUDIO_PERFORMANCE_MODE_NONE
    };
    const char *modeNames[2] = {"LOW_LATENCY", "NONE"};
    for (int m = 0; m < 2; m++) {
        AAudioStreamBuilder *audioBuilder = nullptr;
        if (AAudio_createStreamBuilder(&audioBuilder) != AAUDIO_OK || !audioBuilder) {
            return nullptr;
        }
        AAudioStreamBuilder_setFormat(audioBuilder, AAUDIO_FORMAT_PCM_I16);
        AAudioStreamBuilder_setChannelCount(audioBuilder, 2);
        AAudioStreamBuilder_setSampleRate(audioBuilder, 44100);
        AAudioStreamBuilder_setDataCallback(audioBuilder, aaudioDataCallback, nullptr);
        AAudioStreamBuilder_setErrorCallback(audioBuilder, aaudioErrorCallback, nullptr);
        AAudioStreamBuilder_setPerformanceMode(audioBuilder, modes[m]);
        AAudioStream *stream = nullptr;
        aaudio_result_t openSt = AAudioStreamBuilder_openStream(audioBuilder, &stream);
        AAudioStreamBuilder_delete(audioBuilder);
        if (openSt != AAUDIO_OK || !stream) {
            continue;
        }
        int actualSr = AAudioStream_getSampleRate(stream);
        int actualCh = AAudioStream_getChannelCount(stream);
        if (actualSr < 8000 || actualSr > 192000) actualSr = 44100;
        if (actualCh < 1 || actualCh > 8) actualCh = 2;
        gAudioSampleRate.store(actualSr, std::memory_order_relaxed);
        gAudioChannels.store(actualCh, std::memory_order_relaxed);
        aaudio_result_t st = AAudioStream_requestStart(stream);
        if (st == AAUDIO_OK) {
            gAudioNeedReopen.store(false, std::memory_order_release);
            LOGI("AAudio stream started (%d Hz, %d ch, %s)", actualSr, actualCh, modeNames[m]);
            PORTDBG("[AUDIO] AAudio %d Hz %d ch · %s iniciado", actualSr, actualCh, modeNames[m]);
            return stream;
        }
        LOGE("AAudioStream_requestStart fallo (%s): %d", modeNames[m], (int)st);
        PORTDBG("[AUDIO] ERROR AAudioStream_requestStart (%s) fallo (%d)", modeNames[m], (int)st);
        AAudioStream_close(stream);
    }
    return nullptr;
}

void renderMain() {
    ANativeWindow *win = gWindow;
    setpriority(PRIO_PROCESS, 0, -4);
    pinCurrentThreadBigCores("gl-render");
    if (!win) {
        setError("sin ANativeWindow");
        gRunning = false;
        return;
    }

    EGLDisplay dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (dpy == EGL_NO_DISPLAY || !eglInitialize(dpy, nullptr, nullptr)) {
        setError("eglInitialize falló en el hilo de render");
        gRunning = false;
        return;
    }

    const int reqGlVer = (gRenderer.load() == 1) ? 2 : 3;
    EGLConfig cfg = chooseConfig(dpy, reqGlVer, EGL_WINDOW_BIT);
    if (!cfg) {
        setError("sin EGLConfig compatible con la ventana");
        eglTerminate(dpy);
        gRunning = false;
        return;
    }

    EGLSurface surf = eglCreateWindowSurface(dpy, cfg, win, nullptr);
    if (surf == EGL_NO_SURFACE) {
        setError("eglCreateWindowSurface falló");
        eglTerminate(dpy);
        gRunning = false;
        return;
    }

    EGLContext ctx = createContext(dpy, cfg, reqGlVer);
    if (ctx == EGL_NO_CONTEXT) {
        setError("eglCreateContext falló");
        eglDestroySurface(dpy, surf);
        eglTerminate(dpy);
        gRunning = false;
        return;
    }

    if (!eglMakeCurrent(dpy, surf, surf, ctx)) {
        setError("eglMakeCurrent falló");
        eglDestroyContext(dpy, ctx);
        eglDestroySurface(dpy, surf);
        eglTerminate(dpy);
        gRunning = false;
        return;
    }

    EGLint actualGlVer = reqGlVer;
    eglQueryContext(dpy, ctx, EGL_CONTEXT_CLIENT_VERSION, &actualGlVer);
    int curSwapInterval = (gVsync.load() ? ((gFpsCap.load() == 30) ? 2 : 1) : 0);
    eglSwapInterval(dpy, curSwapInterval);

    const char *glVerStr = reinterpret_cast<const char *>(glGetString(GL_VERSION));
    const char *glRenStr = reinterpret_cast<const char *>(glGetString(GL_RENDERER));
    const bool isGles3Ctx = (reqGlVer >= 3) && (actualGlVer >= 3) && (glVerStr && std::strstr(glVerStr, "OpenGL ES 3.") != nullptr);
    const bool isMaliGpu = (glRenStr && std::strstr(glRenStr, "Mali") != nullptr);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gGlInfo = glVerStr ? glVerStr : "?";
        std::snprintf(gCrashGlInfo, sizeof(gCrashGlInfo), "%s", gGlInfo.c_str());
        mc2LogEventf("[GFX] EGL req=GLES%d actual=%d gles3=%d mali=%d ver='%s' renderer='%s'",
                     reqGlVer, (int)actualGlVer, isGles3Ctx ? 1 : 0, isMaliGpu ? 1 : 0,
                     glVerStr ? glVerStr : "?", glRenStr ? glRenStr : "?");
    }

    GLuint prog = buildProgram();
    GLuint d3dProg = buildD3DProgram();
    GLuint d3dProgOpaque = isGles3Ctx ? buildD3DProgramOpaque() : 0;
    GLuint d3dProgHwFull = isGles3Ctx ? buildD3DProgramVariant(kD3DVertexShaderHwFull, kD3DFragmentShader, true, "HW-VTX completo") : 0;
    GLuint d3dProgHwOpaque = isGles3Ctx ? buildD3DProgramVariant(kD3DVertexShaderHwOpaque, kD3DFragmentShaderOpaque, false, "HW-VTX opaco Early-Z/LRZ") : 0;
    mc2LogEventf("[GFX] progs base=%u d3d=%u opq=%u hwFull=%u hwOpq=%u",
                 prog, d3dProg, d3dProgOpaque, d3dProgHwFull, d3dProgHwOpaque);
    if (!isGles3Ctx || !d3dProgHwFull || !d3dProgHwOpaque) {
        mc2_pc_set_hw_vtx_transform(0);
    } else {
        mc2_pc_set_hw_vtx_transform(gHwVtxEnabled.load() ? 1 : 0);
    }
    if (gDitherEnabled.load()) glEnable(GL_DITHER);
    else glDisable(GL_DITHER);
    if (!prog || !d3dProg) {
        if (prog) glDeleteProgram(prog);
        if (d3dProg) glDeleteProgram(d3dProg);
        if (d3dProgOpaque) glDeleteProgram(d3dProgOpaque);
        if (d3dProgHwFull) glDeleteProgram(d3dProgHwFull);
        if (d3dProgHwOpaque) glDeleteProgram(d3dProgHwOpaque);
        gRunning = false;
        eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroyContext(dpy, ctx);
        eglDestroySurface(dpy, surf);
        eglTerminate(dpy);
        return;
    }

    GLuint bloomExtractProg = buildSimpleProgram(kBloomExtractShader);
    GLuint bloomBlurProg = buildSimpleProgram(kBloomBlurShader);
    /* Variantes del post con sus propias ubicaciones de uniforms por programa
       (los uniforms no son portables entre programas GL enlazados por separado). */
    struct PostProgInfo {
        GLuint prog = 0;
        GLint uSceneTex = -1;
        GLint uBloomTex = -1;
        GLint uTexel = -1;
        GLint uFxaa = -1;
        GLint uBloom = -1;
        GLint uEnhance = -1;
        GLint uGamma = -1;
    };
    auto initPostProg = [](GLuint p) -> PostProgInfo {
        PostProgInfo info;
        info.prog = p;
        if (p) {
            info.uSceneTex = glGetUniformLocation(p, "uSceneTex");
            info.uBloomTex = glGetUniformLocation(p, "uBloomTex");
            info.uTexel    = glGetUniformLocation(p, "uTexel");
            info.uFxaa     = glGetUniformLocation(p, "uFxaa");
            info.uBloom    = glGetUniformLocation(p, "uBloom");
            info.uEnhance  = glGetUniformLocation(p, "uEnhance");
            info.uGamma    = glGetUniformLocation(p, "uGamma");
        }
        return info;
    };
    PostProgInfo postPlain   = initPostProg(buildSimpleProgramWithDefines(kPostShader, ""));
    PostProgInfo postFxaa    = initPostProg(buildSimpleProgramWithDefines(kPostShader, "#define POST_FXAA 1"));
    PostProgInfo postEnhance = initPostProg(buildSimpleProgramWithDefines(kPostShader, "#define POST_ENHANCE 1"));
    PostProgInfo postFull    = initPostProg(buildSimpleProgramWithDefines(kPostShader, "#define POST_FXAA 1\n#define POST_ENHANCE 1"));
    PostProgInfo postFallback = postFull.prog ? postFull : initPostProg(buildSimpleProgram(kPostShader));
    GLuint postProg = postFallback.prog;
    GLint uBloomExtTex = bloomExtractProg ? glGetUniformLocation(bloomExtractProg, "uTex") : -1;
    GLint uBloomBlurTex = bloomBlurProg ? glGetUniformLocation(bloomBlurProg, "uTex") : -1;
    GLint uBloomBlurStep = bloomBlurProg ? glGetUniformLocation(bloomBlurProg, "uStep") : -1;

    const GLfloat verts[] = {-1.f, -1.f, 1.f, -1.f, -1.f, 1.f, 1.f, 1.f};
    GLuint vbo = 0;
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(verts), verts, GL_STATIC_DRAW);

    GLuint blitVbo = 0;
    {
        Mc2Vertex bq[4];
        memset(bq, 0, sizeof(bq));
        const float xs[4] = { -1.0f,  1.0f, -1.0f,  1.0f };
        const float ys[4] = { -1.0f, -1.0f,  1.0f,  1.0f };
        const float us[4] = {  0.0f,  1.0f,  0.0f,  1.0f };
        const float vs[4] = {  0.0f,  0.0f,  1.0f,  1.0f };
        for (int k = 0; k < 4; k++) {
            bq[k].x = xs[k]; bq[k].y = ys[k]; bq[k].z = 0.0f; bq[k].w = 1.0f;
            bq[k].r = 255; bq[k].g = 255; bq[k].b = 255; bq[k].a = 255;
            bq[k].u = us[k]; bq[k].v = vs[k];
        }
        glGenBuffers(1, &blitVbo);
        glBindBuffer(GL_ARRAY_BUFFER, blitVbo);
        glBufferData(GL_ARRAY_BUFFER, sizeof(bq), bq, GL_STATIC_DRAW);
    }

    GLuint d3dVbo[3] = {0, 0, 0}, d3dIbo[3] = {0, 0, 0};
    glGenBuffers(3, d3dVbo);
    glGenBuffers(3, d3dIbo);
    GLsizeiptr d3dVboCap[3] = {0, 0, 0};
    GLsizeiptr d3dIboCap[3] = {0, 0, 0};
    int d3dRingIdx = 0;
    uint32_t lastUploadedFrameId = 0;

    struct D3DProgInfo {
        GLuint prog = 0;
        bool isOpaque = false;
        bool isHw = false;
        GLint uTex = -1, uTex1 = -1, uCubeTex1 = -1;
        GLint uFlipY = -1, uUseTexRgb = -1, uUseTexA = -1;
        GLint uHasTex1 = -1, uHasCube1 = -1;
        GLint uColorOp1 = -1, uAlphaOp1 = -1;
        GLint uColor1Arg1 = -1, uColor1Arg2 = -1, uAlpha1Arg1 = -1, uAlpha1Arg2 = -1;
        GLint uTFactor = -1, uAlphaTest = -1, uAlphaFunc = -1, uAlphaRef = -1, uColorkeyDiscard = -1;
        GLint uFogEnable = -1, uFogMode = -1, uFogColor = -1, uFogStart = -1, uFogEnd = -1, uFogDensity = -1;
        GLint uMc2HookShader = -1;
        GLint uHasCpv = -1, uWvp0 = -1, uWvp1 = -1, uWvp2 = -1, uWvp3 = -1;
    };
    auto initD3DProgInfo = [](GLuint p, bool isOpaque, bool isHw) -> D3DProgInfo {
        D3DProgInfo pi;
        pi.prog = p;
        pi.isOpaque = isOpaque;
        pi.isHw = isHw;
        if (!p) return pi;
        pi.uTex = glGetUniformLocation(p, "uTex");
        pi.uTex1 = glGetUniformLocation(p, "uTex1");
        pi.uCubeTex1 = glGetUniformLocation(p, "uCubeTex1");
        pi.uFlipY = glGetUniformLocation(p, "uFlipY");
        pi.uUseTexRgb = glGetUniformLocation(p, "uUseTexRgb");
        pi.uUseTexA = glGetUniformLocation(p, "uUseTexA");
        pi.uHasTex1 = glGetUniformLocation(p, "uHasTex1");
        pi.uHasCube1 = glGetUniformLocation(p, "uHasCube1");
        pi.uColorOp1 = glGetUniformLocation(p, "uColorOp1");
        pi.uAlphaOp1 = glGetUniformLocation(p, "uAlphaOp1");
        pi.uColor1Arg1 = glGetUniformLocation(p, "uColor1Arg1");
        pi.uColor1Arg2 = glGetUniformLocation(p, "uColor1Arg2");
        pi.uAlpha1Arg1 = glGetUniformLocation(p, "uAlpha1Arg1");
        pi.uAlpha1Arg2 = glGetUniformLocation(p, "uAlpha1Arg2");
        pi.uTFactor = glGetUniformLocation(p, "uTFactor");
        pi.uAlphaTest = glGetUniformLocation(p, "uAlphaTest");
        pi.uAlphaFunc = glGetUniformLocation(p, "uAlphaFunc");
        pi.uAlphaRef = glGetUniformLocation(p, "uAlphaRef");
        pi.uColorkeyDiscard = glGetUniformLocation(p, "uColorkeyDiscard");
        pi.uFogEnable = glGetUniformLocation(p, "uFogEnable");
        pi.uFogMode = glGetUniformLocation(p, "uFogMode");
        pi.uFogColor = glGetUniformLocation(p, "uFogColor");
        pi.uFogStart = glGetUniformLocation(p, "uFogStart");
        pi.uFogEnd = glGetUniformLocation(p, "uFogEnd");
        pi.uFogDensity = glGetUniformLocation(p, "uFogDensity");
        pi.uMc2HookShader = glGetUniformLocation(p, "uMc2HookShader");
        pi.uHasCpv = glGetUniformLocation(p, "uHasCpv");
        pi.uWvp0 = glGetUniformLocation(p, "uWvp0");
        pi.uWvp1 = glGetUniformLocation(p, "uWvp1");
        pi.uWvp2 = glGetUniformLocation(p, "uWvp2");
        pi.uWvp3 = glGetUniformLocation(p, "uWvp3");
        glUseProgram(p);
        if (pi.uTex >= 0) glUniform1i(pi.uTex, 0);
        if (pi.uTex1 >= 0) glUniform1i(pi.uTex1, 1);
        if (pi.uCubeTex1 >= 0) glUniform1i(pi.uCubeTex1, 2);
        return pi;
    };
    D3DProgInfo d3dProgs[4] = {
        initD3DProgInfo(d3dProg, false, false),
        initD3DProgInfo(d3dProgOpaque, true, false),
        initD3DProgInfo(d3dProgHwFull, false, true),
        initD3DProgInfo(d3dProgHwOpaque, true, true)
    };
    const GLint uD3DTex = d3dProgs[0].uTex;
    const GLint uD3DTex1 = d3dProgs[0].uTex1;
    const GLint uD3DCubeTex1 = d3dProgs[0].uCubeTex1;
    const GLint uD3DFlipY = d3dProgs[0].uFlipY;
    const GLint uD3DUseTexRgb = d3dProgs[0].uUseTexRgb;
    const GLint uD3DUseTexA = d3dProgs[0].uUseTexA;
    const GLint uD3DHasTex1 = d3dProgs[0].uHasTex1;
    const GLint uD3DHasCube1 = d3dProgs[0].uHasCube1;
    const GLint uD3DColorOp1 = d3dProgs[0].uColorOp1;
    const GLint uD3DAlphaOp1 = d3dProgs[0].uAlphaOp1;
    const GLint uD3DAlphaTest = d3dProgs[0].uAlphaTest;
    const GLint uD3DColorkeyDiscard = d3dProgs[0].uColorkeyDiscard;
    const GLint uD3DFogEnable = d3dProgs[0].uFogEnable;

    struct GlFboEntry {
        GLuint fbo = 0;
        GLuint depthStencilRb = 0;
        uint32_t w = 0;
        uint32_t h = 0;
        long lastUsedFrame = 0;
    };
    struct GlCubeEntry {
        GLuint texId = 0;
        GLuint fbo[6] = {0, 0, 0, 0, 0, 0};
        GLuint depthStencilRb = 0;
        uint32_t edge = 0;
        long lastUsedFrame = 0;
    };
    std::unordered_map<uint32_t, GlTexCacheEntry> texCache;
    std::unordered_map<uint32_t, GlFboEntry> fboCache;
    std::unordered_map<uint32_t, GlCubeEntry> cubeCache;
    std::unordered_map<uint32_t, GlBufCacheEntry> bufCache;
    float maxAniso = 1.0f;
    const char *glExts = reinterpret_cast<const char *>(glGetString(GL_EXTENSIONS));
    if (glExts && std::strstr(glExts, "GL_EXT_texture_filter_anisotropic") != nullptr) {
        GLfloat maxVal = 1.0f;
        glGetFloatv(0x84FF /* GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT */, &maxVal);
        maxAniso = std::min(16.0f, std::max(1.0f, (float)maxVal));
    }
    GLuint persistTex = 0;
    int persistW = 0;
    int persistH = 0;
    bool persistValid = false;
    bool firstFrameLogged = false;
    bool menuDiagLogged = false;
    bool rtFboLogged = false;

#ifndef GL_READ_FRAMEBUFFER
#define GL_READ_FRAMEBUFFER 0x8CA8
#endif
#ifndef GL_DRAW_FRAMEBUFFER
#define GL_DRAW_FRAMEBUFFER 0x8CA9
#endif
#ifndef GL_RGBA8
#define GL_RGBA8 0x8058
#endif
#ifndef GL_DEPTH24_STENCIL8
#define GL_DEPTH24_STENCIL8 0x88F0
#endif
#ifndef GL_MAX_SAMPLES
#define GL_MAX_SAMPLES 0x8D57
#endif

    typedef void (*PFN_RB_MULTISAMPLE)(GLenum, GLsizei, GLenum, GLsizei, GLsizei);
    typedef void (*PFN_BLIT_FB)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);
    typedef void (*PFN_INVALIDATE_FB)(GLenum, GLsizei, const GLenum *);
    const bool hasPackedDS = isGles3Ctx || (glExts && std::strstr(glExts, "GL_OES_packed_depth_stencil") != nullptr);
    const GLenum dsRbFmt = hasPackedDS ? GL_DEPTH24_STENCIL8_OES : GL_DEPTH_COMPONENT16;
    const GLenum sceneTexFmt = isGles3Ctx ? GL_RGBA8 : GL_RGBA;
    auto pRenderbufferStorageMultisample = isGles3Ctx
            ? reinterpret_cast<PFN_RB_MULTISAMPLE>(eglGetProcAddress("glRenderbufferStorageMultisample"))
            : nullptr;
    auto pBlitFramebuffer = isGles3Ctx
            ? reinterpret_cast<PFN_BLIT_FB>(eglGetProcAddress("glBlitFramebuffer"))
            : nullptr;
    auto pInvalidateFramebuffer = isGles3Ctx
            ? reinterpret_cast<PFN_INVALIDATE_FB>(eglGetProcAddress("glInvalidateFramebuffer"))
            : nullptr;
    GLint hwMaxSamples = 0;
    if (isGles3Ctx && pRenderbufferStorageMultisample && pBlitFramebuffer) {
        glGetIntegerv(GL_MAX_SAMPLES, &hwMaxSamples);
    }

    /* Carga de GL_EXT_disjoint_timer_query para medir el tiempo real de GPU. */
    bool gpuTimerOk = false;
    MC2PFN_GEN_QUERIES pGenQueries = nullptr;
    MC2PFN_DEL_QUERIES pDelQueries = nullptr;
    MC2PFN_BEGIN_QUERY pBeginQuery = nullptr;
    MC2PFN_END_QUERY pEndQuery = nullptr;
    MC2PFN_GET_QUERYIV pGetQueryObjectiv = nullptr;
    MC2PFN_GET_QUERYUI64V pGetQueryui64v = nullptr;
    {
        const char *exts = (const char *) glGetString(GL_EXTENSIONS);
        std::string extStr = exts ? exts : "";
        if (!isMaliGpu && isGles3Ctx && extStr.find("GL_EXT_disjoint_timer_query") != std::string::npos) {
            pGenQueries = reinterpret_cast<MC2PFN_GEN_QUERIES>(eglGetProcAddress("glGenQueriesEXT"));
            pDelQueries = reinterpret_cast<MC2PFN_DEL_QUERIES>(eglGetProcAddress("glDeleteQueriesEXT"));
            pBeginQuery = reinterpret_cast<MC2PFN_BEGIN_QUERY>(eglGetProcAddress("glBeginQueryEXT"));
            pEndQuery = reinterpret_cast<MC2PFN_END_QUERY>(eglGetProcAddress("glEndQueryEXT"));
            pGetQueryObjectiv = reinterpret_cast<MC2PFN_GET_QUERYIV>(eglGetProcAddress("glGetQueryObjectivEXT"));
            pGetQueryui64v = reinterpret_cast<MC2PFN_GET_QUERYUI64V>(eglGetProcAddress("glGetQueryObjectui64vEXT"));
            gpuTimerOk = pGenQueries && pDelQueries && pBeginQuery && pEndQuery
                         && pGetQueryObjectiv && pGetQueryui64v;
        }
    }
    GLuint gpuTimerQuery[2] = {0, 0};
    int gpuTimerIdx = 0;
    bool gpuTimerPending = false;
    if (gpuTimerOk) {
        pGenQueries(2, gpuTimerQuery);
        PORTDBG("[GFX] GL_EXT_disjoint_timer_query disponible (GPU ms real)");
    }
    long long gpuTimerAccumNs = 0;
    int gpuTimerSamples = 0;
    GLint hwMaxTex = 2048, hwMaxRb = 2048;
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &hwMaxTex);
    glGetIntegerv(GL_MAX_RENDERBUFFER_SIZE, &hwMaxRb);
    const int maxSurfDim = std::max(1024, std::min(4096, (int)std::min(hwMaxTex, hwMaxRb)));

    GLuint sceneResolveFbo[2] = {0, 0}, sceneTex[2] = {0, 0}, sceneSingleDepthRb[2] = {0, 0};
    int sceneCur = 0;
    bool scenePrevValid = false;
    GLuint sceneMsaaFbo = 0, sceneMsaaColorRb = 0, sceneMsaaDepthRb = 0;
    GLuint bloomFboA = 0, bloomTexA = 0, bloomFboB = 0, bloomTexB = 0;
    int curSceneW = 0, curSceneH = 0, curSceneMsaa = -1;
    int curBloomW = 0, curBloomH = 0;
    bool sceneFboReady = false;

    AAudioStream *audioStream = openAAudioStream();
    auto lastAudioReopenAttempt = std::chrono::steady_clock::now() - std::chrono::seconds(2);

    AdpfHelper adpf;
    {
        const int initCap = gFpsCap.load();
        const int64_t initTargetNs = (initCap > 0) ? (1000000000LL / initCap) : 16666667LL;
        adpf.open((int32_t)syscall(SYS_gettid), initTargetNs);
    }

    auto start = std::chrono::steady_clock::now();
    auto fpsWindow = start;
    std::chrono::steady_clock::time_point nextFrameDeadline{};
    int lastCap = -1;
    int fpsFrames = 0;
    int gameFpsFrames = 0;
    uint32_t lastGameFrameId = 0;
    long long renderWorkUs = 0;
    long long swapWaitUs = 0;
    long frame = 0;

    while (gRunning.load()) {
        auto loopStart = std::chrono::steady_clock::now();
        if (gAudioNeedReopen.load(std::memory_order_acquire) ||
            (audioStream != nullptr && AAudioStream_getState(audioStream) == AAUDIO_STREAM_STATE_DISCONNECTED)) {
            if (std::chrono::duration_cast<std::chrono::milliseconds>(loopStart - lastAudioReopenAttempt).count() >= 1000) {
                gAudioNeedReopen.store(false, std::memory_order_release);
                if (audioStream) {
                    AAudioStream_requestStop(audioStream);
                    AAudioStream_close(audioStream);
                    audioStream = nullptr;
                }
                lastAudioReopenAttempt = loopStart;
                audioStream = openAAudioStream();
            }
        }
        int w = ANativeWindow_getWidth(win);
        int h = ANativeWindow_getHeight(win);
        gWidth = w;
        gHeight = h;

        // Relacion de aspecto: 0 = 16:9, 1 = Pantalla completa (20:9 / ultrawide), 2 = 4:3 clasico
        int targetW = w;
        int targetH = h;
        const int aspMode = gAspectMode.load(std::memory_order_relaxed);
        if (aspMode == 0) {
            if (w * 9 > h * 16) {
                targetW = h * 16 / 9;
            } else {
                targetH = w * 9 / 16;
            }
        } else if (aspMode == 2) {
            if (w * 3 > h * 4) {
                targetW = h * 4 / 3;
            } else {
                targetH = w * 3 / 4;
            }
        }
        {
            const float vpAspect = (float) std::max(1, targetW) / (float) std::max(1, targetH);
            const float xScale = (gWidescreenFix.load(std::memory_order_relaxed) != 0 && aspMode != 2 && vpAspect > 1.35f)
                ? ((4.0f / 3.0f) / vpAspect) : 1.0f;
            const int fovPct = std::max(85, std::min(125, gWidescreenFov.load(std::memory_order_relaxed)));
            const float fovScale = 100.0f / (float) fovPct;
            mc2_pc_set_widescreen(xScale, fovScale);
        }
        int scale = std::max(50, std::min(200, gScale.load()));
        int reqMsaa = gMsaaSamples.load();
        int activeMsaa = (isGles3Ctx && pRenderbufferStorageMultisample && pBlitFramebuffer &&
                          hwMaxSamples >= 2 && reqMsaa >= 2)
                         ? std::min(reqMsaa, (int)hwMaxSamples)
                         : 0;
        if (activeMsaa >= 4) activeMsaa = 4;
        else if (activeMsaa >= 2) activeMsaa = 2;
        else activeMsaa = 0;

        const int winVx = (w - targetW) / 2;
        const int winVy = (h - targetH) / 2;
        const int winVw = std::max(1, targetW);
        const int winVh = std::max(1, targetH);

        const bool wantBloom = gBloomEnabled.load() && bloomExtractProg && bloomBlurProg && postProg;
        const bool wantFxaa = gFxaaEnabled.load() && postProg;
        const bool wantEnhance = gNightEnhance.load() && postProg;
        const int gammaPct = std::max(80, std::min(130, gGammaPercent.load(std::memory_order_relaxed)));
        const bool wantGamma = (gammaPct != 100) && postProg;
        const bool wantPost = (wantBloom || wantFxaa || wantEnhance || wantGamma);
        bool useSceneFbo = (isGles3Ctx && (scale != 100 || activeMsaa > 0)) || wantPost;
        int vw = winVw;
        int vh = winVh;
        int vx = winVx;
        int vy = winVy;
        GLuint mainSceneFbo = 0;

        if (useSceneFbo) {
            int effScale = isGles3Ctx ? scale : std::min(100, scale);
            int desiredW = std::min(maxSurfDim, std::max(1, targetW * effScale / 100));
            int desiredH = std::min(maxSurfDim, std::max(1, targetH * effScale / 100));
            if (!sceneFboReady || curSceneW != desiredW || curSceneH != desiredH || curSceneMsaa != activeMsaa) {
                while (glGetError() != GL_NO_ERROR) {}
                GLenum activeTexFmt = sceneTexFmt;
                for (int si = 0; si < 2; si++) {
                    if (sceneTex[si] == 0) glGenTextures(1, &sceneTex[si]);
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, sceneTex[si]);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                    glTexImage2D(GL_TEXTURE_2D, 0, activeTexFmt, desiredW, desiredH, 0,
                                 GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                    if (activeTexFmt != GL_RGBA && glGetError() != GL_NO_ERROR) {
                        activeTexFmt = GL_RGBA;
                        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, desiredW, desiredH, 0,
                                     GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                    }

                    if (sceneResolveFbo[si] == 0) glGenFramebuffers(1, &sceneResolveFbo[si]);
                    glBindFramebuffer(GL_FRAMEBUFFER, sceneResolveFbo[si]);
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, sceneTex[si], 0);
                }

                bool ok = true;
                GLenum fbStatus = GL_FRAMEBUFFER_COMPLETE;
                if (activeMsaa > 0) {
                    for (int si = 0; si < 2; si++) {
                        glBindFramebuffer(GL_FRAMEBUFFER, sceneResolveFbo[si]);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, 0);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
                    }
                    if (sceneMsaaFbo == 0) glGenFramebuffers(1, &sceneMsaaFbo);
                    if (sceneMsaaColorRb == 0) glGenRenderbuffers(1, &sceneMsaaColorRb);
                    if (sceneMsaaDepthRb == 0) glGenRenderbuffers(1, &sceneMsaaDepthRb);
                    glBindRenderbuffer(GL_RENDERBUFFER, sceneMsaaColorRb);
                    pRenderbufferStorageMultisample(GL_RENDERBUFFER, activeMsaa, GL_RGBA8, desiredW, desiredH);
                    glBindRenderbuffer(GL_RENDERBUFFER, sceneMsaaDepthRb);
                    pRenderbufferStorageMultisample(GL_RENDERBUFFER, activeMsaa, GL_DEPTH24_STENCIL8, desiredW, desiredH);
                    glBindFramebuffer(GL_FRAMEBUFFER, sceneMsaaFbo);
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, sceneMsaaColorRb);
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, sceneMsaaDepthRb);
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, sceneMsaaDepthRb);
                    fbStatus = glCheckFramebufferStatus(GL_FRAMEBUFFER);
                    if (fbStatus != GL_FRAMEBUFFER_COMPLETE) {
                        activeMsaa = 0;
                        ok = false;
                    }
                }
                if (activeMsaa == 0) {
                    ok = true;
                    for (int si = 0; si < 2; si++) {
                        if (sceneSingleDepthRb[si] == 0) glGenRenderbuffers(1, &sceneSingleDepthRb[si]);
                        glBindRenderbuffer(GL_RENDERBUFFER, sceneSingleDepthRb[si]);
                        glRenderbufferStorage(GL_RENDERBUFFER, dsRbFmt, desiredW, desiredH);
                        glBindFramebuffer(GL_FRAMEBUFFER, sceneResolveFbo[si]);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, sceneSingleDepthRb[si]);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, hasPackedDS ? sceneSingleDepthRb[si] : 0);
                        GLenum st = glCheckFramebufferStatus(GL_FRAMEBUFFER);
                        if (st != GL_FRAMEBUFFER_COMPLETE) {
                            fbStatus = st;
                            ok = false;
                        }
                    }
                }
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                sceneFboReady = ok;
                sceneCur = 0;
                scenePrevValid = false;
                curSceneW = desiredW;
                curSceneH = desiredH;
                curSceneMsaa = activeMsaa;
                mc2LogEventf("[GFX] FBO %dx%d gles3=%d fmt=0x%X ds=0x%X msaa=%d ok=%d status=0x%X",
                             desiredW, desiredH, isGles3Ctx ? 1 : 0, (unsigned)activeTexFmt, (unsigned)dsRbFmt,
                             activeMsaa, ok ? 1 : 0, (unsigned)fbStatus);
            }
            if (sceneFboReady) {
                vx = 0;
                vy = 0;
                vw = curSceneW;
                vh = curSceneH;
                mainSceneFbo = (curSceneMsaa > 0) ? sceneMsaaFbo : sceneResolveFbo[sceneCur];
            } else {
                useSceneFbo = false;
                scenePrevValid = false;
            }
        }
        if (!useSceneFbo) {
            scenePrevValid = false;
            vx = winVx;
            vy = winVy;
            vw = winVw;
            vh = winVh;
            mainSceneFbo = 0;
        }

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_STENCIL_TEST);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glViewport(0, 0, w, h);
        glDepthMask(GL_TRUE);
        glStencilMask(0xFFu);
        glClearColor(0.f, 0.f, 0.f, 1.f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);

        if (useSceneFbo) {
            glBindFramebuffer(GL_FRAMEBUFFER, mainSceneFbo);
        }
        glViewport(vx, vy, vw, vh);
        glScissor(vx, vy, vw, vh);
        glEnable(GL_SCISSOR_TEST);

        /* Query de GPU: mide todo el trabajo GL de este frame (persist + batches + post). */
        if (gpuTimerOk) pBeginQuery(MC2GL_TIME_ELAPSED_EXT, gpuTimerQuery[gpuTimerIdx]);

        const Mc2RenderFrame *rf = mc2_pc_acquire_render_frame();
        if (rf && rf->frame_id != 0 && rf->frame_id != lastGameFrameId) {
            lastGameFrameId = rf->frame_id;
            gameFpsFrames++;
        }
        bool hasFullColorClear = false;
        if (rf && rf->frame_id > 0 && rf->batch_count > 0) {
            const float clrFrameW = (rf->dev_w > 1u) ? (float)rf->dev_w : 1280.0f;
            const float clrFrameH = (rf->dev_h > 1u) ? (float)rf->dev_h : 720.0f;
            for (uint32_t bi = 0; bi < rf->batch_count; bi++) {
                const Mc2DrawBatch &cb = rf->batches[bi];
                if (cb.is_clear && cb.target_va == 0 && (cb.clear_flags & 1u) && !cb.has_scissor) {
                    const float refW = (cb.vp_w > clrFrameW) ? cb.vp_w : clrFrameW;
                    const float refH = (cb.vp_h > clrFrameH) ? cb.vp_h : clrFrameH;
                    const bool cbSubVp = (cb.vp_w > 1.0f && cb.vp_h > 1.0f &&
                                          (cb.vp_w < (refW - 1.0f) || cb.vp_h < (refH - 1.0f)));
                    if (!cbSubVp) {
                        hasFullColorClear = true;
                        break;
                    }
                }
            }
        }
        bool renderedD3D = false;
        auto drawFullscreenTex = [&](GLuint texId, GLuint dstFbo, int vpX, int vpY, int vpW, int vpH, bool reenableScissor) {
            if (texId == 0 || blitVbo == 0 || vpW <= 0 || vpH <= 0) return;
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_BLEND);
            glBlendEquation(GL_FUNC_ADD);
            glDisable(GL_DEPTH_TEST);
            glDepthMask(GL_FALSE);
            glDisable(GL_CULL_FACE);
            glDisable(GL_STENCIL_TEST);
            glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            glBindFramebuffer(GL_FRAMEBUFFER, dstFbo);
            glViewport(vpX, vpY, vpW, vpH);
            glUseProgram(d3dProg);
            glBindBuffer(GL_ARRAY_BUFFER, blitVbo);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            glEnableVertexAttribArray(0);
            glEnableVertexAttribArray(1);
            glEnableVertexAttribArray(2);
            glEnableVertexAttribArray(3);
            glVertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                  reinterpret_cast<const void *>(offsetof(Mc2Vertex, x)));
            glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(Mc2Vertex),
                                  reinterpret_cast<const void *>(offsetof(Mc2Vertex, r)));
            glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                  reinterpret_cast<const void *>(offsetof(Mc2Vertex, u)));
            glVertexAttribPointer(3, 2, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                  reinterpret_cast<const void *>(offsetof(Mc2Vertex, u1)));
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texId);
            glUniform1i(uD3DTex, 0);
            glUniform1i(uD3DTex1, 1);
            glUniform1i(uD3DCubeTex1, 2);
            glUniform1f(uD3DFlipY, 1.0f);
            glUniform1f(uD3DUseTexRgb, 1.0f);
            glUniform1f(uD3DUseTexA, 0.0f);
            glUniform1f(uD3DHasTex1, 0.0f);
            glUniform1f(uD3DHasCube1, 0.0f);
            glUniform1f(uD3DColorOp1, 1.0f);
            glUniform1f(uD3DAlphaOp1, 1.0f);
            glUniform1f(uD3DAlphaTest, 0.0f);
            glUniform1f(uD3DColorkeyDiscard, 0.0f);
            glUniform1f(uD3DFogEnable, 0.0f);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            if (reenableScissor) {
                glScissor(vpX, vpY, vpW, vpH);
                glEnable(GL_SCISSOR_TEST);
            }
        };
        if (!hasFullColorClear) {
            GLuint prevSrcTex = (useSceneFbo && scenePrevValid && sceneTex[sceneCur ^ 1] != 0)
                                ? sceneTex[sceneCur ^ 1]
                                : ((persistValid && persistTex != 0 && persistW > 0 && persistH > 0) ? persistTex : 0);
            if (prevSrcTex != 0) {
                drawFullscreenTex(prevSrcTex, mainSceneFbo, vx, vy, vw, vh, true);
            }
        }
        if (rf && rf->frame_id > 0 && rf->batch_count > 0) {
            renderedD3D = true;
            if (!firstFrameLogged) {
                firstFrameLogged = true;
                GLint abits = -1, sbits = -1, dbits = -1;
                glGetIntegerv(GL_ALPHA_BITS, &abits);
                glGetIntegerv(GL_STENCIL_BITS, &sbits);
                glGetIntegerv(GL_DEPTH_BITS, &dbits);
                mc2LogEventf("[GFX] first-frame gles3=%d batches=%u verts=%u useFbo=%d fboReady=%d hwVtx=%d scale=%d%% fb(A=%d,D=%d,S=%d) glErr=0x%X",
                             isGles3Ctx ? 1 : 0, rf->batch_count, rf->vert_count,
                             useSceneFbo ? 1 : 0, sceneFboReady ? 1 : 0,
                             (isGles3Ctx && gHwVtxEnabled.load() && d3dProgHwFull && d3dProgHwOpaque) ? 1 : 0,
                             scale, abits, dbits, sbits, (unsigned)glGetError());
            }
            if (gDitherEnabled.load(std::memory_order_relaxed)) glEnable(GL_DITHER);
            else glDisable(GL_DITHER);

            if (rf->vert_count > 0 && rf->idx_count > 0 && (rf->frame_id != lastUploadedFrameId || !isGles3Ctx)) {
                const GLsizeiptr vBytes = (GLsizeiptr)(rf->vert_count * sizeof(Mc2Vertex));
                const GLsizeiptr iBytes = (GLsizeiptr)(rf->idx_count * sizeof(uint32_t));
                if (!isGles3Ctx) {
                    /* Ruta compatible GLES 2.0 (equivalente a v0.9.0): buffer stream en slot 0. */
                    d3dRingIdx = 0;
                    glBindBuffer(GL_ARRAY_BUFFER, d3dVbo[0]);
                    glBufferData(GL_ARRAY_BUFFER, vBytes, rf->verts, GL_STREAM_DRAW);
                    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, d3dIbo[0]);
                    glBufferData(GL_ELEMENT_ARRAY_BUFFER, iBytes, rf->indices, GL_STREAM_DRAW);
                } else {
                    /* Triple-ring de VBO/IBO: evita orphaning continuo y fragmentacion de
                       Gfx dev en Adreno KGSL sin bloquear la GPU (el slot tiene 3 frames de margen). */
                    d3dRingIdx = (d3dRingIdx + 1) % 3;
                    glBindBuffer(GL_ARRAY_BUFFER, d3dVbo[d3dRingIdx]);
                    if (vBytes > d3dVboCap[d3dRingIdx]) {
                        GLsizeiptr allocV = (vBytes + 262143) & ~((GLsizeiptr)262143);
                        d3dVboCap[d3dRingIdx] = allocV;
                        glBufferData(GL_ARRAY_BUFFER, allocV, nullptr, GL_DYNAMIC_DRAW);
                    }
                    glBufferSubData(GL_ARRAY_BUFFER, 0, vBytes, rf->verts);

                    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, d3dIbo[d3dRingIdx]);
                    if (iBytes > d3dIboCap[d3dRingIdx]) {
                        GLsizeiptr allocI = (iBytes + 131071) & ~((GLsizeiptr)131071);
                        d3dIboCap[d3dRingIdx] = allocI;
                        glBufferData(GL_ELEMENT_ARRAY_BUFFER, allocI, nullptr, GL_DYNAMIC_DRAW);
                    }
                    glBufferSubData(GL_ELEMENT_ARRAY_BUFFER, 0, iBytes, rf->indices);
                }
                lastUploadedFrameId = rf->frame_id;
            }

            const GLint filter = gLinear.load(std::memory_order_relaxed) ? GL_LINEAR : GL_NEAREST;
            const bool frameMipmaps = gMipmapsEnabled.load(std::memory_order_relaxed);
            const bool frameFogEnabled = gFogEnabled.load(std::memory_order_relaxed);
            const float frameFogMult = gMc2HookFogMult.load(std::memory_order_relaxed);
            const bool frameHookShader = gMc2HookShader.load(std::memory_order_relaxed);
            const float frameReqAniso = (float)std::max(1, gAnisoLevel.load(std::memory_order_relaxed));
            const bool hwShadersOk = (d3dProgs[2].prog != 0 && d3dProgs[3].prog != 0);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);

            GLuint curBoundFbo = mainSceneFbo;
            GLuint curD3DProg = 0;
            GLuint curArrayBuf = 0;
            GLuint curElemBuf = 0;
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            int curVertLayout = 0; /* 0 = ninguno, 1 = CPU ring, 2 = HW D3D9 bufCache */
            bool attribEn[4] = {false, false, false, false};
            glDisableVertexAttribArray(0);
            glDisableVertexAttribArray(1);
            glDisableVertexAttribArray(2);
            glDisableVertexAttribArray(3);
            GLuint curHwVb0Id = 0, curHwVb1Id = 0;
            uint32_t curHwVb0Off = 0, curHwVb1Off = 0;
            uint16_t curHwVb0Stride = 0;
            bool curHwHasCpv = false, curHwNeedUv1 = false;

            auto setAttribEnabled = [&](GLuint idx, bool en) {
                if (attribEn[idx] != en) {
                    if (en) glEnableVertexAttribArray(idx);
                    else glDisableVertexAttribArray(idx);
                    attribEn[idx] = en;
                }
            };

            GlTexBindCache tbc;
            bool vpSet = false, scSet = false;
            int curVpX = 0, curVpY = 0, curVpW = 0, curVpH = 0;
            int curScX = 0, curScY = 0, curScW = 0, curScH = 0;
            int curScissorEn = -1; /* -1 = desconocido, 0 = disabled, 1 = enabled */

            auto setViewportCached = [&](int x, int y, int w, int h) {
                if (!vpSet || curVpX != x || curVpY != y || curVpW != w || curVpH != h) {
                    glViewport(x, y, w, h);
                    curVpX = x; curVpY = y; curVpW = w; curVpH = h;
                    vpSet = true;
                }
            };
            auto setScissorCached = [&](int x, int y, int w, int h) {
                if (curScissorEn == 0) {
                    glEnable(GL_SCISSOR_TEST);
                    curScissorEn = 1;
                }
                if (!scSet || curScX != x || curScY != y || curScW != w || curScH != h) {
                    glScissor(x, y, w, h);
                    curScX = x; curScY = y; curScW = w; curScH = h;
                    scSet = true;
                }
            };

            struct ProgUniState {
                bool flipSet = false;
                float flipY = 0.0f;
                bool tex0Set = false;
                bool useTexRgb = false;
                bool useTexA = false;
                bool fogSet = false;
                bool fogParamsSet = false;
                bool wantFog = false;
                uint8_t fogMode = 0;
                uint32_t fogColor = 0;
                float fogStart = 0.0f, fogEnd = 0.0f, fogDensity = 0.0f;
                bool alphaSet = false;
                bool alphaParamsSet = false;
                bool alphaTest = false, colorkey = false;
                uint8_t alphaFunc = 0, alphaRef = 0;
                bool hookSet = false;
                bool tex1Set = false, hasCube1 = false, hasTex1 = false;
                uint8_t cop1 = 0, aop1 = 0, c1a1 = 0, c1a2 = 0, a1a1 = 0, a1a2 = 0;
                bool tfSet = false;
                uint32_t tfactor = 0;
                bool hwCpvSet = false;
                uint8_t cpvMode = 0;
                bool hwWvpSet = false;
                float wvp[16] = {};
            };
            ProgUniState uniState[4];

            struct BatchStateCache {
                bool valid = false;
                uint8_t cwrite = 0;
                bool wantBlend = false;
                uint8_t blendOp = 0, srcBlend = 0, dstBlend = 0;
                bool stencilEn = false;
                uint8_t stencilFunc = 0, stencilFail = 0, stencilZfail = 0, stencilPass = 0;
                uint32_t stencilRef = 0, stencilMask = 0, stencilWmask = 0;
                bool zEnable = false, zWrite = false;
                uint8_t zFunc = 0, cullMode = 0;
                bool toFbo = false;
            } bs;

            uint32_t pCnt[4] = {0, 0, 0, 0};
            uint32_t fboDraws = 0;

            for (uint32_t bi = 0; bi < rf->batch_count; bi++) {
                const Mc2DrawBatch &b = rf->batches[bi];

                bool toFbo = (b.target_va != 0 && b.target_w > 0 && b.target_h > 0);
                if (toFbo) fboDraws++;
                float desiredFlipY = 1.0f;
                if (toFbo && b.target_cube_face >= 1u && b.target_cube_face <= 6u) {
                    GlCubeEntry &ce = cubeCache[b.target_va];
                    ce.lastUsedFrame = frame;
                    uint32_t edge = b.target_w;
                    if (ce.texId != 0 && tbc.boundCube2 == ce.texId) {
                        if (tbc.activeUnit != 2) { glActiveTexture(GL_TEXTURE2); tbc.activeUnit = 2; }
                        glBindTexture(GL_TEXTURE_CUBE_MAP, 0);
                        tbc.boundCube2 = 0;
                    }
                    if (ce.texId == 0 || ce.edge != edge) {
                        if (ce.texId == 0) glGenTextures(1, &ce.texId);
                        glActiveTexture(GL_TEXTURE0);
                        tbc.activeUnit = 0;
                        glBindTexture(GL_TEXTURE_CUBE_MAP, ce.texId);
                        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                        for (int f = 0; f < 6; f++) {
                            glTexImage2D(GL_TEXTURE_CUBE_MAP_POSITIVE_X + f, 0, GL_RGBA,
                                         (GLsizei)edge, (GLsizei)edge, 0,
                                         GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                        }
                        if (ce.depthStencilRb == 0) glGenRenderbuffers(1, &ce.depthStencilRb);
                        glBindRenderbuffer(GL_RENDERBUFFER, ce.depthStencilRb);
                        glRenderbufferStorage(GL_RENDERBUFFER, dsRbFmt,
                                              (GLsizei)edge, (GLsizei)edge);
                        for (int f = 0; f < 6; f++) {
                            if (ce.fbo[f] == 0) glGenFramebuffers(1, &ce.fbo[f]);
                            glBindFramebuffer(GL_FRAMEBUFFER, ce.fbo[f]);
                            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                                                   GL_TEXTURE_CUBE_MAP_POSITIVE_X + f, ce.texId, 0);
                            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                                                      GL_RENDERBUFFER, ce.depthStencilRb);
                            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT,
                                                      GL_RENDERBUFFER, hasPackedDS ? ce.depthStencilRb : 0);
                        }
                        ce.edge = edge;
                        curBoundFbo = 0;
                    }
                    GLuint faceFbo = ce.fbo[b.target_cube_face - 1u];
                    if (curBoundFbo != faceFbo) {
                        glBindFramebuffer(GL_FRAMEBUFFER, faceFbo);
                        curBoundFbo = faceFbo;
                    }
                    desiredFlipY = -1.0f;
                    int fboX = (b.vp_w > 1.0f) ? (int)b.vp_x : 0;
                    int fboY = (b.vp_h > 1.0f) ? (int)b.vp_y : 0;
                    int fboW = (b.vp_w > 1.0f) ? (int)b.vp_w : (int)edge;
                    int fboH = (b.vp_h > 1.0f) ? (int)b.vp_h : (int)edge;
                    setViewportCached(fboX, fboY, std::max(1, fboW), std::max(1, fboH));
                    if (curScissorEn != 0) {
                        glDisable(GL_SCISSOR_TEST);
                        curScissorEn = 0;
                    }
                } else if (toFbo) {
                    GlFboEntry &fe = fboCache[b.target_va];
                    GlTexCacheEntry &rte = texCache[b.target_va];
                    fe.lastUsedFrame = frame;
                    rte.isRt = true;
                    rte.lastUsedFrame = frame;
                    if (rte.texId != 0) {
                        for (int tu = 0; tu < 2; tu++) {
                            if (tbc.bound2D[tu] == rte.texId) {
                                glActiveTexture(tu == 0 ? GL_TEXTURE0 : GL_TEXTURE1);
                                tbc.activeUnit = tu;
                                glBindTexture(GL_TEXTURE_2D, 0);
                                tbc.bound2D[tu] = 0;
                                tbc.lastVa[tu] = 0;
                                tbc.lastEntry[tu] = nullptr;
                            }
                        }
                    }
                    if (fe.fbo == 0 || fe.w != b.target_w || fe.h != b.target_h || rte.texId == 0) {
                        if (rte.texId == 0) glGenTextures(1, &rte.texId);
                        glActiveTexture(GL_TEXTURE0);
                        tbc.activeUnit = 0;
                        glBindTexture(GL_TEXTURE_2D, rte.texId);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA,
                                     (GLsizei)b.target_w, (GLsizei)b.target_h, 0,
                                     GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                        glBindTexture(GL_TEXTURE_2D, 0);
                        tbc.bound2D[0] = 0;
                        tbc.lastVa[0] = 0;
                        tbc.lastEntry[0] = nullptr;
                        rte.width = b.target_w;
                        rte.height = b.target_h;
                        rte.version = 1;
                        rte.lastMinFilter = filter;
                        rte.lastMagFilter = filter;
                        rte.lastWrapS = GL_CLAMP_TO_EDGE;
                        rte.lastWrapT = GL_CLAMP_TO_EDGE;

                        if (fe.fbo == 0) glGenFramebuffers(1, &fe.fbo);
                        if (fe.depthStencilRb == 0) glGenRenderbuffers(1, &fe.depthStencilRb);
                        glBindRenderbuffer(GL_RENDERBUFFER, fe.depthStencilRb);
                        glRenderbufferStorage(GL_RENDERBUFFER, dsRbFmt,
                                              (GLsizei)b.target_w, (GLsizei)b.target_h);
                        glBindFramebuffer(GL_FRAMEBUFFER, fe.fbo);
                        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, rte.texId, 0);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, fe.depthStencilRb);
                        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, hasPackedDS ? fe.depthStencilRb : 0);
                        GLenum usedFmt = dsRbFmt;
                        GLenum rtSt = glCheckFramebufferStatus(GL_FRAMEBUFFER);
                        if (rtSt != GL_FRAMEBUFFER_COMPLETE && dsRbFmt != GL_DEPTH_COMPONENT16) {
                            glBindRenderbuffer(GL_RENDERBUFFER, fe.depthStencilRb);
                            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16,
                                                  (GLsizei)b.target_w, (GLsizei)b.target_h);
                            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, fe.depthStencilRb);
                            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
                            usedFmt = GL_DEPTH_COMPONENT16;
                            rtSt = glCheckFramebufferStatus(GL_FRAMEBUFFER);
                        }
                        if (!rtFboLogged || rtSt != GL_FRAMEBUFFER_COMPLETE) {
                            rtFboLogged = true;
                            mc2LogEventf("[GFX] RT-FBO %ux%u fmt=0x%X status=0x%X",
                                         (unsigned)b.target_w, (unsigned)b.target_h,
                                         (unsigned)usedFmt, (unsigned)rtSt);
                        }
                        curBoundFbo = fe.fbo;
                        fe.w = b.target_w;
                        fe.h = b.target_h;
                    } else if (curBoundFbo != fe.fbo) {
                        glBindFramebuffer(GL_FRAMEBUFFER, fe.fbo);
                        curBoundFbo = fe.fbo;
                    }
                    desiredFlipY = -1.0f;
                    int fboX = (b.vp_w > 1.0f) ? (int)b.vp_x : 0;
                    int fboY = (b.vp_h > 1.0f) ? (int)b.vp_y : 0;
                    int fboW = (b.vp_w > 1.0f) ? (int)b.vp_w : (int)b.target_w;
                    int fboH = (b.vp_h > 1.0f) ? (int)b.vp_h : (int)b.target_h;
                    setViewportCached(fboX, fboY, std::max(1, fboW), std::max(1, fboH));
                    setScissorCached(fboX, fboY, std::max(1, fboW), std::max(1, fboH));
                } else {
                    if (curBoundFbo != mainSceneFbo) {
                        glBindFramebuffer(GL_FRAMEBUFFER, mainSceneFbo);
                        curBoundFbo = mainSceneFbo;
                    }
                    desiredFlipY = 1.0f;
                    // Viewport & Scissor per batch (preserves 3D car sub-viewport preview and 2D UI)
                    float frameW = (rf->dev_w > 1u) ? (float)rf->dev_w : 1280.0f;
                    float frameH = (rf->dev_h > 1u) ? (float)rf->dev_h : 720.0f;
                    float refW = (b.vp_w > frameW) ? b.vp_w : frameW;
                    float refH = (b.vp_h > frameH) ? b.vp_h : frameH;
                    bool isSubVp = (b.vp_w > 1.0f && b.vp_h > 1.0f && (b.vp_w < (refW - 1.0f) || b.vp_h < (refH - 1.0f)));
                    if (isSubVp) {
                        int curVpX2 = vx + (int)(b.vp_x * vw / refW);
                        int curVpY2 = vy + (int)((refH - b.vp_y - b.vp_h) * vh / refH);
                        int curVpW2 = std::max(1, (int)(b.vp_w * vw / refW));
                        int curVpH2 = std::max(1, (int)(b.vp_h * vh / refH));
                        setViewportCached(curVpX2, curVpY2, curVpW2, curVpH2);
                        setScissorCached(curVpX2, curVpY2, curVpW2, curVpH2);
                    } else {
                        setViewportCached(vx, vy, vw, vh);
                        setScissorCached(vx, vy, vw, vh);
                    }
                }

                if (b.is_clear) {
                    GLbitfield mask = 0;
                    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
                    float frameW = (rf->dev_w > 1u) ? (float)rf->dev_w : 1280.0f;
                    float frameH = (rf->dev_h > 1u) ? (float)rf->dev_h : 720.0f;
                    float refW = toFbo ? (float)std::max<uint16_t>(1, b.target_w) : ((b.vp_w > frameW) ? b.vp_w : frameW);
                    float refH = toFbo ? (float)std::max<uint16_t>(1, b.target_h) : ((b.vp_h > frameH) ? b.vp_h : frameH);
                    bool isSubVp = !toFbo && (b.vp_w > 1.0f && b.vp_h > 1.0f && (b.vp_w < (refW - 1.0f) || b.vp_h < (refH - 1.0f)));
                    GLint prevScissor[4] = {0, 0, 0, 0};
                    if (b.has_scissor) {
                        int vpBox[4];
                        if (toFbo) {
                            vpBox[0] = 0; vpBox[1] = 0;
                            vpBox[2] = (int)std::max<uint16_t>(1, b.target_w);
                            vpBox[3] = (int)std::max<uint16_t>(1, b.target_h);
                        } else {
                            vpBox[0] = vx; vpBox[1] = vy; vpBox[2] = vw; vpBox[3] = vh;
                        }
                        if (scSet) {
                            prevScissor[0] = curScX; prevScissor[1] = curScY;
                            prevScissor[2] = curScW; prevScissor[3] = curScH;
                        } else {
                            prevScissor[0] = vpBox[0]; prevScissor[1] = vpBox[1];
                            prevScissor[2] = vpBox[2]; prevScissor[3] = vpBox[3];
                        }
                        int sx0 = vpBox[0] + (int)((float)b.scissor_x * vpBox[2] / refW);
                        int sw = std::max(1, (int)((float)b.scissor_w * vpBox[2] / refW));
                        int sh = std::max(1, (int)((float)b.scissor_h * vpBox[3] / refH));
                        int sy0 = toFbo
                            ? (vpBox[1] + (int)((float)b.scissor_y * vpBox[3] / refH))
                            : (vpBox[1] + vpBox[3] - (int)(((float)b.scissor_y + (float)b.scissor_h) * vpBox[3] / refH));
                        glScissor(sx0, sy0, sw, sh);
                        scSet = false;
                    }
                    if ((b.clear_flags & 1u) && (!isSubVp || b.has_scissor)) {
                        float cr = ((b.clear_color >> 16) & 0xFFu) / 255.0f;
                        float cg = ((b.clear_color >> 8) & 0xFFu) / 255.0f;
                        float cb = (b.clear_color & 0xFFu) / 255.0f;
                        float ca = ((b.clear_color >> 24) & 0xFFu) / 255.0f;
                        glClearColor(cr, cg, cb, ca);
                        mask |= GL_COLOR_BUFFER_BIT;
                    }
                    if (b.clear_flags & 2u) {
                        glDepthMask(GL_TRUE);
                        mask |= GL_DEPTH_BUFFER_BIT;
                    }
                    if (b.clear_flags & 4u) {
                        glStencilMask(0xFFu);
                        mask |= GL_STENCIL_BUFFER_BIT;
                    }
                    if (mask != 0) {
                        glClear(mask);
                    }
                    if (b.has_scissor) {
                        glScissor(prevScissor[0], prevScissor[1], prevScissor[2], prevScissor[3]);
                        curScX = prevScissor[0]; curScY = prevScissor[1];
                        curScW = prevScissor[2]; curScH = prevScissor[3];
                        scSet = true;
                    }
                    bs.valid = false;
                    continue;
                }

                if (b.idx_count == 0) continue;

                if (!toFbo && !b.z_enable
                        && b.cwrite_mask == 0x08u && !b.alpha_blend
                        && !b.use_tex_rgb && !b.use_tex_alpha) {
                    glColorMask(GL_FALSE, GL_FALSE, GL_FALSE, GL_TRUE);
                    glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                    glClear(GL_COLOR_BUFFER_BIT);
                    bs.valid = false;
                }

                if (!bs.valid || bs.cwrite != b.cwrite_mask) {
                    glColorMask((b.cwrite_mask & 1u) != 0 ? GL_TRUE : GL_FALSE,
                                (b.cwrite_mask & 2u) != 0 ? GL_TRUE : GL_FALSE,
                                (b.cwrite_mask & 4u) != 0 ? GL_TRUE : GL_FALSE,
                                (b.cwrite_mask & 8u) != 0 ? GL_TRUE : GL_FALSE);
                    bs.cwrite = b.cwrite_mask;
                }

                // Keep P8 UI colorkey transparency when alpha_blend=0, EXCEPT when writing alpha-only mask (cwrite=8 or 0)
                // or explicit ONE/ZERO opaque overwrite (e.g. radar destination alpha mask or FBO composite).
                const bool isOpaqueMaskWrite = (!b.alpha_blend && !b.alpha_test &&
                                                ((b.cwrite_mask & 0x07u) == 0u || (b.src_blend == 2 && b.dst_blend == 1)));
                const bool isFlat2DZ = (!b.z_enable || (!b.z_write && b.z_func == 8u));
                const bool wantBlend = b.alpha_blend ||
                                       (b.target_cube_face != 0 && b.src_blend == 2u && b.dst_blend == 2u) ||
                                       (!isOpaqueMaskWrite && (b.tex_rgba != nullptr || b.src_is_rt != 0) &&
                                        b.use_tex_alpha && isFlat2DZ);
                if (!bs.valid || bs.wantBlend != wantBlend) {
                    if (wantBlend) glEnable(GL_BLEND);
                    else glDisable(GL_BLEND);
                }
                if (wantBlend) {
                    if (!bs.valid || !bs.wantBlend || bs.blendOp != b.blend_op) {
                        if (isGles3Ctx) glBlendEquationSeparate(mapD3DBlendOp(b.blend_op), GL_FUNC_ADD);
                        else glBlendEquation(mapD3DBlendOp(b.blend_op));
                        bs.blendOp = b.blend_op;
                    }
                    if (!bs.valid || !bs.wantBlend || bs.srcBlend != b.src_blend || bs.dstBlend != b.dst_blend) {
                        if (isGles3Ctx) {
                            glBlendFuncSeparate(mapD3DBlend(b.src_blend, GL_SRC_ALPHA),
                                                mapD3DBlend(b.dst_blend, GL_ONE_MINUS_SRC_ALPHA),
                                                GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                        } else {
                            glBlendFunc(mapD3DBlend(b.src_blend, GL_SRC_ALPHA),
                                        mapD3DBlend(b.dst_blend, GL_ONE_MINUS_SRC_ALPHA));
                        }
                        bs.srcBlend = b.src_blend;
                        bs.dstBlend = b.dst_blend;
                    }
                } else if (!bs.valid) {
                    if (isGles3Ctx) glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
                    else glBlendEquation(GL_FUNC_ADD);
                }
                bs.wantBlend = wantBlend;

                const uint8_t af = b.alpha_func ? b.alpha_func : 8u;
                const bool effectiveAlphaTest = (b.alpha_test != 0 && af != 8u);
                const bool wantColorkeyDiscard = (!b.alpha_test && !isOpaqueMaskWrite &&
                                                  b.tex_rgba != nullptr && b.use_tex_alpha && isFlat2DZ);

                auto stageOpUsesTex = [](uint8_t op, uint8_t arg1, uint8_t arg2) -> bool {
                    if (op <= 1u) return false;
                    uint8_t c1 = arg1 & 0xFu;
                    uint8_t c2 = arg2 & 0xFu;
                    if (op == 2u) return (c1 == 2u);
                    if (op == 3u) return (c2 == 2u);
                    if (op == 13u) return true;
                    return (c1 == 2u || c2 == 2u);
                };
                uint8_t cop1 = b.color_op1 ? b.color_op1 : 1u;
                uint8_t aop1 = b.alpha_op1 ? b.alpha_op1 : 1u;
                const bool hasTex1 = (b.tex1_va != 0 && b.tex1_w > 0 && b.tex1_h > 0 &&
                                      (b.tex1_is_cube != 0 || b.src1_is_rt != 0 || b.tex1_rgba != nullptr) &&
                                      (cop1 > 1u || aop1 > 1u));
                if (!hasTex1) {
                    if (stageOpUsesTex(cop1, b.color1_arg1, b.color1_arg2)) {
                        cop1 = 1u;
                        aop1 = 1u;
                    } else if (stageOpUsesTex(aop1, b.alpha1_arg1, b.alpha1_arg2)) {
                        aop1 = 1u;
                    }
                }

                /* Elegir shader sin discard (Early-Z/LRZ) y variante HW-VTX solo en GLES 3.0;
                   en modo compatible GLES 2.0 se usa siempre d3dProg (ruta probada de v0.9.0). */
                const bool useHwVtx = (isGles3Ctx && b.hw_vtx != 0 && hwShadersOk &&
                                       b.hw_vb0_ptr != nullptr && b.hw_ib_ptr != nullptr);
                const bool useOpaqueProg = (isGles3Ctx &&
                                            (useHwVtx ? d3dProgs[3].prog : d3dProgs[1].prog) != 0 &&
                                            !effectiveAlphaTest && !wantColorkeyDiscard &&
                                            cop1 <= 1u && aop1 <= 1u);
                const int progIdx = (useHwVtx ? 2 : 0) + (useOpaqueProg ? 1 : 0);
                pCnt[progIdx]++;
                const D3DProgInfo &pi = d3dProgs[progIdx];
                if (curD3DProg != pi.prog) {
                    glUseProgram(pi.prog);
                    curD3DProg = pi.prog;
                }

                ProgUniState &pu = uniState[progIdx];

                if (!pu.flipSet || pu.flipY != desiredFlipY) {
                    glUniform1f(pi.uFlipY, desiredFlipY);
                    pu.flipY = desiredFlipY;
                    pu.flipSet = true;
                }

                if (useHwVtx) {
                    const uint8_t wantCpvMode = (b.hw_has_cpv != 0 && b.hw_vb1_ptr != nullptr) ? b.hw_has_cpv : 0u;
                    if (!pu.hwCpvSet || pu.cpvMode != wantCpvMode) {
                        glUniform1f(pi.uHasCpv, (float)wantCpvMode);
                        pu.cpvMode = wantCpvMode;
                        pu.hwCpvSet = true;
                    }
                    if (!pu.hwWvpSet || memcmp(pu.wvp, b.hw_wvp, sizeof(pu.wvp)) != 0) {
                        glUniform4fv(pi.uWvp0, 1, &b.hw_wvp[0]);
                        glUniform4fv(pi.uWvp1, 1, &b.hw_wvp[4]);
                        glUniform4fv(pi.uWvp2, 1, &b.hw_wvp[8]);
                        glUniform4fv(pi.uWvp3, 1, &b.hw_wvp[12]);
                        memcpy(pu.wvp, b.hw_wvp, sizeof(pu.wvp));
                        pu.hwWvpSet = true;
                    }
                }

                const bool wantFog = frameFogEnabled && b.fog_enable && !(b.alpha_blend && b.dst_blend == 2u);
                if (!pu.fogSet || pu.wantFog != wantFog) {
                    glUniform1f(pi.uFogEnable, wantFog ? 1.0f : 0.0f);
                    pu.wantFog = wantFog;
                }
                if (wantFog) {
                    uint8_t fm = b.fog_mode ? b.fog_mode : 3u;
                    if (!pu.fogParamsSet || pu.fogMode != fm) {
                        glUniform1f(pi.uFogMode, (float)fm);
                        pu.fogMode = fm;
                    }
                    if (!pu.fogParamsSet || pu.fogColor != b.fog_color) {
                        float fR = ((b.fog_color >> 16) & 0xFFu) / 255.0f;
                        float fG = ((b.fog_color >> 8) & 0xFFu) / 255.0f;
                        float fB = (b.fog_color & 0xFFu) / 255.0f;
                        glUniform3f(pi.uFogColor, fR, fG, fB);
                        pu.fogColor = b.fog_color;
                    }
                    if (!pu.fogParamsSet || pu.fogStart != b.fog_start) {
                        glUniform1f(pi.uFogStart, b.fog_start);
                        pu.fogStart = b.fog_start;
                    }
                    const float effFogEnd = b.fog_end * frameFogMult;
                    if (!pu.fogParamsSet || pu.fogEnd != effFogEnd) {
                        glUniform1f(pi.uFogEnd, effFogEnd);
                        pu.fogEnd = effFogEnd;
                    }
                    if (!pu.fogParamsSet || pu.fogDensity != b.fog_density) {
                        glUniform1f(pi.uFogDensity, b.fog_density);
                        pu.fogDensity = b.fog_density;
                    }
                    pu.fogParamsSet = true;
                }
                pu.fogSet = true;

                bool stEn = (b.stencil_en != 0);
                if (!bs.valid || bs.stencilEn != stEn) {
                    if (stEn) glEnable(GL_STENCIL_TEST);
                    else glDisable(GL_STENCIL_TEST);
                    bs.stencilEn = stEn;
                }
                if (stEn) {
                    if (!bs.valid || bs.stencilFunc != b.stencil_func || bs.stencilRef != b.stencil_ref || bs.stencilMask != b.stencil_mask) {
                        glStencilFunc(mapD3DCmpFunc(b.stencil_func), (GLint)b.stencil_ref, (GLuint)b.stencil_mask);
                        bs.stencilFunc = b.stencil_func;
                        bs.stencilRef = b.stencil_ref;
                        bs.stencilMask = b.stencil_mask;
                    }
                    if (!bs.valid || bs.stencilWmask != b.stencil_wmask) {
                        glStencilMask((GLuint)b.stencil_wmask);
                        bs.stencilWmask = b.stencil_wmask;
                    }
                    if (!bs.valid || bs.stencilFail != b.stencil_fail || bs.stencilZfail != b.stencil_zfail || bs.stencilPass != b.stencil_pass) {
                        glStencilOp(mapD3DStencilOp(b.stencil_fail),
                                    mapD3DStencilOp(b.stencil_zfail),
                                    mapD3DStencilOp(b.stencil_pass));
                        bs.stencilFail = b.stencil_fail;
                        bs.stencilZfail = b.stencil_zfail;
                        bs.stencilPass = b.stencil_pass;
                    }
                }

                bool zEn = (b.z_enable != 0);
                if (!bs.valid || bs.zEnable != zEn) {
                    if (zEn) glEnable(GL_DEPTH_TEST);
                    else glDisable(GL_DEPTH_TEST);
                    bs.zEnable = zEn;
                }
                if (zEn) {
                    uint8_t zf = b.z_func ? b.z_func : 4u;
                    if (!bs.valid || bs.zFunc != zf) {
                        glDepthFunc(mapD3DCmpFunc(zf));
                        bs.zFunc = zf;
                    }
                }
                bool zWr = (b.z_write != 0);
                if (!bs.valid || bs.zWrite != zWr) {
                    glDepthMask(zWr ? GL_TRUE : GL_FALSE);
                    bs.zWrite = zWr;
                }
                if (!bs.valid || bs.cullMode != b.cull_mode || bs.toFbo != toFbo) {
                    if (b.cull_mode == 2u) {
                        glEnable(GL_CULL_FACE);
                        glFrontFace(toFbo ? GL_CCW : GL_CW);
                        glCullFace(GL_FRONT);
                    } else if (b.cull_mode == 3u) {
                        glEnable(GL_CULL_FACE);
                        glFrontFace(toFbo ? GL_CCW : GL_CW);
                        glCullFace(GL_BACK);
                    } else {
                        glDisable(GL_CULL_FACE);
                    }
                    bs.cullMode = b.cull_mode;
                    bs.toFbo = toFbo;
                }

                if (b.tex_va != 0 && b.tex_w > 0 && b.tex_h > 0 &&
                    (b.src_is_rt != 0 || b.tex_rgba != nullptr) &&
                    (b.use_tex_rgb || b.use_tex_alpha)) {
                    bindStageTexture(texCache, tbc, 0, b.tex_va, b.tex_w, b.tex_h, b.tex_version,
                                     b.tex_rgba, b.src_is_rt, b.wrap_u, b.wrap_v, b.z_enable,
                                     filter, frameMipmaps, maxAniso, frameReqAniso, frame);
                    if (!pu.tex0Set || pu.useTexRgb != (b.use_tex_rgb != 0)) {
                        glUniform1f(pi.uUseTexRgb, b.use_tex_rgb ? 1.0f : 0.0f);
                        pu.useTexRgb = (b.use_tex_rgb != 0);
                    }
                    if (!pu.tex0Set || pu.useTexA != (b.use_tex_alpha != 0)) {
                        glUniform1f(pi.uUseTexA, b.use_tex_alpha ? 1.0f : 0.0f);
                        pu.useTexA = (b.use_tex_alpha != 0);
                    }
                } else {
                    if (!pu.tex0Set || pu.useTexRgb) {
                        glUniform1f(pi.uUseTexRgb, 0.0f);
                        pu.useTexRgb = false;
                    }
                    if (!pu.tex0Set || pu.useTexA) {
                        glUniform1f(pi.uUseTexA, 0.0f);
                        pu.useTexA = false;
                    }
                }
                pu.tex0Set = true;

                if (!useOpaqueProg) {
                    if (!pu.alphaSet || pu.alphaTest != effectiveAlphaTest) {
                        glUniform1f(pi.uAlphaTest, effectiveAlphaTest ? 1.0f : 0.0f);
                        pu.alphaTest = effectiveAlphaTest;
                    }
                    if (effectiveAlphaTest) {
                        if (!pu.alphaParamsSet || pu.alphaFunc != af) {
                            glUniform1f(pi.uAlphaFunc, (float)af);
                            pu.alphaFunc = af;
                        }
                        if (!pu.alphaParamsSet || pu.alphaRef != b.alpha_ref) {
                            glUniform1f(pi.uAlphaRef, (float)b.alpha_ref / 255.0f);
                            pu.alphaRef = b.alpha_ref;
                        }
                        pu.alphaParamsSet = true;
                    }
                    if (!pu.alphaSet || pu.colorkey != wantColorkeyDiscard) {
                        glUniform1f(pi.uColorkeyDiscard, wantColorkeyDiscard ? 1.0f : 0.0f);
                        pu.colorkey = wantColorkeyDiscard;
                    }
                    pu.alphaSet = true;
                    if (pi.uMc2HookShader >= 0 && !pu.hookSet) {
                        glUniform1f(pi.uMc2HookShader, frameHookShader ? 1.0f : 0.0f);
                        pu.hookSet = true;
                    }

                    bool nextCube1 = false, nextTex1 = false;
                    if (hasTex1 && (cop1 > 1u || aop1 > 1u)) {
                        auto cubeIt = b.tex1_is_cube ? cubeCache.find(b.tex1_va) : cubeCache.end();
                        if (b.tex1_is_cube && cubeIt != cubeCache.end() && cubeIt->second.texId != 0) {
                            if (tbc.boundCube2 != cubeIt->second.texId) {
                                if (tbc.activeUnit != 2) {
                                    glActiveTexture(GL_TEXTURE2);
                                    tbc.activeUnit = 2;
                                }
                                glBindTexture(GL_TEXTURE_CUBE_MAP, cubeIt->second.texId);
                                tbc.boundCube2 = cubeIt->second.texId;
                            }
                            nextCube1 = true;
                        } else if (!b.tex1_is_cube) {
                            bindStageTexture(texCache, tbc, 1, b.tex1_va, b.tex1_w, b.tex1_h, b.tex1_version,
                                             b.tex1_rgba, b.src1_is_rt, b.wrap_u1, b.wrap_v1, b.z_enable,
                                             filter, frameMipmaps, maxAniso, frameReqAniso, frame);
                            nextTex1 = true;
                        }
                    }
                    if (!pu.tex1Set || pu.hasCube1 != nextCube1) {
                        glUniform1f(pi.uHasCube1, nextCube1 ? 1.0f : 0.0f);
                        pu.hasCube1 = nextCube1;
                    }
                    if (!pu.tex1Set || pu.hasTex1 != nextTex1) {
                        glUniform1f(pi.uHasTex1, nextTex1 ? 1.0f : 0.0f);
                        pu.hasTex1 = nextTex1;
                    }
                    if (!pu.tex1Set || pu.cop1 != cop1) { glUniform1f(pi.uColorOp1, (float)cop1); pu.cop1 = cop1; }
                    if (!pu.tex1Set || pu.aop1 != aop1) { glUniform1f(pi.uAlphaOp1, (float)aop1); pu.aop1 = aop1; }
                    if (!pu.tex1Set || pu.c1a1 != b.color1_arg1) { glUniform1f(pi.uColor1Arg1, (float)b.color1_arg1); pu.c1a1 = b.color1_arg1; }
                    if (!pu.tex1Set || pu.c1a2 != b.color1_arg2) { glUniform1f(pi.uColor1Arg2, (float)b.color1_arg2); pu.c1a2 = b.color1_arg2; }
                    if (!pu.tex1Set || pu.a1a1 != b.alpha1_arg1) { glUniform1f(pi.uAlpha1Arg1, (float)b.alpha1_arg1); pu.a1a1 = b.alpha1_arg1; }
                    if (!pu.tex1Set || pu.a1a2 != b.alpha1_arg2) { glUniform1f(pi.uAlpha1Arg2, (float)b.alpha1_arg2); pu.a1a2 = b.alpha1_arg2; }
                    pu.tex1Set = true;

                    if (!pu.tfSet || pu.tfactor != b.texture_factor) {
                        float tfR = ((b.texture_factor >> 16) & 0xFFu) / 255.0f;
                        float tfG = ((b.texture_factor >> 8) & 0xFFu) / 255.0f;
                        float tfB = (b.texture_factor & 0xFFu) / 255.0f;
                        float tfA = ((b.texture_factor >> 24) & 0xFFu) / 255.0f;
                        glUniform4f(pi.uTFactor, tfR, tfG, tfB, tfA);
                        pu.tfactor = b.texture_factor;
                        pu.tfSet = true;
                    }
                }
                bs.valid = true;

                if (useHwVtx) {
                    const GLuint vb0Id = getOrUploadD3DBuf(bufCache, GL_ARRAY_BUFFER, b.hw_vb0_va,
                                                           b.hw_vb0_ptr, b.hw_vb0_size, b.hw_vb0_ver,
                                                           frame, curArrayBuf);
                    const bool needUv1 = !useOpaqueProg;
                    const bool vb0Changed = (curVertLayout != 2 || curHwVb0Id != vb0Id ||
                                             curHwVb0Off != b.hw_vb0_off ||
                                             curHwVb0Stride != b.hw_vb0_stride ||
                                             curHwNeedUv1 != needUv1);
                    if (vb0Changed) {
                        setAttribEnabled(0, true);
                        setAttribEnabled(2, true);
                        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, (GLsizei)b.hw_vb0_stride,
                                              (const void *)(uintptr_t)b.hw_vb0_off);
                        glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, (GLsizei)b.hw_vb0_stride,
                                              (const void *)(uintptr_t)(b.hw_vb0_off + 12u));
                        if (needUv1) {
                            setAttribEnabled(3, true);
                            const uint32_t uv1Rel = (b.hw_vb0_stride >= 28u) ? 20u : 12u;
                            glVertexAttribPointer(3, 2, GL_FLOAT, GL_FALSE, (GLsizei)b.hw_vb0_stride,
                                                  (const void *)(uintptr_t)(b.hw_vb0_off + uv1Rel));
                        } else {
                            setAttribEnabled(3, false);
                        }
                        curHwVb0Id = vb0Id;
                        curHwVb0Off = b.hw_vb0_off;
                        curHwVb0Stride = b.hw_vb0_stride;
                        curHwNeedUv1 = needUv1;
                    }
                    const bool wantCpv = (b.hw_has_cpv != 0 && b.hw_vb1_ptr != nullptr);
                    if (wantCpv) {
                        const GLuint vb1Id = getOrUploadD3DBuf(bufCache, GL_ARRAY_BUFFER, b.hw_vb1_va,
                                                               b.hw_vb1_ptr, b.hw_vb1_size, b.hw_vb1_ver,
                                                               frame, curArrayBuf);
                        if (curVertLayout != 2 || !curHwHasCpv || curHwVb1Id != vb1Id || curHwVb1Off != b.hw_vb1_off) {
                            setAttribEnabled(1, true);
                            glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, 4,
                                                  (const void *)(uintptr_t)b.hw_vb1_off);
                            curHwVb1Id = vb1Id;
                            curHwVb1Off = b.hw_vb1_off;
                        }
                        curHwHasCpv = true;
                    } else {
                        setAttribEnabled(1, false);
                        curHwHasCpv = false;
                        curHwVb1Id = 0;
                    }
                    getOrUploadD3DBuf(bufCache, GL_ELEMENT_ARRAY_BUFFER, b.hw_ib_va,
                                      b.hw_ib_ptr, b.hw_ib_size, b.hw_ib_ver, frame, curElemBuf);
                    curVertLayout = 2;

                    glDrawElements(mapD3DPrim(b.prim_type),
                                   (GLsizei)b.idx_count,
                                   GL_UNSIGNED_SHORT,
                                   (const void *)(uintptr_t)(b.first_idx * sizeof(uint16_t)));
                } else {
                    if (curVertLayout != 1) {
                        if (curArrayBuf != d3dVbo[d3dRingIdx]) {
                            glBindBuffer(GL_ARRAY_BUFFER, d3dVbo[d3dRingIdx]);
                            curArrayBuf = d3dVbo[d3dRingIdx];
                        }
                        if (curElemBuf != d3dIbo[d3dRingIdx]) {
                            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, d3dIbo[d3dRingIdx]);
                            curElemBuf = d3dIbo[d3dRingIdx];
                        }
                        setAttribEnabled(0, true);
                        setAttribEnabled(1, true);
                        setAttribEnabled(2, true);
                        setAttribEnabled(3, true);
                        glVertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                              (const void *)offsetof(Mc2Vertex, x));
                        glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(Mc2Vertex),
                                              (const void *)offsetof(Mc2Vertex, r));
                        glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                              (const void *)offsetof(Mc2Vertex, u));
                        glVertexAttribPointer(3, 2, GL_FLOAT, GL_FALSE, sizeof(Mc2Vertex),
                                              (const void *)offsetof(Mc2Vertex, u1));
                        curVertLayout = 1;
                    }

                    glDrawElements(mapD3DPrim(b.prim_type),
                                   (GLsizei)b.idx_count,
                                   GL_UNSIGNED_INT,
                                   (const void *)(uintptr_t)(b.first_idx * sizeof(uint32_t)));
                }
            }
            if (!menuDiagLogged && rf && rf->batch_count >= 12) {
                menuDiagLogged = true;
                mc2LogEventf("[GFX] menu-frame gles3=%d batches=%u p=(%u,%u,%u,%u) fboDraws=%u useFbo=%d glErr=0x%X",
                             isGles3Ctx ? 1 : 0, rf->batch_count,
                             pCnt[0], pCnt[1], pCnt[2], pCnt[3],
                             fboDraws, useSceneFbo ? 1 : 0, (unsigned)glGetError());
            }
            if (tbc.activeUnit != 0) {
                glActiveTexture(GL_TEXTURE0);
            }
            if (rf) {
                mc2_pc_mark_gl_frame_consumed(rf->frame_id);
                mc2_pc_release_render_frame();
            }

            if (useSceneFbo) {
                if (curSceneMsaa > 0) {
                    glDisable(GL_SCISSOR_TEST);
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, sceneMsaaFbo);
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, sceneResolveFbo[sceneCur]);
                    pBlitFramebuffer(0, 0, curSceneW, curSceneH, 0, 0, curSceneW, curSceneH,
                                     GL_COLOR_BUFFER_BIT, GL_NEAREST);
                    if (pInvalidateFramebuffer) {
                        const GLenum invMsaa[3] = {GL_COLOR_ATTACHMENT0, GL_DEPTH_ATTACHMENT, GL_STENCIL_ATTACHMENT};
                        pInvalidateFramebuffer(GL_READ_FRAMEBUFFER, 3, invMsaa);
                    }
                    glBindFramebuffer(GL_FRAMEBUFFER, sceneResolveFbo[sceneCur]);
                } else {
                    glBindFramebuffer(GL_FRAMEBUFFER, sceneResolveFbo[sceneCur]);
                    if (pInvalidateFramebuffer && !isMaliGpu) {
                        const GLenum invDs[2] = {GL_DEPTH_ATTACHMENT, GL_STENCIL_ATTACHMENT};
                        pInvalidateFramebuffer(GL_FRAMEBUFFER, 2, invDs);
                    }
                }
                curBoundFbo = sceneResolveFbo[sceneCur];
            } else if (curBoundFbo != 0) {
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                curBoundFbo = 0;
            }

            glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            glDisable(GL_STENCIL_TEST);
            glDisableVertexAttribArray(0);
            glDisableVertexAttribArray(1);
            glDisableVertexAttribArray(2);
            glDisableVertexAttribArray(3);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            glActiveTexture(GL_TEXTURE0);
            if (useSceneFbo) {
                scenePrevValid = true;
            } else if (vw > 0 && vh > 0) {
                if (persistTex == 0) {
                    glGenTextures(1, &persistTex);
                }
                glBindTexture(GL_TEXTURE_2D, persistTex);
                if (persistW != vw || persistH != vh) {
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, vw, vh, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                    persistW = vw;
                    persistH = vh;
                }
                glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, vx, vy, vw, vh);
                persistValid = true;
            }
            if (useSceneFbo) {
                const GLuint curSceneTex = sceneTex[sceneCur];
                auto drawSimpleQuad = [&](GLuint shaderProg, GLuint dstFbo, int qx, int qy, int qw, int qh) {
                    glDisable(GL_SCISSOR_TEST);
                    glDisable(GL_BLEND);
                    glDisable(GL_DEPTH_TEST);
                    glDepthMask(GL_FALSE);
                    glDisable(GL_CULL_FACE);
                    glDisable(GL_STENCIL_TEST);
                    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
                    glBindFramebuffer(GL_FRAMEBUFFER, dstFbo);
                    glViewport(qx, qy, qw, qh);
                    glUseProgram(shaderProg);
                    glBindBuffer(GL_ARRAY_BUFFER, vbo);
                    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
                    glEnableVertexAttribArray(0);
                    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                    glDisableVertexAttribArray(0);
                    glBindBuffer(GL_ARRAY_BUFFER, 0);
                };

                if (wantPost) {
                    if (wantBloom) {
                        int bw = std::max(64, curSceneW / 4);
                        int bh = std::max(36, curSceneH / 4);
                        if (bloomFboA == 0 || curBloomW != bw || curBloomH != bh) {
                            auto initBloomTarget = [&](GLuint &fbo, GLuint &tex) {
                                if (tex == 0) glGenTextures(1, &tex);
                                glBindTexture(GL_TEXTURE_2D, tex);
                                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, bw, bh, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                                if (fbo == 0) glGenFramebuffers(1, &fbo);
                                glBindFramebuffer(GL_FRAMEBUFFER, fbo);
                                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
                            };
                            initBloomTarget(bloomFboA, bloomTexA);
                            initBloomTarget(bloomFboB, bloomTexB);
                            curBloomW = bw;
                            curBloomH = bh;
                        }
                        glUseProgram(bloomExtractProg);
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, curSceneTex);
                        glUniform1i(uBloomExtTex, 0);
                        drawSimpleQuad(bloomExtractProg, bloomFboA, 0, 0, bw, bh);

                        glUseProgram(bloomBlurProg);
                        glUniform1i(uBloomBlurTex, 0);
                        glBindTexture(GL_TEXTURE_2D, bloomTexA);
                        glUniform2f(uBloomBlurStep, 1.35f / (float)bw, 0.0f);
                        drawSimpleQuad(bloomBlurProg, bloomFboB, 0, 0, bw, bh);

                        glBindTexture(GL_TEXTURE_2D, bloomTexB);
                        glUniform2f(uBloomBlurStep, 0.0f, 1.35f / (float)bh);
                        drawSimpleQuad(bloomBlurProg, bloomFboA, 0, 0, bw, bh);
                    }

                    const PostProgInfo *activePost = &postFallback;
                    if (wantFxaa && wantEnhance && postFull.prog) activePost = &postFull;
                    else if (wantFxaa && !wantEnhance && postFxaa.prog) activePost = &postFxaa;
                    else if (!wantFxaa && wantEnhance && postEnhance.prog) activePost = &postEnhance;
                    else if (!wantFxaa && !wantEnhance && postPlain.prog) activePost = &postPlain;
                    glUseProgram(activePost->prog);
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, curSceneTex);
                    if (activePost->uSceneTex >= 0) glUniform1i(activePost->uSceneTex, 0);
                    glActiveTexture(GL_TEXTURE1);
                    glBindTexture(GL_TEXTURE_2D, wantBloom ? bloomTexA : curSceneTex);
                    if (activePost->uBloomTex >= 0) glUniform1i(activePost->uBloomTex, 1);
                    if (activePost->uTexel >= 0) {
                        glUniform2f(activePost->uTexel, 1.0f / (float)std::max(1, curSceneW),
                                    1.0f / (float)std::max(1, curSceneH));
                    }
                    const float bloomStr = (float)std::max(10, std::min(100, gBloomStrength.load(std::memory_order_relaxed))) / 100.0f;
                    const float gammaVal = (float)gammaPct / 100.0f;
                    if (activePost->uFxaa >= 0) glUniform1f(activePost->uFxaa, wantFxaa ? 1.0f : 0.0f);
                    if (activePost->uBloom >= 0) glUniform1f(activePost->uBloom, wantBloom ? bloomStr : 0.0f);
                    if (activePost->uEnhance >= 0) glUniform1f(activePost->uEnhance, wantEnhance ? 1.0f : 0.0f);
                    if (activePost->uGamma >= 0) glUniform1f(activePost->uGamma, gammaVal);
                    drawSimpleQuad(activePost->prog, 0, winVx, winVy, winVw, winVh);
                    glActiveTexture(GL_TEXTURE0);
                } else {
                    drawFullscreenTex(curSceneTex, 0, winVx, winVy, winVw, winVh, false);
                    glDisableVertexAttribArray(0);
                    glDisableVertexAttribArray(1);
                    glDisableVertexAttribArray(2);
                    glDisableVertexAttribArray(3);
                }
                sceneCur ^= 1;
            }

            if ((frame % 60L) == 0L) {
                /* Purgar FBOs y CubeMaps inactivos (>10 s) que de otro modo fugarian Gfx dev. */
                for (auto it = fboCache.begin(); it != fboCache.end(); ) {
                    if ((frame - it->second.lastUsedFrame) > 600L) {
                        if (it->second.fbo != 0) glDeleteFramebuffers(1, &it->second.fbo);
                        if (it->second.depthStencilRb != 0) glDeleteRenderbuffers(1, &it->second.depthStencilRb);
                        auto rtIt = texCache.find(it->first);
                        if (rtIt != texCache.end() && (frame - rtIt->second.lastUsedFrame) > 600L) {
                            if (rtIt->second.texId != 0) glDeleteTextures(1, &rtIt->second.texId);
                            texCache.erase(rtIt);
                        }
                        it = fboCache.erase(it);
                    } else {
                        ++it;
                    }
                }
                for (auto it = cubeCache.begin(); it != cubeCache.end(); ) {
                    if ((frame - it->second.lastUsedFrame) > 600L) {
                        for (int f = 0; f < 6; f++) {
                            if (it->second.fbo[f] != 0) glDeleteFramebuffers(1, &it->second.fbo[f]);
                        }
                        if (it->second.depthStencilRb != 0) glDeleteRenderbuffers(1, &it->second.depthStencilRb);
                        if (it->second.texId != 0) glDeleteTextures(1, &it->second.texId);
                        it = cubeCache.erase(it);
                    } else {
                        ++it;
                    }
                }
                if (texCache.size() > 128) {
                    for (auto it = texCache.begin(); it != texCache.end(); ) {
                        long age = frame - it->second.lastUsedFrame;
                        if ((!it->second.isRt && age > 360L) || (it->second.isRt && age > 600L && fboCache.find(it->first) == fboCache.end())) {
                            if (it->second.texId != 0) glDeleteTextures(1, &it->second.texId);
                            it = texCache.erase(it);
                        } else {
                            ++it;
                        }
                    }
                }
                for (auto it = bufCache.begin(); it != bufCache.end(); ) {
                    if ((frame - it->second.lastUsedFrame) > 600L) {
                        if (it->second.bufId != 0) glDeleteBuffers(1, &it->second.bufId);
                        it = bufCache.erase(it);
                    } else {
                        ++it;
                    }
                }
            }
        } else if (rf) {
            mc2_pc_release_render_frame();
        }

        if (!renderedD3D) {
            GLuint holdTex = (useSceneFbo && scenePrevValid && sceneTex[sceneCur ^ 1] != 0)
                             ? sceneTex[sceneCur ^ 1]
                             : ((persistValid && persistTex != 0) ? persistTex : 0);
            if (holdTex != 0) {
                drawFullscreenTex(holdTex, 0, winVx, winVy, winVw, winVh, false);
                glDisableVertexAttribArray(0);
                glDisableVertexAttribArray(1);
                glDisableVertexAttribArray(2);
                glDisableVertexAttribArray(3);
            }
        }

        if (gpuTimerOk) pEndQuery(MC2GL_TIME_ELAPSED_EXT);

        /* Instante previo al swap: separa el trabajo real de la espera de vsync. */
        auto preSwap = std::chrono::steady_clock::now();
        {
            const int curCap = gFpsCap.load();
            adpf.updateTarget((curCap > 0) ? (1000000000LL / curCap) : 16666667LL);
            adpf.report(std::chrono::duration_cast<std::chrono::nanoseconds>(preSwap - loopStart).count());
        }

        if (!eglSwapBuffers(dpy, surf)) {
            setError("eglSwapBuffers falló");
            break;
        }

        frame++;
        gFrames = (int) frame;
        fpsFrames++;

        auto now = std::chrono::steady_clock::now();
        renderWorkUs += std::chrono::duration_cast<std::chrono::microseconds>(preSwap - loopStart).count();
        swapWaitUs += std::chrono::duration_cast<std::chrono::microseconds>(now - preSwap).count();

        /* Resultado de la query lanzada en el frame anterior (no bloquea). */
        if (gpuTimerPending && gpuTimerOk) {
            GLuint prevQuery = gpuTimerQuery[gpuTimerIdx ^ 1];
            GLint disjoint = 0;
            glGetIntegerv(MC2GL_GPU_DISJOINT_EXT, &disjoint);
            if (!disjoint) {
                GLint avail = 0;
                pGetQueryObjectiv(prevQuery, MC2GL_QUERY_RESULT_AVAILABLE, &avail);
                if (avail) {
                    GLuint64 ns = 0;
                    pGetQueryui64v(prevQuery, MC2GL_QUERY_RESULT_EXT, &ns);
                    gpuTimerAccumNs += (long long) ns;
                    gpuTimerSamples++;
                }
            }
        }
        gpuTimerIdx ^= 1;
        gpuTimerPending = gpuTimerOk;

        auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(now - fpsWindow).count();
        if (elapsed >= 500) {
            gFps = (int) (fpsFrames * 1000.0 / (double) elapsed);
            gGameFps = (int) (gameFpsFrames * 1000.0 / (double) elapsed);
            gFrameTenthsMs = (fpsFrames > 0) ? (int) ((renderWorkUs + swapWaitUs) / (fpsFrames * 100LL)) : 0;
            gRenderTenthsMs = (fpsFrames > 0) ? (int) (renderWorkUs / (fpsFrames * 100LL)) : 0;
            gGpuTenthsMs = (gpuTimerSamples > 0)
                           ? (int) (gpuTimerAccumNs / (gpuTimerSamples * 100000LL)) : 0;
            fpsFrames = 0;
            gameFpsFrames = 0;
            renderWorkUs = 0;
            swapWaitUs = 0;
            gpuTimerAccumNs = 0;
            gpuTimerSamples = 0;
            fpsWindow = now;
        }

        int cap = gFpsCap.load();
        bool vsyncActive = gVsync.load();
        int wantSwap = !vsyncActive ? 0 : ((cap == 30) ? 2 : 1);
        if (wantSwap != curSwapInterval) {
            eglSwapInterval(dpy, wantSwap);
            curSwapInterval = wantSwap;
        }
        /* Pacing monotónico sin deriva: respeta 30/60/90/120 FPS incluso en 120 Hz
           y evita oscilaciones 30 -> 22 -> 14 -> 30 en GPUs de gama baja. */
        if (cap > 0) {
            auto budget = std::chrono::microseconds(1000000LL / cap);
            if (cap != lastCap || nextFrameDeadline == std::chrono::steady_clock::time_point{} ||
                now > nextFrameDeadline + budget * 2) {
                nextFrameDeadline = now;
                lastCap = cap;
            }
            nextFrameDeadline += budget;
            auto wakeTarget = (vsyncActive && budget.count() > 1000LL)
                              ? (nextFrameDeadline - std::chrono::microseconds(500))
                              : nextFrameDeadline;
            if (now < wakeTarget) {
                std::this_thread::sleep_until(wakeTarget);
            }
        } else {
            lastCap = 0;
            nextFrameDeadline = {};
        }
    }

    for (auto &kv : cubeCache) {
        for (int f = 0; f < 6; f++) {
            if (kv.second.fbo[f] != 0) glDeleteFramebuffers(1, &kv.second.fbo[f]);
        }
        if (kv.second.depthStencilRb != 0) glDeleteRenderbuffers(1, &kv.second.depthStencilRb);
        if (kv.second.texId != 0) glDeleteTextures(1, &kv.second.texId);
    }
    for (auto &kv : fboCache) {
        if (kv.second.fbo != 0) glDeleteFramebuffers(1, &kv.second.fbo);
        if (kv.second.depthStencilRb != 0) glDeleteRenderbuffers(1, &kv.second.depthStencilRb);
    }
    for (auto &kv : texCache) {
        if (kv.second.texId != 0) {
            glDeleteTextures(1, &kv.second.texId);
        }
    }
    for (auto &kv : bufCache) {
        if (kv.second.bufId != 0) {
            glDeleteBuffers(1, &kv.second.bufId);
        }
    }
    if (persistTex != 0) {
        glDeleteTextures(1, &persistTex);
        persistTex = 0;
    }
    if (sceneMsaaFbo != 0) glDeleteFramebuffers(1, &sceneMsaaFbo);
    if (sceneMsaaColorRb != 0) glDeleteRenderbuffers(1, &sceneMsaaColorRb);
    if (sceneMsaaDepthRb != 0) glDeleteRenderbuffers(1, &sceneMsaaDepthRb);
    for (int si = 0; si < 2; si++) {
        if (sceneResolveFbo[si] != 0) glDeleteFramebuffers(1, &sceneResolveFbo[si]);
        if (sceneTex[si] != 0) glDeleteTextures(1, &sceneTex[si]);
        if (sceneSingleDepthRb[si] != 0) glDeleteRenderbuffers(1, &sceneSingleDepthRb[si]);
    }
    if (bloomFboA != 0) glDeleteFramebuffers(1, &bloomFboA);
    if (bloomTexA != 0) glDeleteTextures(1, &bloomTexA);
    if (bloomFboB != 0) glDeleteFramebuffers(1, &bloomFboB);
    if (bloomTexB != 0) glDeleteTextures(1, &bloomTexB);
    glDeleteBuffers(3, d3dVbo);
    glDeleteBuffers(3, d3dIbo);
    if (blitVbo != 0) glDeleteBuffers(1, &blitVbo);
    glDeleteBuffers(1, &vbo);
    if (gpuTimerOk && gpuTimerQuery[0]) pDelQueries(2, gpuTimerQuery);
    if (bloomExtractProg) glDeleteProgram(bloomExtractProg);
    if (bloomBlurProg) glDeleteProgram(bloomBlurProg);
    if (postPlain.prog) glDeleteProgram(postPlain.prog);
    if (postFxaa.prog) glDeleteProgram(postFxaa.prog);
    if (postEnhance.prog) glDeleteProgram(postEnhance.prog);
    if (postFull.prog) glDeleteProgram(postFull.prog);
    if (postFallback.prog && postFallback.prog != postFull.prog) glDeleteProgram(postFallback.prog);
    glDeleteProgram(d3dProg);
    if (d3dProgOpaque) glDeleteProgram(d3dProgOpaque);
    if (d3dProgHwFull) glDeleteProgram(d3dProgHwFull);
    if (d3dProgHwOpaque) glDeleteProgram(d3dProgHwOpaque);
    glDeleteProgram(prog);
    if (audioStream) {
        PORTDBG("[AUDIO] AAudio detenido");
        AAudioStream_requestStop(audioStream);
        AAudioStream_close(audioStream);
        audioStream = nullptr;
    }
    adpf.close();
    eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(dpy, ctx);
    eglDestroySurface(dpy, surf);
    eglTerminate(dpy);
    gAttached = false;
}

/* Wrapper que garantiza la liberacion de ANativeWindow y el estado del hilo
   en TODAS las rutas de salida de renderMain(), incluidos los fallos de EGL. */
void renderThreadMain() {
    renderMain();
    if (gWindow) {
        ANativeWindow_release(gWindow);
        gWindow = nullptr;
    }
    gRunning = false;
    gAttached = false;
    gRenderThreadAlive = false;
}

// ---------------------------------------------------------------------------
// Lectura de ficheros e imágenes
// ---------------------------------------------------------------------------

bool readAt(int fd, uint64_t off, void *buf, size_t len) {
    uint8_t *p = (uint8_t *) buf;
    size_t done = 0;
    while (done < len) {
        ssize_t n = pread(fd, p + done, len - done, (off_t) (off + done));
        if (n <= 0) return false;
        done += (size_t) n;
    }
    return true;
}

std::string jstringToStd(JNIEnv *env, jstring s) {
    if (!s) return "";
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

} // namespace

static JavaVM *gJvm = nullptr;
static jclass gGameActivityClass = nullptr;
static jmethodID gMidPlayMusic = nullptr;
static jmethodID gMidStopMusic = nullptr;
static jmethodID gMidPauseMusic = nullptr;
static jmethodID gMidResumeMusic = nullptr;
static jmethodID gMidSetMusicVolume = nullptr;

static void bindMusicMethods(JNIEnv *env) {
    if (!env || gGameActivityClass) return;
    jclass localCls = env->FindClass("com/pmc2android/xgowther2102/GameActivity");
    if (!localCls) {
        LOGW("bindMusicMethods: no se encontro com/pmc2android/xgowther2102/GameActivity");
        env->ExceptionClear();
        return;
    }
    gGameActivityClass = (jclass) env->NewGlobalRef(localCls);
    env->DeleteLocalRef(localCls);
    if (!gGameActivityClass) return;

    gMidPlayMusic = env->GetStaticMethodID(gGameActivityClass, "playMusic",
                                           "(Ljava/lang/String;Z)V");
    gMidStopMusic = env->GetStaticMethodID(gGameActivityClass, "stopMusic", "()V");
    gMidPauseMusic = env->GetStaticMethodID(gGameActivityClass, "pauseMusic", "()V");
    gMidResumeMusic = env->GetStaticMethodID(gGameActivityClass, "resumeMusic", "()V");
    gMidSetMusicVolume = env->GetStaticMethodID(gGameActivityClass, "setMusicVolume", "(F)V");
    if (env->ExceptionCheck()) {
        /* Una firma que no coincide deja una excepcion JNI pendiente que
           abortaria la siguiente llamada. Se limpia y se desactiva el puente. */
        env->ExceptionClear();
        gMidPlayMusic = gMidStopMusic = gMidPauseMusic = nullptr;
        gMidResumeMusic = gMidSetMusicVolume = nullptr;
    }
}

static void releaseMusicClass(JavaVM *vm) {
    if (!vm || !gGameActivityClass) return;
    JNIEnv *env = nullptr;
    if (vm->GetEnv((void **) &env, JNI_VERSION_1_6) == JNI_OK && env) {
        env->DeleteGlobalRef(gGameActivityClass);
    } else if (vm->AttachCurrentThread(&env, nullptr) == JNI_OK && env) {
        env->DeleteGlobalRef(gGameActivityClass);
        vm->DetachCurrentThread();
    }
    gGameActivityClass = nullptr;
    gMidPlayMusic = gMidStopMusic = gMidPauseMusic = nullptr;
    gMidResumeMusic = gMidSetMusicVolume = nullptr;
}

jint JNI_OnLoad(JavaVM *vm, void *) {
    gJvm = vm;
    JNIEnv *env = nullptr;
    if (vm->GetEnv((void **) &env, JNI_VERSION_1_6) == JNI_OK && env) {
        bindMusicMethods(env);
    }
    return JNI_VERSION_1_6;
}

void JNI_OnUnload(JavaVM *vm, void *) {
    releaseMusicClass(vm);
    gJvm = nullptr;
}

static void ensure_game_activity_class(JNIEnv *env) {
    if (!gGameActivityClass && env) bindMusicMethods(env);
}

extern "C" {
void mc2_platform_play_music(const char *path, int loop) {
    if (!gJvm || !path) return;
    JNIEnv *env = nullptr;
    bool attached = false;
    if (gJvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return;
        }
    }
    ensure_game_activity_class(env);
    if (gGameActivityClass && gMidPlayMusic) {
        jstring jstr = env->NewStringUTF(path);
        if (jstr) {
            env->CallStaticVoidMethod(gGameActivityClass, gMidPlayMusic, jstr, (jboolean)(loop ? JNI_TRUE : JNI_FALSE));
            env->DeleteLocalRef(jstr);
        }
    } else {
        LOGW("mc2_platform_play_music ignorado (clase/metodo no enlazado)");
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        gJvm->DetachCurrentThread();
    }
}

void mc2_platform_stop_music(void) {
    if (!gJvm) return;
    JNIEnv *env = nullptr;
    bool attached = false;
    if (gJvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return;
        }
    }
    ensure_game_activity_class(env);
    if (gGameActivityClass && gMidStopMusic) {
        env->CallStaticVoidMethod(gGameActivityClass, gMidStopMusic);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        gJvm->DetachCurrentThread();
    }
}

void mc2_platform_pause_music(void) {
    if (!gJvm) return;
    JNIEnv *env = nullptr;
    bool attached = false;
    if (gJvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return;
        }
    }
    ensure_game_activity_class(env);
    if (gGameActivityClass && gMidPauseMusic) {
        env->CallStaticVoidMethod(gGameActivityClass, gMidPauseMusic);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        gJvm->DetachCurrentThread();
    }
}

void mc2_platform_resume_music(void) {
    if (!gJvm) return;
    JNIEnv *env = nullptr;
    bool attached = false;
    if (gJvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return;
        }
    }
    ensure_game_activity_class(env);
    if (gGameActivityClass && gMidResumeMusic) {
        env->CallStaticVoidMethod(gGameActivityClass, gMidResumeMusic);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        gJvm->DetachCurrentThread();
    }
}

void mc2_platform_set_music_volume(float vol) {
    if (!gJvm) return;
    JNIEnv *env = nullptr;
    bool attached = false;
    if (gJvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (gJvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return;
        }
    }
    ensure_game_activity_class(env);
    if (gGameActivityClass && gMidSetMusicVolume) {
        env->CallStaticVoidMethod(gGameActivityClass, gMidSetMusicVolume, (jfloat)vol);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        gJvm->DetachCurrentThread();
    }
}
}

// ---------------------------------------------------------------------------
// JNI — contrato unico con com.pmc2android.xgowther2102.Native
// ---------------------------------------------------------------------------

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setGraphicsEnhancements(
        JNIEnv *, jclass, jint anisoLevel, jboolean depth24, jboolean fogEnabled, jint msaaSamples,
        jboolean bloomEnabled, jboolean fxaaEnabled, jboolean nightEnhance) {
    gAnisoLevel = std::max(0, std::min(16, (int) anisoLevel));
    gDepth24 = (depth24 == JNI_TRUE);
    gFogEnabled = (fogEnabled == JNI_TRUE);
    gMsaaSamples = std::max(0, std::min(4, (int) msaaSamples));
    gBloomEnabled = (bloomEnabled == JNI_TRUE);
    gFxaaEnabled = (fxaaEnabled == JNI_TRUE);
    gNightEnhance = (nightEnhance == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setGraphicsExtra(
        JNIEnv *, jclass, jboolean hwVtx, jboolean mipmaps, jint aspectMode,
        jint bloomStrength, jint gammaPercent, jboolean dither) {
    gHwVtxEnabled = (hwVtx == JNI_TRUE);
    mc2_pc_set_hw_vtx_transform(hwVtx == JNI_TRUE ? 1 : 0);
    gMipmapsEnabled = (mipmaps == JNI_TRUE);
    gAspectMode = std::max(0, std::min(2, (int) aspectMode));
    gBloomStrength = std::max(10, std::min(100, (int) bloomStrength));
    gGammaPercent = std::max(80, std::min(130, (int) gammaPercent));
    gDitherEnabled = (dither == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setWidescreenConfig(
        JNIEnv *, jclass, jint aspectMode, jboolean horPlus, jint fovPercent) {
    gAspectMode = std::max(0, std::min(2, (int) aspectMode));
    gWidescreenFix = (horPlus == JNI_TRUE) ? 1 : 0;
    gWidescreenFov = std::max(85, std::min(125, (int) fovPercent));
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setMc2HookConfig(
        JNIEnv *, jclass,
        jboolean enabled, jboolean openSpy, jboolean multiDat,
        jint reflectionRes, jboolean reflNoSkip, jboolean aiPlayerModels,
        jint shadowPercent, jboolean bodyShader, jint drawDistPercent,
        jboolean menuScrollFix, jboolean burnoutFpsFix, jboolean manualReverse,
        jboolean expandWorld, jint timeWarpPercent, jint gravityDeci) {
    Mc2HookConfig hc{};
    hc.enabled = (enabled == JNI_TRUE) ? 1 : 0;
    hc.open_spy = (openSpy == JNI_TRUE) ? 1 : 0;
    hc.multi_dat = (multiDat == JNI_TRUE) ? 1 : 0;
    hc.reflection_res = (int) reflectionRes;
    hc.reflection_no_skip = (reflNoSkip == JNI_TRUE) ? 1 : 0;
    hc.ai_player_models = (aiPlayerModels == JNI_TRUE) ? 1 : 0;
    hc.car_shadow_intensity = (float) shadowPercent / 100.0f;
    hc.body_shader = (bodyShader == JNI_TRUE) ? 1 : 0;
    hc.draw_dist_mult = (float) drawDistPercent / 100.0f;
    hc.menu_scroll_fix = (menuScrollFix == JNI_TRUE) ? 1 : 0;
    hc.burnout_fps_fix = (burnoutFpsFix == JNI_TRUE) ? 1 : 0;
    hc.manual_reverse = (manualReverse == JNI_TRUE) ? 1 : 0;
    hc.expand_world = (expandWorld == JNI_TRUE) ? 1 : 0;
    hc.time_warp = (float) timeWarpPercent / 100.0f;
    hc.gravity = (float) gravityDeci / 10.0f;
    mc2_pc_set_mc2hook_config(&hc);

    gMc2HookShader = (hc.enabled != 0 && hc.body_shader != 0);
    gMc2HookFogMult = (hc.enabled != 0) ? hc.draw_dist_mult : 1.0f;
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setCheatsConfig(
        JNIEnv *, jclass,
        jint builtinMask, jint trainerMask,
        jfloat aiDiff, jfloat gameSpeed, jfloat nitroMult,
        jint trafficDensity, jint pedDensity,
        jint timeOfDay, jint weather) {
    mc2_pc_set_cheats_config((uint32_t)builtinMask, (uint32_t)trainerMask,
                             (float)aiDiff, (float)gameSpeed, (float)nitroMult,
                             (int)trafficDensity, (int)pedDensity,
                             (int)timeOfDay, (int)weather);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_triggerCheatAction(
        JNIEnv *, jclass, jint actionId) {
    mc2_pc_trigger_cheat_action((int)actionId);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_init(JNIEnv *env, jclass, jstring dataDir, jstring workDir,
                               jint renderer, jint scale, jint fps,
                               jboolean linear, jboolean vsync) {
    ensure_game_activity_class(env);
    {
        struct rlimit rl{};
        if (getrlimit(RLIMIT_NOFILE, &rl) == 0 && rl.rlim_cur < 4096) {
            const rlim_t oldCur = rl.rlim_cur;
            const rlim_t target = std::min<rlim_t>(rl.rlim_max, 4096);
            if (target > oldCur) {
                rl.rlim_cur = target;
                if (setrlimit(RLIMIT_NOFILE, &rl) == 0) {
                    PORTDBG("[DATA] RLIMIT_NOFILE %lu -> %lu",
                            (unsigned long)oldCur, (unsigned long)target);
                }
            }
        }
    }
    gRenderer = renderer;
    gScale = scale;
    gFpsCap = fps;
    gLinear = (linear == JNI_TRUE);
    gVsync = (vsync == JNI_TRUE);
    /* El pacing del hilo del juego usa el mismo objetivo que el render loop
       (0 = sin limite, desactiva la espera interna). */
    mc2_pc_set_target_fps(fps > 0 ? fps : 0);

    const std::string data = jstringToStd(env, dataDir);
    const std::string work = jstringToStd(env, workDir);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gDataDir = data;
        gWorkDir = work;
    }

    PORTDBG("[DATA] init · dataDir=%s workDir=%s", data.c_str(),
            jstringToStd(env, workDir).c_str());
    if (!work.empty()) {
        mkdir(work.c_str(), 0770);
        mkdir((work + "/cache").c_str(), 0770);
        installCrashHandler(work);
        mc2_pc_set_log_dir((work + "/logs").c_str());
    }

    /* No se sondea EGL aqui: crear y destruir un EGLDisplay global en cada
       onResume invalidaba el display del hilo de render. GL_VERSION se obtiene
       una sola vez dentro de renderMain(), que ya posee el contexto real. */
    return env->NewStringUTF(("OK\nDATA_DIR=" + data + "\nWORK_DIR=" + work).c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setLaunchArgs(JNIEnv *env, jclass, jstring args) {
    const std::string s = jstringToStd(env, args);
    std::lock_guard<std::mutex> lock(gMutex);
    gLaunchArgs = s;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_boot(JNIEnv *env, jclass, jint fd, jlong size) {
    if (gPcImageLoaded.load()) {
        return env->NewStringUTF("OK\nALREADY_MAPPED=1");
    }
    int dupFd = dup(fd);
    if (dupFd < 0) {
        return env->NewStringUTF("ERR=No se pudo duplicar el descriptor del ejecutable");
    }

    if (size < 0x1000 || size > (64ll << 20)) {
        close(dupFd);
        return env->NewStringUTF("ERR=Tamano de mc2.exe fuera de rango (4 KB - 64 MB)");
    }

    uint8_t mz[64] = {0};
    if (!readAt(dupFd, 0, mz, sizeof(mz)) || mz[0] != 'M' || mz[1] != 'Z') {
        close(dupFd);
        return env->NewStringUTF("ERR=Se requiere mc2.exe de PC (cabecera MZ/PE32)");
    }

    uint32_t peOff = 0;
    memcpy(&peOff, mz + 0x3C, 4);
    if (peOff + 0x28 > (uint32_t) size) {
        close(dupFd);
        return env->NewStringUTF("ERR=Cabecera PE fuera de los limites del archivo");
    }

    /* Optional Header comienza en pe+0x18:
       +0x10 -> AddressOfEntryPoint (pe+0x28), +0x1C -> ImageBase (pe+0x34).
       Leer pe+0x10/pe+0x1C era un error: son campos de la cabecera COFF. */
    uint8_t pe[0x40] = {0};
    if (!readAt(dupFd, peOff, pe, sizeof(pe)) || memcmp(pe, "PE\0\0", 4) != 0) {
        close(dupFd);
        return env->NewStringUTF("ERR=Firma PE no encontrada en e_lfanew");
    }

    uint32_t entryRva = 0, imageBase = 0;
    memcpy(&entryRva, pe + 0x28, 4);
    memcpy(&imageBase, pe + 0x34, 4);

    std::vector<uint8_t> raw((size_t) size);
    if (!readAt(dupFd, 0, raw.data(), raw.size())) {
        close(dupFd);
        return env->NewStringUTF("ERR=No se pudo leer mc2.exe completo");
    }
    close(dupFd);

    if (!mc2_pc_memory_init_buffer(raw.data(), raw.size())) {
        return env->NewStringUTF("ERR=No se pudo mapear mc2.exe en el espacio de 512 MB");
    }
    gPcImageLoaded = true;

    char out[512];
    snprintf(out, sizeof(out),
             "OK\nSIZE=%lld\nBASE=0x%08X\nENTRY=0x%08X\nFORMAT=PE32",
             (long long) size, imageBase, imageBase + entryRva);
    PORTDBG("[DATA] mc2.exe mapeado · size=%lld base=0x%08X entryPE=0x%08X "
            "(stub SecuROM; OEP efectivo 0x0061958A)",
            (long long) size, imageBase, imageBase + entryRva);
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_attach(JNIEnv *env, jclass, jobject surface) {
    if (surface == nullptr || gShuttingDown.load()) return;
    gRunning = false;
    if (gThread.joinable()) gThread.join();

    ANativeWindow *win = ANativeWindow_fromSurface(env, surface);
    if (!win) {
        setError("ANativeWindow_fromSurface devolvio null");
        return;
    }

    gWindow = win;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gError.clear();
    }
    gFrames = 0;
    gFps = 0;
    gRunning = true;
    gAttached = true;
    gRenderThreadAlive = true;
    gThread = std::thread(renderThreadMain);
    startPcGameThreadIfNeeded();
    LOGI("render thread arrancado");
    PORTDBG("[LIFE] attach · hilo de render arrancado");
}

/* No bloqueante: onPause() debe volver de inmediato. El hilo de render libera
   EGL y ANativeWindow por su cuenta al salir del bucle. */
extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_detach(JNIEnv *, jclass) {
    PORTDBG("[LIFE] detach · senal no bloqueante al hilo de render");
    gRunning = false;
    gAttached = false;
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_detachSync(JNIEnv *, jclass, jint timeoutMs) {
    PORTDBG("[LIFE] detachSync(%d ms) · esperando salida limpia de EGL", (int)timeoutMs);
    gRunning = false;
    gAttached = false;
    const int limitMs = std::max(0, std::min(1000, (int)timeoutMs));
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(limitMs);
    while (gRenderThreadAlive.load() && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    if (!gRenderThreadAlive.load() && gThread.joinable()) {
        gThread.join();
    }
}

/* Apagado completo. BLOQUEANTE: la capa Java lo invoca en un hilo de fondo. */
extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_shutdown(JNIEnv *, jclass) {
    if (gShuttingDown.exchange(true)) return;

    gRunning = false;
    mc2_pc_request_stop();

    if (gThread.joinable()) gThread.join();
    if (gPcThreadCreated) {
        pthread_join(gPcThread, nullptr);
        gPcThreadCreated = false;
        gPcThread = 0;
    }

    mc2_pc_flush_session_log();
    mc2_pc_memory_shutdown();
    mc2_pc_clear_data_fds();
    gPcImageLoaded = false;
    gPcThreadRunning = false;
    gPcExited = false;
    gPcExitCode = 0;

    if (gWindow) {
        ANativeWindow_release(gWindow);
        gWindow = nullptr;
    }
    gFrames = 0;
    gFps = 0;
    gShuttingDown = false;
    LOGI("shutdown completo: EGL, hilos y memoria invitada liberados");
    PORTDBG("[LIFE] shutdown · EGL, hilos y 512 MB liberados");
}

/* Garantiza UTF-8 valido antes de NewStringUTF (MC2 puede registrar bytes crudos/XOR como en CHEAT). */
static jstring newSafeJString(JNIEnv *env, const char *src) {
    if (!src) return env->NewStringUTF("");
    std::string out;
    out.reserve(strlen(src) + 16);
    const unsigned char *p = reinterpret_cast<const unsigned char *>(src);
    while (*p) {
        unsigned char c = *p;
        if (c < 0x80) {
            out.push_back((c >= 0x20 || c == '\n' || c == '\t') ? static_cast<char>(c) : '?');
            p++;
        } else if ((c & 0xE0) == 0xC0 && p[1] && (p[1] & 0xC0) == 0x80 && c >= 0xC2) {
            out.push_back(static_cast<char>(p[0]));
            out.push_back(static_cast<char>(p[1]));
            p += 2;
        } else if ((c & 0xF0) == 0xE0 && p[1] && p[2] &&
                   (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
            out.push_back(static_cast<char>(p[0]));
            out.push_back(static_cast<char>(p[1]));
            out.push_back(static_cast<char>(p[2]));
            p += 3;
        } else {
            out.push_back('?');
            p++;
        }
    }
    return env->NewStringUTF(out.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_stats(JNIEnv *env, jclass) {
    char pc_logs[1024] = {0};
    mc2_pc_get_recent_logs(pc_logs, sizeof(pc_logs));
    for (char *p = pc_logs; *p; ++p) {
        if (*p == '\n') *p = '|';
    }

    std::string err;
    std::string gl;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        err = gError;
        gl = gGlInfo;
    }

    char buf[2048];
    snprintf(buf, sizeof(buf),
             "fps=%d\ngame_fps=%d\nframe_tenths_ms=%d\nrender_tenths_ms=%d\ngpu_tenths_ms=%d\nframes=%d\nwidth=%d\nheight=%d\nscale=%d\nfpscap=%d\n"
             "gl=%s\nerr=%s\npc_loaded=%d\npc_running=%d\npc_exited=%d\npc_frames=%u\n"
             "pc_draws=%u\npc_logs=%s",
             gFps.load(), gGameFps.load(), gFrameTenthsMs.load(), gRenderTenthsMs.load(), gGpuTenthsMs.load(), gFrames.load(), gWidth.load(), gHeight.load(),
             gScale.load(), gFpsCap.load(), gl.c_str(), err.c_str(),
             gPcImageLoaded.load() ? 1 : 0,
             gPcThreadRunning.load() ? 1 : 0,
             gPcExited.load() ? 1 : 0,
             mc2_pc_get_frame_count(),
             mc2_pc_get_draw_calls(),
             pc_logs);
    return newSafeJString(env, buf);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_keyEvent(JNIEnv *, jclass, jint dikCode, jboolean pressed) {
    static std::atomic<uint32_t> s_count{0};
    uint32_t n = ++s_count;
    if ((n & 0xFFu) == 1u) {
        PORTDBG("[INPUT] eventos acumulados=%u · ultimo DIK=0x%02X %s",
                n, (unsigned) dikCode, pressed == JNI_TRUE ? "DOWN" : "UP");
    }
    mc2_pc_set_key_state((int) dikCode, pressed == JNI_TRUE ? 1 : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_charEvent(JNIEnv *, jclass, jint ch) {
    mc2_pc_push_char((int) ch);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_mouseEvent(JNIEnv *, jclass, jint x, jint y, jint dx, jint dy,
                                     jboolean leftDown, jint msgType) {
    static std::atomic<uint32_t> s_mouse_count{0};
    uint32_t n = ++s_mouse_count;
    if (msgType == 1 || (n & 0x3Fu) == 1u) {
        PORTDBG("[MOUSE] ev=%u type=%d (%d,%d) delta=(%d,%d) left=%d",
                n, (int) msgType, (int) x, (int) y, (int) dx, (int) dy, leftDown == JNI_TRUE ? 1 : 0);
    }
    mc2_pc_set_mouse_state((int) x, (int) y, (int) dx, (int) dy,
                           leftDown == JNI_TRUE ? 1 : 0, (int) msgType);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pmc2android_xgowther2102_Native_gameWidth(JNIEnv *, jclass) {
    return (jint) mc2_pc_get_dev_w();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pmc2android_xgowther2102_Native_gameHeight(JNIEnv *, jclass) {
    return (jint) mc2_pc_get_dev_h();
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_resetInput(JNIEnv *, jclass) {
    PORTDBG("[INPUT] reset de las 256 teclas DirectInput");
    for (int dik = 0; dik < 256; dik++) {
        mc2_pc_set_key_state(dik, 0);
    }
}

/* La version numerica vive en build.gradle / BuildConfig.VERSION_TAG.
   Aqui solo se identifica el modulo nativo, para no duplicar la fuente. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_version(JNIEnv *env, jclass) {
    return env->NewStringUTF("mc2rt");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_dataUsage(JNIEnv *env, jclass) {
    return newSafeJString(env, mc2_pc_data_usage_summary());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_diagReport(JNIEnv *env, jclass) {
    return newSafeJString(env, mc2_diag_report());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_diagSummary(JNIEnv *env, jclass) {
    return newSafeJString(env, mc2_diag_summary());
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_diagReset(JNIEnv *, jclass) {
    mc2_diag_reset();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_dataProbe(JNIEnv *env, jclass, jstring path,
                                    jlong offset, jint len) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    std::string s = p ? p : "";
    if (p) env->ReleaseStringUTFChars(path, p);
    return newSafeJString(env, mc2_pc_probe_data(s.c_str(), (long long) offset, len));
}

/* Sonda de diagnostico: comprueba si el motor C puede abrir una ruta concreta
   con el UID de la app. Es la unica forma fiable de saber si Scoped Storage
   permite leer una carpeta externa elegida mediante SAF. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_pmc2android_xgowther2102_Native_probePath(JNIEnv *env, jclass, jstring path) {
    const std::string p = jstringToStd(env, path);
    char out[512];
    FILE *f = fopen(p.c_str(), "rb");
    if (!f) {
        int e = errno;
        snprintf(out, sizeof(out), "ERR errno=%d (%s)", e, strerror(e));
    } else {
        fseek(f, 0, SEEK_END);
        long size = ftell(f);
        fclose(f);
        snprintf(out, sizeof(out), "OK size=%ld", size);
    }
    PORTDBG("[DATA] probePath(%s) -> %s", p.c_str(), out);
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_setLogDir(JNIEnv *env, jclass, jstring dir) {
    const std::string d = jstringToStd(env, dir);
    if (!d.empty()) {
        mc2_pc_set_log_dir(d.c_str());
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_flushSessionLog(JNIEnv *, jclass) {
    mc2_pc_flush_session_log();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pmc2android_xgowther2102_Native_registerDataFdEx(JNIEnv *env, jclass,
                                           jstring relPath, jint fd, jlong size, jboolean isMod) {
    const std::string rel = jstringToStd(env, relPath);
    int total = mc2_pc_register_data_fd_ex(rel.c_str(), (int) fd, (long long) size,
                                           (isMod == JNI_TRUE) ? 1 : 0);
    if (isMod == JNI_TRUE || total <= 5 || (total % 25) == 0) {
        PORTDBG("[DATA] SAF registrado (%d, mod=%d): %s · %lld bytes",
                total, (isMod == JNI_TRUE) ? 1 : 0, rel.c_str(), (long long) size);
    }
    return (jint) total;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pmc2android_xgowther2102_Native_registerDataFd(JNIEnv *env, jclass,
                                         jstring relativePath, jint fd, jlong size) {
    const std::string rel = jstringToStd(env, relativePath);
    mc2_pc_register_data_fd(rel.c_str(), (int) fd, (long long) size);
    int total = mc2_pc_data_fd_count();
    if (total <= 5 || (total % 25) == 0) {
        PORTDBG("[DATA] SAF registrado (%d): %s · %lld bytes",
                total, rel.c_str(), (long long) size);
    }
    return (jint) total;
}

extern "C" JNIEXPORT void JNICALL
Java_com_pmc2android_xgowther2102_Native_clearDataFds(JNIEnv *, jclass) {
    int before = mc2_pc_data_fd_count();
    mc2_pc_clear_data_fds();
    PORTDBG("[DATA] %d descriptores SAF liberados", before);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pmc2android_xgowther2102_Native_dataFdCount(JNIEnv *, jclass) {
    return (jint) mc2_pc_data_fd_count();
}

