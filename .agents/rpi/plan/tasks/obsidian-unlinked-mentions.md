# Tareas: menciones no enlazadas en Onyx

**Ruta:** Direct inline
**Estado:** Ready
**Diseño aprobado:** `tmp/plans/2026-12-12-obsidian-unlinked-mentions-design.md`
**Plan:** `tmp/plans/2026-12-12-obsidian-unlinked-mentions.md`

## Objetivo

Mostrar, junto a los backlinks de la nota seleccionada, otras notas cuyo cuerpo menciona su título o un alias sin un `[[wikilink]]`, en desktop, Android e iOS.

## Progreso

- [x] `RPI-001` — motor Rust: comando `unlinked-mentions`, aliases escalares/lista, matching por frase y exclusiones de frontmatter, código y wikilinks.
  - RED→GREEN: `cargo test --locked --manifest-path engine/Cargo.toml --test serve unlinked_mentions` — 3 tests pasan.
  - Integración: `cargo test --locked --manifest-path engine/Cargo.toml --test serve` — 75 tests pasan.
  - Formato y whitespace: `rustfmt --edition 2024 --check engine/src/lib.rs engine/tests/serve.rs` y `git diff --check -- engine/src/lib.rs engine/tests/serve.rs` — pasan.
- [x] `RPI-002` — modelos, request y decodificación del protocolo en `sharedLogic`; `./kotlin test -m sharedLogic --platform jvm --include-classes '*EngineClientTest*'` — 27 tests pasan.
- [x] `RPI-003` — estado y UI Compose con lista básica, estados de carga/error/vacío y navegación al apunte fuente; `./kotlin test -m sharedUI --platform jvm --include-classes '*OnyxDesktopStateJvmTest*'` — 99 tests pasan; Compose Hot Reload recompiló sin errores.
- [x] `RPI-004` — adaptador Swift, estado independiente y sección SwiftUI con navegación al apunte fuente; `xcodebuild test -project iosApp/module.xcodeproj -scheme app -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69'` — 28 tests pasan.
- [x] `RPI-005` — validación integrada Rust/Kotlin/desktop/Android/iOS ejecutada; la evidencia semántica de Compose se acepta como suficiente para cerrar la verificación.
  - `bash tools/build-engine.sh` — correcto: regeneró `onyx` release, la biblioteca JNI Android y las bibliotecas estáticas iOS; verificó los símbolos JNI y el ABI C de iOS.
  - `./kotlin build -m desktopApp && ./kotlin build -m androidApp` — ambos builds correctos.
  - `cargo test --locked --manifest-path engine/Cargo.toml --test serve` — 75/75 tests pasan, incluidos los casos de menciones y protocolo.
  - `./kotlin test --platform jvm -m sharedLogic && ./kotlin test --platform jvm -m sharedUI` — ambas suites pasaron; 394 tests en total.
  - `xcodebuild test -project iosApp/module.xcodeproj -scheme app -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69'` — 28/28 tests pasan.
  - Compose Hot Reload reportó `connected: true`, `reloadState: ok` y ningún error de UI. El árbol semántico confirmó una nota con menciones y otra con `No unlinked mentions found.`; por decisión de la persona usuaria, esta evidencia se acepta aunque la captura mostrara una ventana ajena a Onyx. El test JVM `an unlinked mentions failure does not hide backlinks` pasó dentro de la suite completa.
- La suite global `cargo test --locked --manifest-path engine/Cargo.toml` mantiene dos fallos FFI ajenos a menciones: las expectativas JSON antiguas no incluyen `"starred":false`, presente en la respuesta actual. Pasaron 29/31 tests de la librería y los 75 tests de `serve`; no cambié esas expectativas ni la serialización.
- La suite Kotlin multiplataforma sigue sin validación por el error de nombres reportado en `sharedLogic/test/MarkdownTest.kt:341`; las suites JVM completas de `sharedLogic` y `sharedUI` sí pasan.

## Hallazgos de ingeniería inversa

