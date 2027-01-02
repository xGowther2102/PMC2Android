# Guía de Usuario — PMC2Android

Guía paso a paso para instalar, configurar y jugar **Midnight Club II** en Android.

---

## 1. Qué necesitas antes de empezar

* Un teléfono o tablet con **Android 8.0 o superior** (64 bits).
* Al menos **1.5 GB libres** en la memoria interna.
* El **APK** de PMC2Android desde **[Releases](../../releases/latest)**.
* Los archivos originales del juego de PC (**[Datos del juego](https://1drv.ms/u/c/096fdc474672e2fd/IQDmJIvbFwmLSrw-XqS5-O2YAVZprXXCJn5VrMr5BR761F0?e=OniMUs)**).

> El APK no trae los archivos multimedia del juego; necesitas descargar ambos.

---

## 2. Instalación paso a paso

1. Instala el APK de **PMC2Android**.
2. Descomprime el archivo de datos con **ZArchiver**, **RAR** o desde tu PC directamente en la memoria interna:

```text
/sdcard/Midnight Club II/
```

3. Revisa que **no quede una carpeta repetida** (`Midnight Club II/Midnight Club II/`). Dentro deben verse directamente:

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
└── mods/        (opcional)
```

4. Abre **PMC2Android**, toca **Seleccionar carpeta del juego** y elige `Midnight Club II`.
5. Cuando arriba aparezca **LISTO**, toca **JUGAR**.

---

## 3. Qué ajustes gráficos usar según tu teléfono

Puedes cambiar todo en **Ajustes → Gráficos** y **Ajustes → Rendimiento**. Cada opción tiene una explicación corta debajo.

| Tipo de teléfono | Perfil sugerido | Ajustes clave |
| --- | --- | --- |
| **Gama baja / entrada** (ej. Helio G85 / Mali-G52) | **Bajos** | Escala `75%`, **Límite FPS: `30`**, **VSync: `ON`**. Si ves pantalla negra con sonido, cambia **Backend** a **`GLES 2.0`**. |
| **Gama media** | **Medios** | Escala `100%`, **FXAA: `ON`**, **Bloom: `OFF`**, **Límite FPS: `60`** (o `30` si se calienta). |
| **Gama alta** (ej. Snapdragon 8xx / POCO F3 o superior) | **Recomendado** o **Alto** | Escala `100%`–`150%`, **Widescreen Hor+: `ON`**, **Bloom / FXAA: `ON`**, **60 FPS**. |

**Consejo:** si activas **MSAA** o subes mucho la escala y notas tirones, bájalo primero a `OFF` o `100%`.

---

## 4. Controles táctiles (`Velocity`) y mando físico

En la pestaña **Mando** puedes personalizarlo todo:

* **Plantilla virtual:** elige el estilo *Velocity*, *Xbox*, *PlayStation* o *Switch*.
* **Modo dirección:** usa *Stick* (joystick) o *Flechas*.
* **Esquema de botones:** *Xbox Moderno* (gatillos para acelerar/frenar) o *Clásico PS2*.
* **Stick flotante:** el joystick se centra donde apoyes el pulgar izquierdo.
* **Editar layout táctil:** mueve y cambia el tamaño de cada botón directamente sobre la pantalla.
* **Guía de botones Velocity (14):** muestra qué hace cada icono.
* **Mando físico (Bluetooth/USB):** puedes remapear los 12 botones, activar el intercambio tipo Nintendo (`A/B`, `X/Y`), ajustar la zona muerta si tu stick se mueve solo y ocultar los controles táctiles automáticamente cuando conectes un mando.

---

## 5. Menú rápido dentro del juego

Mientras juegas, puedes abrir el menú rápido pulsando **MENU** en pantalla, el botón **Atrás** del teléfono o el botón **Guía / Home** del mando.

Ahí encontrarás:

* **`PAD`:** ajustes rápidos de controles, plantilla y teclado virtual.
* **`CFG`:** cambios rápidos de pantalla, aspecto y opciones visuales sin salir.
* **`FPS`:** muestra u oculta el medidor de rendimiento y cambia su posición (`Izquierda`, `Centro` o `Derecha`).
* **`MC2`:** mejoras opcionales de `MC2HOOK` (reflejos, distancia de visión, velocidad del juego, gravedad, etc.).
* **`CHT`:** trucos clásicos de Midnight Club II, desbloqueos por categoría (carreras, ciudades, coches) y extras en vivo (*reparar coche*, *salto*, *boost*, *sin policía*, etc.). Los trucos no dañan tu partida guardada.

---

## 6. Mods y copias de seguridad

1. Copia tus mods dentro de `/sdcard/Midnight Club II/mods/` (pueden ser carpetas con archivos o paquetes `.dat` / `.zip`).
2. En el launcher abre **Archivos → Mods** y pulsa **Reescanear**.
3. Antes de probar muchos cambios, te recomendamos usar **Backup Original** para guardar una copia limpia y restaurarla si algo sale mal.

---

## 7. Partidas guardadas y actualizaciones

* Tus partidas guardadas (`.sav`) se encuentran en:

```text
/sdcard/Android/data/com.pmc2android.xgowther2102/files/Midnight Club II/userdata/
```

> **Importante:** si desinstalas la app, Android borra esa carpeta privada. Antes de desinstalar o cambiar de versión firmada con otra clave, copia tu `.sav` a otro lugar. Al actualizar normalmente (instalar encima), tus partidas se conservan.

* Para buscar nuevas versiones, entra a **Info → Actualizaciones**, pulsa **Buscar ahora** y toca **Qué hay de nuevo** para ver los cambios.

---

## 8. Solución rápida de problemas

| Problema | Qué hacer |
| --- | --- |
| **Pantalla negra pero se escucha sonido** | Ve a **Ajustes → Gráficos**, cambia **Backend** a **`GLES 2.0`**, elige perfil **Bajos** y vuelve a probar. |
| **FPS bajos o con tirones** | Elige perfil **Bajos**, baja la **Escala de resolución** a `75%`, pon **Límite FPS** en `30` y **VSync** en `ON`. |
| **Menús o botones volteados al revés** | Actualiza a **`v0.9.3`** o superior; ya se desactivó el espejo automático para idiomas como árabe. |
| **Un mod no aparece** | Revisa que esté en `mods/`, pulsa **Reescanear** en **Archivos → Mods** y comprueba que no tenga carpetas repetidas. |
| **El juego se cierra solo o falla al abrir** | Entra a **Archivos → Datos SAF** para verificar que no falte ningún archivo. Luego abre **Info → Logs y Crash**, pulsa **Compartir .ZIP** y adjúntalo al abrir un reporte en [GitHub Issues](https://github.com/xGowther2102/PMC2Android/issues). |
