# Tareas: Finalización de paridad local con Obsidian

**Ruta:** Direct inline
**Estado:** Working
**Alcance aprobado:** brechas de `odd/tasks/obsidian-parity.md` y límites pendientes de embeds/móvil

## Objetivo

Cerrar las brechas de capacidades locales de Obsidian ya enumeradas para Onyx, validando cada una contra el código actual antes de implementarla. Mantener el vault Markdown como almacenamiento canónico y preservar la regla que ignora `odd/`.

## Criterios de aceptación

- Completar Daily Notes, Slash Commands, Editor Status, Starred, Markdown Importer, ZK Prefixer, Random Note, Outline, Word Count, Slides, Audio Recorder, Workspaces y Global Search, en las plataformas compatibles con cada capacidad.
- Cerrar los límites identificados: referencias a bloques en embeds; reproducción integrada de audio/vídeo; carga de imágenes remotas con límites y manejo seguro de errores; render de embeds existente en iOS; selección de carpetas/vaults en Android e iOS.
- Mantener compatibilidad con los flujos existentes de edición, Templates, snapshots y cambio de vault.
- Añadir pruebas de comportamiento antes de cada cambio de lógica (RED→GREEN→REFACTOR); no debilitar ni omitir pruebas existentes.
- Conservar sin alteración los cambios locales preexistentes y mantener `odd/` ignorado por `.gitignore`.

## Tareas

### Estado actual

