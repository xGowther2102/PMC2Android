# AUDIT_INDEX.md — PMC2Android Performance, Stability & Compatibility Audit

- **Fecha:** 2026-12-25
- **Base auditada:** `v0.9.0` + WIP en rama `dev` (`12` archivos modificados, `+2,478/-510`, sufijo `-debug.1`).
- **Alcance:** Auditoría estática por slices (`tokless`/`rg`). Sin cambios de código aplicados.

## 1. Rendimiento (PERF)

| ID | Sev | Archivo y Rango | Causa Raíz Verificada | Fix Sugerido |
| :--- | :--- | :--- | :--- | :--- |
| `PERF-01` | `P0` | `mc2-pc-android/src/pc_runtime.c:L2048-L2063,L2634-L2735,L5453-L5476` | Regresión del caché `src_copy`/`memcmp` + incremento doble de `dirty_ver` en `LockRect` y `UnlockRect`. | **Fixed (Fase 1):** restaurados `src_copy`/`src_copy_bytes` (`<=8 MiB`, chequeo `GUEST_MEM_SIZE`), `calc_d3d_surface_bytes()` y `memcmp`; eliminado incremento redundante en `LockRect`. |
| `PERF-02` | `P0` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1410-L1570,L1670-L1672,L2392-L2535,L2583-L2595,L2688-L2695` | `glCopyTexSubImage2D` copiaba todo el framebuffer (`vw×vh`) a `persistTex` en cada frame incluso con `useSceneFbo == true`. | **Fixed (Fase 1):** ping-pong `sceneResolveFbo[2]`/`sceneTex[2]` + `scenePrevValid`; `glCopyTexSubImage2D` solo si `!useSceneFbo`. |
| `PERF-03` | `P1` | `mc2-pc-android/src/pc_runtime.c:L2622-L2658,L2788-L2825,L2860-L2898,L2955-L2970` | Doble pasada NEON en `fmt 22`, doble escaneo de `alpha_bleed`, `dxt_neon_ready()` por bloque. | **Fixed (Fase 2):** `fmt 22` fusionado con `vorrq_u8` en 1 pasada, `bleed_transparent_rgb` devuelve `int` (1 escaneo) y `use_dxt_neon` elevado fuera del bucle. |
| `PERF-04` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1416-L1417,L2474-L2492` | Falta `glInvalidateFramebuffer` en adjuntos transitorios TBDR. | **Fixed (Fase 2):** `pInvalidateFramebuffer` invalida MSAA color+DS tras blit y DS en single-sample antes de post-FX. |
| `PERF-05` | `P2` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1080-L1090`, `mc2-pc-android/src/pc_runtime.c:L4961-L4976` | Escaneo/LOGI en callback RT de AAudio y bucle de batches en `Present()` incluso en Release. | **Fixed (Fase 2):** eliminado escaneo/LOGI de `aaudioDataCallback` y log `Present()` bajo `#if !defined(MC2_RELEASE) || !MC2_RELEASE`. |

## 2. Estabilidad (STAB)

