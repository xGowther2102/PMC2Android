package com.pmc2android.xgowther2102;

import java.util.ArrayList;
import java.util.List;

/**
 * Glosario técnico bilingüe filtrable adaptado a PMC2Android.
 */
final class GraphicsGlossary {
    static final String CAT_ALL = "ALL";
    static final String CAT_GFX = "GFX";
    static final String CAT_PERF = "PERF";
    static final String CAT_HOOK = "MC2HOOK";
    static final String CAT_AUDIO = "AUDIO";
    static final String CAT_SYS = "SYS";

    static final class Term {
        final String cat;
        final String titleEs;
        final String titleEn;
        final String descEs;
        final String descEn;

        Term(String cat, String titleEs, String titleEn, String descEs, String descEn) {
            this.cat = cat;
            this.titleEs = titleEs;
            this.titleEn = titleEn;
            this.descEs = descEs;
            this.descEn = descEn;
        }
    }

    private static final Term[] TERMS = {
        new Term(CAT_GFX, "OpenGL ES 3.0 / 2.0", "OpenGL ES 3.0 / 2.0",
            "Backend de render que traduce llamadas D3D9 de PC a GPU móvil. GLES 3.0 habilita MSAA, bloom, FXAA, anisotrópico y transformación de vértices en GPU.",
            "Rendering backend translating PC D3D9 calls to mobile GPU. GLES 3.0 enables MSAA, bloom, FXAA, anisotropic filtering and GPU vertex transform."),
        new Term(CAT_GFX, "Escala de resolución", "Resolution Scale",
            "Porcentaje del render interno (50%–200%). Arriba de 100% aplica supersampling para bordes más nítidos a mayor coste de GPU.",
            "Internal render percentage (50%–200%). Above 100% enables supersampling for sharper edges at higher GPU cost."),
        new Term(CAT_GFX, "MSAA (2× / 4×)", "MSAA (2× / 4×)",
            "Multisample Anti-Aliasing en FBO offscreen. Suaviza aristas geométricas en coches y edificios; requiere GPUs potentes.",
            "Offscreen FBO multisample anti-aliasing. Smooths geometry edges on cars and buildings; best on higher-end GPUs."),
        new Term(CAT_GFX, "FXAA", "FXAA",
            "Anti-aliasing rápido en post-proceso con muy bajo impacto en FPS. Recomendado si MSAA está apagado.",
            "Fast post-process anti-aliasing with minimal FPS overhead. Recommended when MSAA is off."),
        new Term(CAT_GFX, "Bloom y Fuerza", "Bloom & Strength",
            "Resplandor selectivo sobre faros, neones y reflejos nocturnos. La fuerza controla el halo (10%–100%).",
            "Selective glow around headlights, neon signs and night reflections. Strength tunes halo intensity (10%–100%)."),
        new Term(CAT_GFX, "Filtrado anisotrópico", "Anisotropic Filtering",
            "Mejora la nitidez del asfalto, líneas y letreros vistos en ángulo oblicuo durante carreras rápidas.",
            "Improves sharpness of roads, lane markings and signs viewed at steep angles during high-speed racing."),
        new Term(CAT_GFX, "Mipmaps", "Mipmaps",
            "Niveles pre-filtrados de texturas para eliminar parpadeo (aliasing) en superficies lejanas.",
            "Pre-filtered texture levels that eliminate shimmering on distant road and building surfaces."),
        new Term(CAT_GFX, "Nitidez nocturna / Dither", "Night Enhance / Dither",
            "Ajusta contraste/gamma en escenas oscuras y reduce bandas de color en degradados del cielo nocturno.",
            "Enhances contrast/gamma in dark scenes and reduces color banding across night sky gradients."),
        new Term(CAT_PERF, "HW Vertex Transform", "HW Vertex Transform",
            "Descarga la transformación de vértices estáticos de la CPU a los shaders de la GPU (solo GLES 3.0).",
            "Offloads static vertex transformation from CPU to GPU shaders (GLES 3.0 only)."),
        new Term(CAT_PERF, "Límite FPS y VSync", "FPS Cap & VSync",
            "Fija el techo de cuadros (30/60/90/120 o libre) y sincroniza con el panel para evitar tearing y reducir calor.",
            "Sets frame ceiling (30/60/90/120 or unlocked) and syncs to display refresh to prevent tearing and heat."),
        new Term(CAT_PERF, "ADPF y afinidad Big/Prime", "ADPF & Big/Prime Pinning",
            "Alinea los hilos críticos (`pc-game`, `gl-render`) en núcleos rápidos e informa la carga al gobernador térmico.",
            "Pins critical threads (`pc-game`, `gl-render`) to fast cores and reports frame workload to the thermal governor."),
        new Term(CAT_HOOK, "MC2HOOK (ARM64 nativo)", "MC2HOOK (Native ARM64)",
            "Parches integrados inspirados en mc2hook: reflejos HD, mayor distancia de dibujado, OpenSpy, burnout a 60 FPS y reversa manual.",
            "Built-in patches inspired by mc2hook: HD reflections, extended draw distance, OpenSpy, 60 FPS burnout fix and manual reverse."),
        new Term(CAT_HOOK, "OpenSpy", "OpenSpy",
            "Redirige los servidores multijugador originales (GameSpy caído) hacia infraestructura comunitaria OpenSpy.",
            "Redirects original multiplayer queries (defunct GameSpy) to community OpenSpy servers."),
        new Term(CAT_AUDIO, "DirectMusic DLS2", "DirectMusic DLS2",
            "Sintetizador por software integrado que interpreta `.sgt` + `.dls` con atenuación `wsmp`, curvas `curl`, envolventes `art2` y filtro LP.",
            "Built-in software synth playing `.sgt` + `.dls` with `wsmp` attenuation, `curl` curves, `art2` envelopes and LP filter."),
        new Term(CAT_AUDIO, "AAudio (Low Latency)", "AAudio (Low Latency)",
            "API de audio nativa con recuperación automática ante desconexión de audífonos y gestión de foco de audio.",
            "Native audio API with automatic disconnect recovery and Android audio focus handling."),
        new Term(CAT_SYS, "SAF (Carpeta del juego)", "SAF (Game Folder)",
            "Acceso seguro mediante Storage Access Framework sin exigir permisos heredados de almacenamiento total.",
            "Scoped storage access via Storage Access Framework without legacy all-files permissions."),
        new Term(CAT_SYS, "Mods .ZIP (Overlay)", "Mods .ZIP (Overlay)",
            "Los mods se montan por prioridad sobre el juego original sin sobrescribir `assets_p.dat` ni `streams_pc.dat`.",
            "Mods layer by priority over original game files without overwriting `assets_p.dat` or `streams_pc.dat`."),
        new Term(CAT_SYS, "ProcessPrefs (`:game`)", "ProcessPrefs (`:game`)",
            "Persistencia atómica con bloqueo de archivo para evitar desincronización entre el launcher y el proceso aislado del juego.",
            "Atomic file-locked persistence keeping settings consistent between the launcher and isolated `:game` process.")
    };

    private GraphicsGlossary() {}

    static List<Term> filter(String cat) {
        List<Term> out = new ArrayList<>();
        String c = (cat == null || cat.isEmpty()) ? CAT_ALL : cat;
        for (Term t : TERMS) {
            if (CAT_ALL.equals(c) || t.cat.equals(c)) out.add(t);
        }
        return out;
    }

    static String[] categories() {
        return new String[]{ CAT_ALL, CAT_GFX, CAT_PERF, CAT_HOOK, CAT_AUDIO, CAT_SYS };
    }

    static String categoryLabel(String cat, boolean es) {
        switch (cat) {
            case CAT_GFX: return es ? "GRÁFICOS" : "GRAPHICS";
            case CAT_PERF: return es ? "RENDIM." : "PERF";
            case CAT_HOOK: return "MC2HOOK";
            case CAT_AUDIO: return "AUDIO";
            case CAT_SYS: return es ? "SISTEMA" : "SYSTEM";
            default: return es ? "TODOS" : "ALL";
        }
    }
}