| Capacidad | Estado | Evidencia / nota |
|---|---|---|
| Word Count | Completada en Compose e iOS | Helper y etiqueta viva; pruebas JVM focalizadas, build Android, build iOS y XCTest aprobados. |
| Random Note | Completada en Compose e iOS | Selector inyectable y acción accesible; pruebas del módulo sharedUI y XCTest aprobados. El RED se reconstruyó temporalmente con stubs después de la implementación, no antes; desviación TDD registrada. |
| Editor Status | Completada en Compose e iOS | Muestra línea/columna desde el extremo activo; seis pruebas JVM y seis XCTest aprobados. Para XCTest se usa `CODE_SIGNING_ALLOWED=NO` por falta de equipo de desarrollo. |
| Daily Notes | Completada | Configuración por vault, formato configurable con segmentos anidados, plantilla opcional y operación abrir-o-crear sin sobrescribir; pruebas Rust/JVM/XCTest ejecutadas. Algunas pruebas específicas no siguieron RED antes de la primera escritura; la desviación TDD queda registrada. |
| Global Search | Implementada; comparación parcial y QA iOS pendiente | Comando Rust `global-search` separado de `search`, operadores `file:`, `path:`, `content:`, `tag:` y `line:`, AND, fragmentos y resultados de adjuntos. Compose/Android e iOS presentan resultados; Android usa FileProvider de solo lectura e iOS Quick Look con rutas dentro del vault. Rust, `sharedLogic` 220/220, `sharedUI` 425 JVM + 4 Android, desktopApp 21/21, XCTest 55/55, builds y Clippy pasaron (Clippy con advertencias de estilo previas). Onyx escritorio/Android abre `Attachments/sample-image.png`; Obsidian 1.15.1 devuelve ese archivo con `file:sample-image`. Android `tag:saas` devuelve `Projects/Release-Plan.md`. En ambas apps, `staged release notes` muestra `Release Plan` y `Weekly Review`, aunque Obsidian indica 10 resultados y Onyx devuelve 2 notas; para `path:Projects line:"Line two"` ambos muestran `Projects/Release-Plan.md`, pero el contador difiere (Obsidian 2, Onyx 1). `deployment blockers` devuelve cero en ambos y confirma AND. `tag:saas` de Obsidian solo se vio como sugerencia, no como resultado. La ayuda nativa enumera `path:`, `file:`, `tag:`, `line:`, `section:` y propiedades, no `content:`. Falta la prueba de Quick Look iOS y no se declara paridad exacta. |
| Starred | Completada | `.onyx/starred.json` por vault; actualiza rutas en renombrado/movimiento y elimina referencias al pasar a Trash. Rust 211/211, Kotlin/JVM 394/394, `tools/build-engine.sh`, builds desktop/Android y XCTest 28/28 pasaron; `cargo fmt --check` pasó y Clippy terminó con advertencias de estilo no fatales. |
| Slash Commands | Completada en Compose e iOS | Token por `/`, búsqueda difusa, selección por teclado/menú, ejecución de formatos y guardado; Kotlin/JVM 409/409 y XCTest 38/38 pasaron. |
| Outline | Completada en Compose e iOS | ATX/Setext con líneas de origen, navegación y reordenamiento de secciones persistido; Kotlin/JVM 409/409 y XCTest 38/38 pasaron. |
| Markdown Importer | Completada en desktop | Importa `.md`, carpetas recursivas y `.zip`, conserva bytes y no transforma contenido; cualquier colisión aborta el lote sin escrituras parciales. Rust incluye 4 tests focalizados; Kotlin/JVM 409/409, builds desktop/Android y XCTest 38/38 pasaron. |
| ZK Prefixer | Completada en Compose e iOS | Formato configurable, template opcional, un timestamp por nota y sufijo de nombre atómico en Rust; tests Rust/JVM/XCTest, builds y árbol semántico Hot Reload pasaron. |
| Slides | Completada en Compose e iOS | Parser divide en `---`, excluye fences; navegación sólo lectura con botones/teclado en Compose y botones en iOS. Kotlin/JVM 409/409 y XCTest 38/38; árbol semántico confirma el deck. |
| Workspaces | Completada en desktop/Android/iOS | Snapshot seguro `.onyx/workspace.json` de tabs, selección, pane y filtros; iOS guarda/restaura su `NavigationStack`. Kotlin/JVM 409/409 y XCTest 38/38. |
| Audio Recorder | Implementada; micrófono real pendiente | WAV/PCM mono 44.1 kHz/16-bit en `Audio/`, link en el borrador y cleanup al cancelar en desktop/Android/iOS. Rust, Kotlin/JVM 409/409, XCTest 38/38 y builds pasan; no se probó captura/permiso en dispositivos reales. |
| Selección móvil de vaults | Implementada con copia privada; QA parcial | Android copió por SAF la bóveda de prueba a `filesDir/selected-vaults` y Onyx mostró sus dos notas; iOS copia Files a `Documents/Imported Vaults` y XCTest valida la operación, pero falta QA manual de Files. |
| Carga de imágenes remotas | Implementada bajo demanda | Compose e iOS cargan tras toque; solo HTTP(S), MIME image, máximo 5 MiB, timeout y downsampling. Kotlin/JVM 409/409 y XCTest 38/38. |
| Reproducción de audio/vídeo | Implementada e integrada; distribución pública bloqueada por auditoría de licencias | El AAR Android verificado exporta funciones DVDread; el commit upstream contemporáneo usa contribs `g` (GPLv3), pero Maven no registra el commit de build y el POM declara LGPL-2.1. iOS/macOS presentan símbolos/cadenas x264 sin procedencia estática reproducible. Esta sesión pasó `desktopApp` 19/19 e iOS XCTest 50/50, compiló e inició Android, y comparó avisos/licencias byte por byte en los tres paquetes. No se validó un AAB release. Las consultas técnicas a Android e iOS se enviaron el 2026-12-16 y esperan respuesta. Ver `obsidian-libvlc-playback.md`, `docs/media-playback-distribution.md` y `docs/videolan-provenance-request.md`. |

1. **Cerrar brechas del editor y navegación**
   - Slash Commands y Outline completadas con integración Compose/iOS y pruebas; Starred está completada como una tarea acoplada de motor, estado y UI; Daily Notes, Word Count, Random Note y Editor Status ya se completaron según la tabla de estado.
   - Reusar el estado/editor compartido cuando sea viable y añadir integración iOS donde el comportamiento corresponda.
   - Cubrir creación/apertura, activación por `/`, navegación de encabezados, conteos y persistencia de favoritos con pruebas focalizadas. **Completado:** Kotlin/JVM 409/409 y XCTest 38/38; el árbol semántico Hot Reload confirma los controles.

2. **Añadir utilidades de creación e importación**
   - Importer y ZK Prefixer completados según las decisiones: el Importer copia archivos sin sobrescribir en desktop; ZK Prefixer crea títulos únicos y expande una plantilla opcional en desktop/iOS.
   - Importer: cuatro tests Rust cubren bytes, rutas ZIP inseguras y conflictos atómicos; ZK Prefixer: tests Rust/JVM/XCTest cubren configuración, formato y colisiones. Hot Reload muestra los controles Import y ZK sin errores.

