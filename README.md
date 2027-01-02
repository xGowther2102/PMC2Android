<p align="right">
  <b>Español</b> | <a href="README.en.md">English</a>
</p>

# PMC2Android — Midnight Club II (PC en Android)

<p align="center">
  <img src="mc2-pc-android/PMC2Android_logo.png" alt="PMC2Android Logo" width="540" />
</p>

> **Estado del proyecto:** **En desarrollo activo (`v0.9.3` Beta)** — Funcional y jugable, con mejoras constantes.

**PMC2Android** te permite jugar **Midnight Club II (PC)** de forma **nativa en Android**, **sin emulador**, usando los archivos originales del juego de PC. Corre directamente en teléfonos de 64 bits con gráficos mejorados, controles táctiles y soporte para mandos.

---

## Capturas de muestra

| Launcher (`v0.9.3`) | Menú principal en juego (`60 FPS`) |
| :---: | :---: |
| ![Launcher PMC2Android](docs/screenshots/launcher.png) | ![Menú principal Midnight Club II](docs/screenshots/main_menu.png) |

---

## Qué incluye de nuevo

* **Gráficos ajustables:** perfiles automáticos según tu teléfono (*Recomendado*, *Bajos*, *Medios*, *Alto* o *Personalizado*), escala de resolución (`50%` a `200%`), modo pantalla ancha sin estirar los coches, campo de visión ajustable, brillo nocturno, suavizado de bordes y opción **GLES 2.0** para mayor compatibilidad.
* **Mejor fluidez:** límite estable de `30` o `60 FPS`, sincronización vertical (VSync) y medidor de rendimiento opcional en pantalla.
* **Controles táctiles `Velocity` y mandos:** 14 iconos propios estilo MC2, editor para mover y cambiar tamaño de cada botón, plantillas (`Velocity`, `Xbox`, `PlayStation`, `Switch`), stick o flechas, y compatibilidad con mandos Bluetooth/USB con remapeo.
* **Menú rápido en partida:** cambia ajustes al vuelo, abre el teclado virtual, revisa mejoras visuales/de física (`MC2HOOK`) y usa trucos o desbloqueos sin dañar tu partida guardada.
* **Mods y respaldo sencillo:** carpeta `mods/` con botón para reescanear y opción de copia de seguridad original antes de probar cambios.
* **Launcher claro y completo:** 5 pestañas, 4 temas visuales (*L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, *Mono*), español e inglés, descripciones en cada ajuste, música del menú y aviso de actualizaciones integrado.

---

## Novedades en `v0.9.3`

* **Corrección de pantalla negra en teléfonos con gráficos Mali** (como Helio G85 / Mali-G52) y reparación del selector **GLES 2.0**.
* **FPS más estables** al limitar a `30` o `60 FPS`, junto con un perfil **Bajos** optimizado para gamas de entrada.
* **Idiomas de derecha a izquierda (como árabe):** los menús y botones ya no aparecen invertidos.
* **Descripciones en las opciones** del launcher y nueva ventana **Qué hay de nuevo**.

El historial completo de versiones anteriores está en **[CHANGELOG.md](CHANGELOG.md)**.

---

## Requisitos

* Android **8.0** o superior (**64 bits**).
* Gráficos compatibles con **OpenGL ES 2.0 / 3.0**.
* Unos **1.5 GB** libres para los archivos del juego.

---

## Instalación rápida

1. Descarga e instala el **APK** desde **[Releases](../../releases/latest)**.
2. Descarga los datos del juego: **[Midnight Club II (Datos del juego)](https://1drv.ms/u/c/096fdc474672e2fd/IQDmJIvbFwmLSrw-XqS5-O2YAVZprXXCJn5VrMr5BR761F0?e=OniMUs)** *(el APK no incluye los archivos del juego)*.
3. Descomprime la carpeta exactamente en `/sdcard/Midnight Club II/` (sin carpetas duplicadas como `Midnight Club II/Midnight Club II/`).
4. Abre **PMC2Android**, pulsa **Seleccionar carpeta del juego**, elige `Midnight Club II` y cuando aparezca **LISTO**, pulsa **JUGAR**.

Para instrucciones paso a paso, configuración recomendada por teléfono, uso de controles, trucos, mods y solución de problemas, revisa la **[Guía de Usuario](GUIA_USUARIO.md)**.

---

## Documentación

* **[Guía de Usuario (`GUIA_USUARIO.md`)](GUIA_USUARIO.md)** — Instalación, ajustes recomendados, controles, trucos, mods y ayuda.
* **[Historial de cambios (`CHANGELOG.md`)](CHANGELOG.md)** — Todo lo que se ha añadido y corregido desde las primeras versiones.
* **[Guía técnica (`DEVELOPMENT.md`)](DEVELOPMENT.md)** — Información para compilar el proyecto desde cero.
