# Historial de cambios — PMC2Android

Registro de mejoras y correcciones de cada versión de PMC2Android.

---

## v0.9.4 — Corrección visual en Mali y modo GLES 2.0

* **Menús y primer plano en Mali:** corregido el fallo que dejaba visible solo el fondo oscuro en teléfonos como Helio G85 / Mali-G52.
* **Modo compatible `GLES 2.0`:** ahora usa la ruta clásica de dibujo y mezcla para evitar incompatibilidades en drivers móviles.
* **Pantalla completa al bajar escala:** al desactivar efectos post-proceso en `GLES 2.0`, la imagen ya no se encoge en un recuadro pequeño.
* **Reportes más claros:** el registro incluye el estado de los render targets y del arranque del menú.

---

## v0.9.3 — Compatibilidad Mali, FPS estables y mejor launcher

* **Pantalla negra en gráficos Mali (ej. Helio G85 / Mali-G52):** se corrigieron los fallos de imagen en pantallas negras con sonido y se reparó el selector **GLES 2.0** para que realmente active ese modo compatible.
* **FPS más estables:** mejora del ritmo de cuadros al limitar a `30` o `60 FPS` para evitar saltos bruscos, y perfil **Bajos** más ligero (escala `75%` y sin filtros pesados).
* **Idiomas de derecha a izquierda (como árabe):** los menús, botones y la barra superior ya no se voltean en espejo.
* **Descripciones en el launcher:** descripción corta en cada opción de *Ajustes* y *Mando*.
* **Qué hay de nuevo:** nueva ventana para leer las notas de versión y sección *Cambios / FAQ* renovada.
* **Reportes más completos:** el registro ahora incluye información de GPU y del inicio gráfico.

---

## v0.9.2 — Carga más rápida, nuevo launcher y trucos en vivo

* **Carga del menú casi 3 veces más rápida:** se evitaron lecturas repetidas al abrir el juego, reduciendo el tiempo de espera y el uso de memoria.
* **Launcher rediseñado:** 5 pestañas sin parpadeos, 4 temas visuales (*L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, *Mono*), música de menú del propio juego, pestaña *Info* ampliada, sin emojis y buscador de actualizaciones integrado.
* **Controles `Velocity` y pantalla ancha:** 14 iconos propios estilo MC2, editor visual para acomodar botones, guía de uso, remapeo de mando físico, pantalla ancha sin deformar coches, ajuste de campo de visión y barra de rendimiento más limpia.
* **Trucos y ayudas en vivo (`CHT`):** se añadieron los trucos clásicos del juego, desbloqueos por categoría sin estropear la campaña y extras como auto-reparación, super agarre, salto, boost frontal, freno total, ganar carrera, sin policía y congelar reloj o rivales.
* **Mods y verificador más completos:** revisión detallada de archivos del juego desde *Archivos*, mejor carga de mods sueltos y paquetes `.dat`/`.zip`, más exportación rápida de reportes en `.zip` desde *Info → Logs y Crash*.
* **Mayor compatibilidad con Android modernos:** mejor guardado de ajustes y compatibilidad con Android 15 o superior.

---

## v0.9.0 — Idioma Español e Inglés

* **Soporte bilingüe:** selector de idioma (*Automático*, *Español* e *Inglés*) con cambio instantáneo en todo el launcher, ajustes, mods, créditos y menú rápido.
* Textos más claros y créditos actualizados en ambos idiomas.

---

## v0.8.9 — Corrección de dirección automática

* Se corrigió un problema por el que el coche giraba solo al acelerar, usar nitro o dar reversa en algunos teléfonos.
* Se desactivó por defecto la simulación de ratón al tocar la pantalla (se puede volver a activar desde el menú rápido) para evitar toques accidentales.

---

## v0.8.x — Mejoras `MC2HOOK` y gestor de mods

* Integración de opciones avanzadas inspiradas en `mc2hook`: soporte para *OpenSpy*, reflejos más nítidos en carrocerías, mejor distancia de dibujado, ajuste de velocidad del juego, gravedad, reversa manual y correcciones para jugar a 60 FPS.
* Gestor visual de **Mods** con orden de prioridad, soporte para `.zip` y función de **Backup Original** para volver atrás fácilmente.

---

## v0.4.x – v0.7.x — Gráficos, audio, video y almacenamiento moderno

* Imagen completa con niebla nocturna, efectos de luz (*Bloom*), suavizado de bordes (*FXAA*) y detección automática del nivel de tu teléfono.
* Audio estéreo fluido, música desde los archivos del juego y reproducción de videos de introducción.
* Adaptación completa al selector de carpetas de Android moderno (sin necesitar root ni permisos antiguos).

---

## v0.2.0 – v0.3.0 — Primeras bases

* Primer arranque completo de Midnight Club II (PC) de forma nativa en Android, llegada al menú principal y primeros controles táctiles en pantalla.