3. **Añadir Slides y Workspaces**
   - Slides y Workspaces completados para las superficies compatibles de Onyx: la presentación es de solo lectura; el workspace restaura tabs, selección, pane y filtros.
   - Pruebas Kotlin/JVM 409/409 y XCTest 38/38; árbol semántico de Hot Reload confirma el deck y navegación.

4. **Completar captura y render de embeds**
   - Audio Recorder implementado en desktop, Android e iOS con WAV/PCM, permisos, cleanup y link en el borrador. **Pendiente:** grabar en dispositivos reales y comprobar permiso denegado/dispositivo ocupado.
   - Los block IDs se extraen fuera de fences y se renderizan en Compose/iOS; imágenes locales/remotas también se muestran en iOS.
   - Imágenes remotas se cargan solo al tocar, con límite de 5 MiB, timeouts, MIME y downsampling. Suites JVM/XCTest y build Android/iOS pasaron.
   - Android tiene un reproductor integrado LibVLC y QA en emulador. Desktop macOS entrega frames mediante callbacks; el `.app` arm64 se regeneró y las pruebas de runtime pasaron. iOS integra VLCKit y pasó XCTest con audio/vídeo locales en simulador; falta validación en dispositivo físico. Los avisos y la licencia están dentro de los tres paquetes, pero la distribución pública sigue bloqueada por el inventario de dependencias y la procedencia de FFmpeg; ver `docs/media-playback-distribution.md`.
   - Captura con micrófonos reales y permiso denegado en cada host quedan pendientes.

5. **Habilitar selección móvil de vaults**
   - Android e iOS copian la carpeta elegida a almacenamiento privado y preservan el original; el engine recibe una ruta local real.
   - XCTest valida la copia iOS y las suites Android compilan. **Pendiente:** prueba manual SAF/iOS Files, cancelación, permisos y colisiones en dispositivos.

6. **Verificación integrada**
   - Validar cada capacidad nueva con pruebas RED→GREEN focalizadas antes de ampliar a las suites relevantes; registrar de forma explícita toda desviación de secuencia.
   - Ejecutar `cargo fmt --manifest-path engine/Cargo.toml -- --check`, pruebas Rust afectadas y `cargo clippy` cuando se modifique Rust.
   - Ejecutar pruebas Kotlin focalizadas y `./kotlin test --platform jvm`; construir Android/iOS cuando cambien esas integraciones.
   - Ejecutar XCTest si cambia Swift y validación Compose Hot Reload si cambia UI compartida.
   - Revisar `git diff --check`, confirmar que `odd/tasks/obsidian-parity.md` sigue ignorado y conservar todos los cambios previos sin stage ni commit.

7. **Global Search**
   - RPI-001 y RPI-002 implementadas: búsqueda global de notas/adjuntos, fragmentos, operadores esenciales y handlers nativos restringidos al vault. `QuickSwitcher` conserva su búsqueda literal.
   - Las suites Rust, Kotlin/JVM, Android, desktop e XCTest pasan; los renders offscreen confirman el contenido Compose en escritorio y teléfono.
   - El smoke de escritorio confirmó `file:sample-image` y los mismos archivos para `staged release notes` en ambos productos; los conteos de resultados difieren. `path:Projects line:"Line two"` mostró `Projects/Release-Plan.md` en ambos, pero los contadores no coinciden. `deployment blockers` devuelve cero en ambos y confirma AND. La consulta Obsidian `tag:saas` aún no se ejecutó (solo apareció `#saas` como sugerencia). La ayuda nativa documenta `path:`, `file:`, `tag:`, `line:`, `section:` y propiedades; `content:` no aparece como operador nativo. Android FileProvider e iOS Quick Look siguen pendientes en ejecución.

## Dependencias y orden

`1 → 2 y 3 → 4 y 5 → 6`. Mantener cada capacidad en cortes pequeños; no fusionar cambios independientes en una implementación sin pruebas propias.

## Evidencia requerida

- Para cada comportamiento nuevo o corregido: test que falle antes del cambio y pase después, con salida real del runner.
- Registro de estado por capacidad (completa, parcial o bloqueada) y archivos/pruebas que lo sustentan.
- Resultados reales de validación por plataforma y cualquier limitación del entorno.
- `git check-ignore -v odd/tasks/obsidian-parity.md` continúa confirmando la regla de ignore.