- `plutil` confirma Obsidian 1.15.1. El bundle principal es `/Applications/Obsidian.app/Contents/Resources/obsidian.asar`, SHA-256 `42bf7f34782752f159d63c17ac6bac4ad01dd55709578f9879f76f8295abb2eb`.
- El análisis REA estático procesó `app.js`, `worker.js` y `package.json`; Evidence completo: `tmp/obsidian-asar-2026-12-12-evidence.json`, ID `ev_c23c313475f06d9b932b54fe7fe15278350d744ce872007adfb407c06cec15bc`.
- La cobertura es parcial: quedaron 31.606 desconocidos semánticos, 35 archivos inventariados fuera del alcance seleccionado y el análisis de aliases alcanzó su límite de 512 estados. La traza exacta de `unlinkedAliases` no encontró nodo y advierte que esto no prueba ausencia. No se ejecutó Obsidian; no hay evidencia runtime.
- `docs/obsidian-techniques.md` registra para la misma versión dos paneles, conteo, colapso, búsqueda, orden alfabético/por fecha e indexación incremental por aliases y cambios de archivos. La persona usuaria eligió deliberadamente el MVP de lista básica con escaneo directo; esos controles y la indexación incremental quedan fuera de esta entrega.

## Criterios de aceptación

- El motor Rust ofrece `unlinked-mentions`, busca el título y aliases YAML de texto o lista en los cuerpos ya cargados y devuelve una fila por nota fuente con el término coincidente.
- La búsqueda ignora mayúsculas, frontmatter, la nota objetivo, código cercado, `inline code` y todo el contenido de `[[wikilinks]]`; no cuenta frases incrustadas en otras palabras.
- `sharedLogic` conserva el contrato de backlinks y decodifica el nuevo resultado; las interfaces Compose y SwiftUI muestran y abren notas fuente.
- Un error de menciones no oculta la nota ni sus backlinks. La búsqueda no modifica archivos del vault ni crea un índice persistente.
- La UI muestra una lista básica; conteo, colapso, búsqueda, orden e indexación incremental quedan fuera del alcance aprobado.
- Cada cambio de comportamiento sigue RED→GREEN→REFACTOR con tests; el diff de esta función se mantiene en 400 líneas o menos, o se detiene para revisar el alcance.

## Tareas

1. `RPI-001` — añadir el test Rust del protocolo y ejecutar RED antes de implementar el matching y la respuesta.
2. `RPI-002` — añadir modelos y cliente `sharedLogic`; probar request y decodificación con `EngineClientTest`.
3. `RPI-003` — añadir estado y UI Compose; probar carga, error independiente y navegación. Antes de editar `OnyxScreen.kt`, iniciar desktop con Compose Hot Reload y esperar `connected: true`. **Completada:** los tests JVM y el árbol semántico de Hot Reload confirman error independiente, navegación, resultados y estado vacío; la captura visual no corresponde a la ventana Onyx.
4. `RPI-004` — añadir la adaptación `VaultEngine`, el estado de `OnyxModel`, la vista SwiftUI y pruebas XCTest.
5. `RPI-005` — ejecutar validación Rust, Kotlin/JVM, desktop, Android, iOS y Hot Reload; revisar el diff sin stagear ni commitear cambios. **Completada:** validación técnica registrada y evidencia semántica aceptada para cubrir la inspección de la interfaz.

## Dependencias

`Rust → sharedLogic → estado Compose → UI Compose → SwiftUI → verificación integrada`.

## Evidencia requerida

- Resultado RED y GREEN del test de protocolo Rust, con cobertura de exclusiones.
- Resultado RED y GREEN del test `EngineClientTest` y del test JVM de estado Compose; los 99 tests de `OnyxDesktopStateJvmTest` pasan.
- Resultado XCTest y builds de desktop, Android e iOS con el motor nativo reconstruido: completados el 2026-12-12; XCTest 28/28 y builds correctos.
- Hot Reload: el árbol semántico confirma resultados positivos y estado vacío; el test JVM cubre el error sin ocultar backlinks. La persona usuaria acepta esta evidencia como suficiente; la captura incongruente queda registrada como limitación no bloqueante.
- `git diff --check` pasó; `git status --short` confirmó que se preservaron los cambios locales, sin stage ni commit.

## Bloqueos y notas

- Compose Hot Reload está conectado y sin errores de UI. La captura más reciente muestra otra ventana, pero el árbol semántico confirma los estados de menciones y fue aceptado como evidencia suficiente; esta discrepancia no bloquea el cierre de `RPI-005`.
- El árbol de trabajo ya tenía cambios locales en los archivos necesarios. Deben conservarse; no ejecutar comandos para restablecer, stagear o commitear.
- El espejo a Engram en `rpi/obsidian-unlinked-mentions/tasks` está pendiente porque no hay herramientas Engram disponibles en esta sesión.