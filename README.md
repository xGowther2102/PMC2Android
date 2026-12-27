<p align="right">
  <b>Español</b> | <a href="README.en.md">English</a>
</p>

# PMC2Android — Midnight Club II (PC → Android ARM64)

<p align="center">
  <img src="mc2-pc-android/PMC2Android_logo.png" alt="PMC2Android Logo" width="540" />
</p>

> **Estado del proyecto:** **En desarrollo activo (`v0.9.2` Beta)** — Funcional y jugable, en mejora continua.

**PMC2Android** es un port nativo de **Midnight Club II (PC)** para Android, creado mediante **recompilación estática a ARM64** en lugar de emulación tradicional. En vez de traducir instrucciones x86 en tiempo real como un emulador, las `11,226` funciones originales del juego están convertidas directamente a código nativo de 64 bits sobre un puente propio de **Win32 + Direct3D 9 → OpenGL ES 3.0**, **AAudio/DirectMusic** y **FFmpeg**.

---

## Capturas de muestra

| Launcher (`v0.9.2`) | Menú principal en juego (`60 FPS`) |
| :---: | :---: |
| ![Launcher PMC2Android](docs/screenshots/launcher.png) | ![Menú principal Midnight Club II](docs/screenshots/main_menu.png) |

---

## Qué incluye que NO tiene el Midnight Club II vanilla de PC

Además de llevar el juego completo de PC a Android sin emulador, PMC2Android incorpora mejoras gráficas, utilidades y parches integrados:

### Mejoras gráficas, Widescreen y rendimiento (OpenGL ES 3.0)
* **Detección automática de hardware:** identifica tu GPU, núcleos de CPU y RAM para sugerir el perfil gráfico óptimo (*Recomendado*, *Bajo*, *Medio*, *Alto* o *Personalizado*).
* **Supersampling y escalado (`50%` – `200%`):** juega a resolución reducida para máxima fluidez o por encima de la resolución nativa para mayor nitidez.
* **Widescreen Hor+ y FOV 3D (`85%` – `125%`):** relación de aspecto `16:9`, `Completa` o `4:3`, con corrección Hor+ aplicada únicamente a la proyección 3D en perspectiva para mantener intacta la interfaz 2D.
* **Post-procesado y calidad moderna:** **Bloom selectivo** para luces/neones nocturnos, anti-aliasing **FXAA**, filtro de **nitidez/contraste nocturno**, **MSAA (`2x` / `4x`)**, filtrado anisotrópico (`hasta 16x`), niebla atmosférica y depth buffer de 24 bits.
* **Medidor de rendimiento estilo PP4D:** barra HUD configurable (`FPS`, `COMP`, `FULL`) y posicionable (`IZQ`, `CEN`, `DER`) con evasión dinámica del HUD táctil, mostrando FPS, uso de CPU, tiempo de GPU (`ms`), RAM y temperatura.
* **Carga y estabilidad:** carga del menú acelerada ~2.7× (`19.9 s → 7.3 s` en POCO F3 al evitar montar `.dat` stock redundantes), alineación **16 KB** (Android 15+), preferencias atómicas entre procesos (`ProcessPrefs`), afinidad Big-Core y soporte **ADPF**.

