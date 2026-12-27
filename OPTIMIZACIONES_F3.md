# Optimizaciones de rendimiento — PMC2Android (POCO F3)

Fecha: 2026-11-19. Dispositivo de prueba: POCO F3 (alioth, Adreno 650), serial ADB `9894a892`.
El F8 Pro **no** se ha probado todavía.

## Cambios aplicados

### 1. Caché de texturas por copia del origen (`mc2-pc-android/src/pc_runtime.c`)
- **Problema:** el juego bloquea/desbloquea la misma textura cada frame (p. ej. 1024×512,
  formato 22). El runtime la redecodificaba y resubía a GL siempre, aunque el contenido no
  cambiara: ~2.3 ms de CPU por frame.
- **Solución:** en `ensure_host_texture_rgba` se guarda una copia del buffer de origen
  (`src_copy`) y se compara con `memcmp` en el siguiente lock. Si es idéntica, se reutiliza
  el contenido decodificado y no se resube.
- **Medido:** `tex` por frame pasó de ~2.3 ms a ~21 µs en el menú.

### 2. Caché de vértices por puntero (`pc_runtime.c`, `record_draw_call`)
- **Problema:** el mismo vértice de origen se extraía varias veces por frame (tiras, abanicos,
  geometría compartida entre batches): ~3.4 ms por frame en escena pesada.
- **Solución:** tabla hash de 65536 entradas indexada por la dirección del vértice en memoria
  invitada. Solo se invalida al vaciar el frame.
- **Medido:** `vc_hit=39660 vc_miss=0` en el menú (100% de aciertos).

### 3. Skinning más barato (`pc_runtime.c`)
- Se saltan los huesos con peso 0 y la normal se rota solo con el hueso dominante.

### 4. Decodificación NEON (`pc_runtime.c`)
- Formato 22 (X8R8G8B8): swap B/R con `vrev32q_u16` + máscara, y canal alpha a 255 con
  `vbslq_u8`. De ~1.9 ms a ~0.7–1.0 ms por textura de 1024×512.
- DXT1/3/5: camino NEON para bloques 4×4 completos dentro de los límites (compilado; no se
  ha ejercitado en ejecución en las pruebas realizadas).

### 5. HUD con métricas reales (`GameActivity.java`, `mc2_runtime.cpp`)
- El contador ya no mezcla frames del juego con frames presentados: muestra FPS de render
  y, si difieren, `(juego N)`.
- `render_tenths_ms` = CPU del frame sin la espera de vsync.
- `gpu_tenths_ms` = tiempo real de GPU con `GL_EXT_disjoint_timer_query` (dos objetos de
  query alternados, resultado leído un frame después con `glGetQueryObjectivEXT`).
- En estilo detallado se oculta la frecuencia de GPU cuando el equipo no la expone (antes
  aparecía un `GPU -` que se confundía con la medición de GPU).

## Mediciones en POCO F3

| Escenario | Antes | Después |
|---|---|---|
| Texturas por frame (menú) | ~2.3 ms | ~21 µs |
| Extracción de vértices (escena pesada) | ~3.4 ms | ~70 µs (menú) |
| Decode 1024×512 fmt 22 | ~1.9 ms | ~0.7–1.0 ms |
| GPU real (menú 3D) | — | 3.0 ms |
| GPU real (juego) | — | 1.0–1.1 ms |
| CPU del frame (HUD) | — | ~16 ms |
| Temperatura | — | 35–39 °C |
| Crashes | — | 0 |

Cadencia de `Present()`: ~59–60 fps reales en modo libre (2 880 frames en 48.8 s).
Los 60 `Present`/s provienen de `sub_005F0F00` (bucle de espera del juego, categoría
*game_debug*), no de un fallo del port.

## Pendiente / no verificado

1. **Menú 3D corrupto** (fondo morado con triángulo gigante). Ya ocurría antes de estas
   optimizaciones; sin diagnosticar (clear/viewport vs. textura persistente).
2. **Medición en carrera real** con este build: pendiente.
3. **DXT por NEON**: compilado pero no ejercitado en ejecución.
4. **F8 Pro**: sin probar (a la espera de que el usuario lo indique).

## Cómo compilar e instalar

```sh
# 1) Si se tocó pc_runtime.c: recompilar la librería estática
cd "C:/Users/mamal/WorkBuddy AI/PORTS/PMC2Android/mc2-pc-android"
python scripts/build_arm64.py

# 2) Compilar el APK
cd "C:/Users/mamal/WorkBuddy AI/PORTS/PMC2Android/mc2-recomp-android"
export JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-25.0.5.8-hotspot"
cmd.exe /c "gradlew.bat :app:assembleDebug"

# 3) Instalar y lanzar
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.pmc2android.xgowther2102/.GameActivity
```

## Notas de diagnóstico

- `dumpsys gfxinfo` mide la UI de la app, **no** el render nativo: no sirve para evaluar la
  partida.
- Los logs `[PROF]` / `[TEXDBG]` se usaron durante el desarrollo y ya están desactivados en
  el build actual.