| ID | Sev | Archivo y Rango | Causa Raíz Verificada | Fix Sugerido |
| :--- | :--- | :--- | :--- | :--- |
| `STAB-01` | `P0` | `ProcessPrefs.java` (nuevo), `GameConfig.java:L99-L245`, `GameDataManager.java:L120-L126,L324-L350`, `ModManager.java:L103-L124`, `AppLang.java:L33-L38` | `GameActivity` (`android:process=":game"`) compartía `SharedPreferences(MODE_PRIVATE)` con el launcher (caché obsoleto/pérdida de ajustes). | **Fixed (Fase 1):** `ProcessPrefs` `.properties` con lock en proceso + `FileChannel.lock()` + `fsync` + `rename` y migración automática única desde `SharedPreferences`. `rg getSharedPreferences` = solo migración. |
| `STAB-02` | `P0` | `mc2-pc-android/src/pc_runtime.h:L174-L177`, `pc_runtime.c:L2070-L2265,L4046-L4130`, `mc2_runtime.cpp:L2390-L2394` | `com_release` liberaba VB/IB sin `mc2_frame_swap_lock()` al llenarse la cola (UAF) y usaba `g_frame_count` en vez de frames consumidos por GL. | **Fixed (Fase 1):** `mc2_pc_mark_gl_frame_consumed(rf->frame_id)` + `g_gl_consumed_frame_id` en `flush_deferred_com_frees()` (timeout 60f si GL pausado), `mc2_frame_swap_lock()` en todo `destroy_com_storage()` inmediato (incl. fallback VB/IB y tex) y stamps `cur_build_frame = g_frame_count + 1u`. |
| `STAB-03` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1660-L1676,L2014-L2045` | `hasFullColorClear` no excluía `isSubVp` y `Clear` con `has_scissor` en `toFbo` usaba el viewport de pantalla. | **Fixed (Fase 2):** excluido `cbSubVp` de `hasFullColorClear` y `vpBox` fijado a `{0,0,target_w,target_h}` cuando `toFbo` está activo. |
| `STAB-04` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L3460-L3480`, `Native.java:L59-L63`, `GameActivity.java:L1240-L1290,L1855-L1895` | `detach()` no esperaba salida de EGL y `killProcess` tras `1500 ms` podía truncar `shutdown`/`.sav`. | **Fixed (Fase 3):** `Native.detachSync(300)` en `surfaceDestroyed()`, espera `3000 ms` en `performFullExit()` + `syncSavesFromLocalToSaf()` previo a `killProcess`. |
| `STAB-05` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1090-L1136,L1469-L1498`, `GameActivity.java:L16-L18,L150-L153,L388-L450,L1810` | `AAudio` sin `errorCallback`/reconexión ni cascada `LOW_LATENCY→NONE`, y sin `AudioFocusRequest`. | **Fixed (Fase 2):** `openAAudioStream()` (`LOW_LATENCY→NONE`) + `aaudioErrorCallback` + reapertura ante `DISCONNECTED` (>=1s) + `AudioFocusRequest` (`USAGE_GAME`/`CONTENT_TYPE_SONIFICATION`). |

## 3. Compatibilidad (COMPAT)

| ID | Sev | Archivo y Rango | Causa Raíz Verificada | Fix Sugerido |
| :--- | :--- | :--- | :--- | :--- |
| `COMPAT-01` | `P0` | `mc2-recomp-android/app/src/main/cpp/CMakeLists.txt:L29-L31`, `mc2-recomp-android/app/build.gradle:L94-L103` | Faltaba `-Wl,-z,max-page-size=16384` y empaquetado `STORED` alineado a 16 KB para Android 15+/16. | **Fixed (Fase 1):** añadido `-Wl,-z,max-page-size=16384` y `useLegacyPackaging = false`. Verificado: `libmc2rt.so` `3× LOAD Align 0x4000`, APK `comp=0 data_off=0x19e0000 aligned16k=True`. |
| `COMPAT-02` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L1406-L1409,L1552,L1586-L1593,L1899-L1910,L1961-L1966` | Fallback GLES 2.0 usaba `GL_RGBA8` y `GL_DEPTH24_STENCIL8_OES` sin comprobar extensiones `GL_OES_*`. | **Fixed (Fase 2):** guards `hasPackedDS`/`hasRgba8` → `dsRbFmt`/`sceneTexFmt` (stencil adjunto solo si `hasPackedDS`). Nota: `GL_UNSIGNED_INT` pendiente si hay GPU GLES 2.0 sin `GL_OES_element_index_uint`. |
| `COMPAT-03` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L434,L602-L624` | `pow(clamp(lum, 0.0, 1.0), 1.65)` podía generar `NaN` en Mali/PowerVR si `lum == 0.0`; shaders bloom usaban `mediump`. | **Fixed (Fase 2):** `pow(max(clamp(lum, 0.0, 1.0), 1e-4), 1.65)` y `highp` condicional (`GL_FRAGMENT_PRECISION_HIGH`) en `kBloomExtractShader`/`kBloomBlurShader`. |
| `COMPAT-04` | `P1` | `mc2-recomp-android/app/src/main/cpp/mc2_runtime.cpp:L3115-L3126` | `registerAll` retiene hasta `2048` FDs simultáneos (riesgo `EMFILE` con `RLIMIT_NOFILE = 1024`). | **Fixed (Fase 2):** `setrlimit(RLIMIT_NOFILE)` hasta `min(rlim_max, 4096)` en `Native_init`. |
| `COMPAT-05` | `P2` | `mc2-recomp-android/app/src/main/java/com/pmc2android/xgowther2102/GpuTierDetector.java:L106-L132` | Clasificación incompleta para GPUs recientes (`Mali-G615` → `MID`, `Mali-G925` sin prefijo `Immortalis` → `HIGH`). | **Fixed (Fase 3):** `G1-Ultra`/`Mali-G9xx` → `ULTRA`, `G615+`/`78`/`77`/`Xclipse 540+` → `HIGH`, `G610`/`68+`/`72`/`76` → `MID`. |

## 4. Mejoras Fase 3 Portadas de `PDG3` / `PREO` / `PP4D` / `L4D2`
- **Afinidad Big/Prime + `PR_SET_TIMERSLACK(1)`:** `pinCurrentThreadBigCores()` en `mc2_runtime.cpp` para `pc-game` y `gl-render` (`cpuinfo_max_freq` → `sched_setaffinity`).
- **ADPF dinámico (`dlopen`):** `AdpfHelper` en `mc2_runtime.cpp` (`APerformanceHint_*`, target según `gFpsCap`, reporte `preSwap - loopStart`).
- **Crash log async-signal-safe:** `installCrashHandler()` + `mc2CrashSignalHandler()` (`SIGSEGV`/`ABRT`/`BUS`/`FPE`/`ILL` → `logs/mc2_crash.log` con rotación a `.prev.log`, sin heap).
- **`RendererRecovery` (boot latch):** `mc2_boot_trial.txt` en `GameActivity.java` (creado en `tryAttach()`, borrado tras `120` frames o salida limpia; si persiste al arrancar, degrada a `hwVtx=0`, `msaa=0`, `bloom=0`, `fxaa=0`, `scale<=100`).
- **Flags ARM64 seguros (`CMakeLists.txt:L29-L31`):** `-fno-stack-protector -fno-math-errno -fomit-frame-pointer` + `-Wl,--icf=safe -Wl,-O3` (mantiene `3× PT_LOAD Align 0x4000`, `libmc2rt.so` `26,720,264 B`).