### Framework `mc2hook` integrado (adaptación nativa ARM64 de [jtxredline/mc2hook](https://github.com/jtxredline/mc2hook))
Opciones activables desde *Ajustes → MC2HOOK / Online* (basado en el fork [mc2hook](https://github.com/jtxredline/mc2hook)):
* **Soporte OpenSpy integrado:** opción lista para volver a conectar el modo multijugador tras el cierre de GameSpy.
* **Reflejos de carrocería HD:** resolución ampliable (`128` hasta `1024 px`), actualización sin saltos de frames y shaders de carrocería.
* **Mundo y tráfico:** mayor distancia de dibujado y tráfico (`1.0x` – `2.5x`), modelos de jugador en coches de la IA, sombras de vehículo ajustables (`50%` – `150%`) y expansión de límites del mapa.
* **Física y correcciones clásicas:** fix de *burnout/nitro* a 60 FPS, fix del desplazamiento rápido en menús con mando, reversa en Transmisión Manual, **Time Warp (`0.5x` – `1.5x`)** y **gravedad ajustable** (sincronizados en vivo).

### Gestor de Mods, Verificador Extenso y Respaldo Original
* **Verificador Extenso (2 niveles):** escaneo rápido en 1 pasada con caché en arranque y auditoría profunda en *Archivos → Datos SAF* (`mc2.exe`, `assets_p.dat` `Dave`/ZIP, `streams_pc.dat`, 27 `cpvs`, 27 `texture_x`, 83 vídeos `.bik`, 26 `.dls`, 48 `.sgt`, `userdata/`, espacio libre y margen de FDs).
* **Motor de Mods reparado (`is_mod` + `mods_overlay.zip`):** etiqueta mods por origen sin afectar los `.dat` stock, empaqueta archivos sueltos en `cache/mods_overlay.zip` (`STORED`, incluye `model/`, `geometry/`, `fonts/`, `tune/`, etc.), soporta paquetes `.dat`/`.zip` y auto-activa `multi_dat` solo cuando hay mods.
* **Backup Original:** crea y restaura en un toque una copia de respaldo de los archivos originales del juego antes de probar modificaciones.

### Controles `Velocity`, Trucos / Trainer y Launcher
* **HUD táctil `Velocity`:** 14 iconos propios estilo MC2, editor visual interactivo (`60%` – `165%`), guía de botones en vivo y soporte de plantillas (`Velocity`, `Xbox`, `PlayStation`, `Switch`).
* **Soporte mejorado de mando físico:** remapeo completo, zona muerta radial con histéresis, fix `BACK→SELECT` en mandos Bluetooth y auto-ocultado del HUD táctil.
* **Menú rápido en partida (`PAD | CFG | FPS | MC2 | CHT`):** ajustes al vuelo, teclado virtual y pestaña **`CHT` (Trucos / Trainer)** con los trucos nativos de MC2 PC (*Opciones → Trucos*, seguros para partidas guardadas), desbloqueos granulares de campaña, acciones rápidas (*Saltar coche*, *Reparar coche*, *Boost turbo frontal*, *Freno total*, *Ganar carrera*), trainer en vivo (*Auto-reparación*, *Super agarre*, *Turbo aceleración*, *Sin policía*, *Congelar reloj/IA*) y ajustes de entorno.
* **Launcher de 5 pestañas y 4 temas:** *L.A. Midnight*, *Paris Noir*, *Tokyo Drift* y *Mono*, tipografía *Google Sans Flex*, banda sonora de menú renderizada desde `dmsynth.dll`, comprobador de actualizaciones de GitHub (*Info → Actualizaciones*), interfaz limpia sin emojis y compatibilidad total con **Android 8.0 – 16+ (Scoped Storage / SAF)**.
* **Diagnósticos y reportes:** log asíncrono sin costo en FPS (`mc2_session.log` / `.prev.log`), `CrashReporter` con `ApplicationExitInfo` y aviso automático de fallos, más exportación/compartir de paquete `.zip` desde *Info → Logs y Crash* o *FPS*.

---

## Requisitos
* Android **8.0** o superior (**64 bits / `arm64-v8a`**).
* GPU compatible con **OpenGL ES 3.0**.
* ~1.5 GB de almacenamiento libre para los datos del juego.

---

## Cómo instalar y jugar

### 1. Descargar la app y los datos del juego
1. Descarga e instala el **APK** desde la pestaña **[Releases](../../releases/latest)**.
2. Descarga el paquete con los datos del juego: **[Midnight Club II (Datos del juego)](https://1drv.ms/u/c/096fdc474672e2fd/IQDmJIvbFwmLSrw-XqS5-O2YAVZprXXCJn5VrMr5BR761F0?e=OniMUs)**.

> [!NOTE]
> El APK no incluye los archivos multimedia del juego. Es obligatorio descargar y descomprimir este paquete para poder jugar.

### 2. Descomprimir en la ruta exacta
Descomprime el archivo descargado (por ejemplo con **ZArchiver** o **RAR** en Android, o desde PC) en la raíz del almacenamiento interno de tu teléfono, exactamente aquí:

```text
/sdcard/Midnight Club II/
```

*(En el gestor de archivos de Android equivale a `Almacenamiento interno/Midnight Club II/`).*

Asegúrate de que **justo dentro** de esa carpeta queden los archivos y carpetas principales (evita crear carpetas duplicadas como `Midnight Club II/Midnight Club II/`):

```text
/sdcard/Midnight Club II/
├── assets_p.dat
├── streams_pc.dat
├── mc2.exe
├── audio/
├── city/
├── texture_x/
├── userdata/
├── video/
└── mods/              ← opcional, coloca aquí tus mods (ej. ProyectR)
```

### 3. Primer inicio
1. Abre **PMC2Android**.
2. Pulsa **Seleccionar carpeta del juego** y elige la carpeta `Midnight Club II` en tu almacenamiento interno para otorgarle permiso.
3. Cuando el verificador marque todos los recursos como listos, pulsa **Jugar**.

### Partidas guardadas (`.sav`)
Tus partidas se almacenan en:
```text
/sdcard/Android/data/com.pmc2android.xgowther2102/files/Midnight Club II/userdata/
```
*(Si cambias entre una build de pruebas y un Release firmado con otra clave, respalda antes tu `.sav` porque desinstalar la app borra su carpeta privada en `Android/data`).*

---

## Notas de versiones e historial del desarrollo

* **`v0.9.2` (Actual — Beta en desarrollo):**
  * **Carga ~2.7× más rápida:** eliminados 54 montajes `.dat` stock redundantes (`19.95 s → 7.3–7.6 s` en menú en POCO F3) y quitado `madvise` innecesario en freelists (`minflt -80%`, menor RSS).
  * **Launcher rediseñado y `INFO` completo:** 5 pestañas sin parpadeos, 4 temas (*L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, *Mono*), tipografía *Google Sans Flex*, BGM de menú (`dmsynth.dll`), `INFO` con 9 secciones, cero emojis y actualizador de GitHub (*Info → Actualizaciones*).
  * **HUD `Velocity`, Widescreen Hor+ y métricas estilo PP4D:** 14 iconos propios estilo MC2, editor interactivo, remapeo de mando, aspecto `16:9`/`Completa`/`4:3` con Hor+ y FOV 3D (`85%–125%`) y barra `FPS/COMP/FULL` (`IZQ/CEN/DER`) con evasión dinámica de controles.
  * **Menú rápido `CHT` (Trucos / Trainer):** trucos integrados de MC2 PC, desbloqueos granulares seguros para campaña y trainer externo (*Auto-reparación*, *Super agarre*, *Turbo aceleración*, *Boost frontal*, *Freno total*, *Saltar coche*, *Reparar*, *Ganar carrera*, *Sin policía*, *Congelar reloj/IA*).
  * **Verificador Extenso, `MODS` y Logs:** escaneo SAF de 1 pasada con caché + auditoría profunda (226 archivos, `mc2.exe`, `Dave`/ZIP, `cpvs`, `texture_x`, `.bik`, `.dls`/`.sgt`, `StatFs`, FDs), motor de mods `is_mod` + `cache/mods_overlay.zip`, log asíncrono `mc2_session.log` (deduplicado en inicio), `CrashReporter` (`ApplicationExitInfo`) y exportación/compartir `.zip`.
  * **Estabilidad y compatibilidad:** alineación `16 KB` (Android 15+), `ProcessPrefs` atómico entre procesos, afinidad Big-Core y ADPF.
* **`v0.9.0`:**
  * **Soporte de idioma Inglés y Español:** añadido selector de idioma (`Automático`, `Español`, `English`) en *Configuración → Interfaz / Idioma* y botón rápido `🌐 ES → EN` en la cabecera de Configuración, con cambio instantáneo en launcher, configuración, mods, créditos y menú rápido.
  * Textos del launcher y diálogos unificados a tono neutral y créditos actualizados en ambos idiomas.
* **`v0.8.9`:**
  * Corregido el bug de dirección automática al acelerar, usar nitro o ir en reversa en dispositivos con `InputDevice: 0` (`mouse.map`).
  * Desactivada por defecto la inyección táctil de ratón (con botón `RATÓN: OFF/ON` en el menú rápido `⚙`) para evitar toques fantasma alrededor de los botones.
* **`v0.8.x`:**
  * Integración nativa ARM64 de **mc2hook** con pestaña dedicada en *Configuración* (OpenSpy, reflejos hasta 1024 px, burnout a 60 FPS, reversa manual, distancia de tráfico, time warp y gravedad).
  * Nuevo gestor visual de **Mods** con prioridad por orden, soporte `.zip` y sistema **Backup Original**.
* **`v0.4.x` – `v0.7.x`:**
  * Renderizado completo D3D9 → OpenGL ES 3.0 con soporte de texturas paletizadas (`P8`), compresión `DXT1/3/5`, niebla, post-procesado nocturno (Bloom/FXAA) y detector automático de GPU.
  * Audio estéreo de baja latencia vía AAudio, música MP3 desde `streams_pc.dat` y vídeo `.bik` con FFmpeg.
  * Motor de archivos adaptado a **Scoped Storage / SAF** en Android modernos (sin errores de permisos ni acceso a `/sdcard/` restringido).
* **`v0.2.0` – `v0.3.0` (Bases iniciales):**
  * Transición de pruebas iniciales a la recompilación completa de la versión PC (`11,226` funciones en ARM64), primer arranque completo del menú principal y primer renderizador táctil en vivo.

### En progreso / Limitaciones actuales
* El proyecto sigue **en desarrollo activo**: algunas funciones avanzadas como OpenSpy dependen de servidores comunitarios activos, las opciones gráficas más pesadas (MSAA + Supersampling alto) requieren dispositivos de gama media-alta/alta, y la validación en carrera real de los trucos externos más recientes (`GANAR CARRERA`, boost/salto) y de paquetes de mods en `cache/mods_overlay.zip` continúa en la siguiente versión.

---

## Desarrollo y código fuente

Si quieres compilar el port desde cero, revisar el motor recompilado o consultar cómo se manejan las variantes **Debug**, **Release** y las ramas del repositorio, toda la documentación técnica está en **[DEVELOPMENT.md](DEVELOPMENT.md)**.
