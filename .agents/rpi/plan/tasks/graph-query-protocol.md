# Búsqueda avanzada y timestamps del grafo global

**Ruta:** Delegated direct; implementación realizada por el subagente `senior-dev`.
**Estado:** Ready

## Objetivo

Implementar el comando `graph-query` y propagar timestamps opcionales de metadata del sistema de archivos en `graph-all`, sin cambiar Compose UI ni `OnyxDesktopState`.

## Criterios de aceptación

- `graph-query` recibe `queries: [String]` y devuelve un resultado por consulta, en el mismo orden. Cada resultado contiene `matches` con paths relativos estables y `error` nullable.
- Las búsquedas literales `path:`, `tag:`, `line:` y sin prefijo no distinguen mayúsculas; `/pattern/` y `line:/pattern/` usan regex lineal. Un regex inválido solo afecta su resultado.
- `graph-all` publica `createdAt` y `modifiedAt` opcionales en nodos de nota, como epoch millis cuando el filesystem los entrega. Ni `graph-all` ni `graph-query` publican Markdown.
- Kotlin expone resultados por path en el protocolo compartido y decodifica timestamps ausentes en payloads antiguos como `null`.
- No se modifican Compose UI ni `sharedUI/src/OnyxDesktopState.kt`.

## Tareas

- [x] **RPI-001 — Contratos RED:** añadir pruebas Rust para modos de búsqueda, orden del lote, regex inválido y payload `graph-all`; añadir pruebas Kotlin para la API de lote, timestamps y compatibilidad antigua; ejecutar y registrar fallos por comportamiento ausente.
- [x] **RPI-002 — Motor GREEN:** implementar `graph-query`, resultados aislados por consulta, regex lineal y timestamps de metadata; ejecutar las pruebas Rust.
- [x] **RPI-003 — Kotlin GREEN/REFACTOR:** añadir modelos y método compartidos, parsear timestamps en `WholeVaultEngine` y `VaultNote`, limpiar duplicación si hace falta; ejecutar las pruebas Kotlin afectadas.
- [x] **RPI-004 — Verificación:** ejecutar validación enfocada Rust/Kotlin, revisar diff para preservar cambios previos y registrar salida exacta.

## Evidencia

- RED Rust — `cargo test --manifest-path engine/Cargo.toml --test graph_query` (exit 101): 3 pruebas fallaron. Las dos consultas recibieron `unknown command "graph-query"`; `graph-all` devolvió `createdAt: None` frente al timestamp de metadata `Some(1796922874276)`.
- RED Kotlin — `./kotlin test --platform=jvm --include-module=sharedLogic --include-module=sharedUI --include-classes=com.dallay.onyx.engine.GraphQueryProtocolTest --include-classes=com.dallay.onyx.WholeVaultEngineTest` (exit 1): Kotlin informó 4 errores de compilación en `sharedLogic` y 7 en `sharedUI`, todos por los símbolos de API/modelo nuevos ausentes (`graphQuery`, `GraphQueryMatch`, `VaultNote.createdAt`, `VaultNote.modifiedAt`).
- RED de regresión — `cargo test --manifest-path engine/Cargo.toml --test graph_query graph_query_supports_each_filter_mode_and_returns_stable_relative_paths` (exit 101): consulta literal sin prefijo sobre `crosses west` produjo `[]` en vez de `project/Atlas.md`.
- GREEN Rust — `cargo test --manifest-path engine/Cargo.toml --test graph_query` (exit 0): `3 passed; 0 failed` (`graph_query_supports_each_filter_mode_and_returns_stable_relative_paths`, `invalid_regex_is_reported_for_only_its_query_in_a_batch`, `graph_all_includes_optional_filesystem_timestamps_without_note_text`).
- GREEN Rust — `cargo test --locked --manifest-path engine/Cargo.toml` (exit 0): `190 passed; 0 failed` en toda la suite del motor.
- GREEN Kotlin — `./kotlin test --platform=jvm --include-module=sharedLogic --include-classes=com.dallay.onyx.engine.GraphQueryProtocolTest` (exit 0): `1 tests successful; 0 tests failed`.
- GREEN Kotlin — `./kotlin test --platform=jvm --include-module=sharedUI --include-classes=com.dallay.onyx.WholeVaultEngineTest` (exit 0): `3 tests successful; 0 tests failed`.
- Formato — `cargo fmt --manifest-path engine/Cargo.toml -- --check` (exit 0).
- Revisión de alcance — las modificaciones previas en `engine/src/main.rs`, `engine/tests/local_graph.rs`, `graphModel`, `sharedUI/src/OnyxDesktopState.kt` y sus pruebas se conservaron; no se editaron como parte de esta tarea.

## Riesgos

- Las búsquedas literales no distinguen mayúsculas; los regex conservan el comportamiento sensible a mayúsculas por defecto de `regex`. `Regex::is_match` tiene cota de búsqueda `O(m·n)`; regex inválidos se aíslan en su resultado.
- Algunos sistemas de archivos no entregan creación o modificación; `graph-all` conserva esos valores como `null`.
- No se encontró una herramienta Engram disponible para guardar la decisión de ruta; queda documentada en este archivo RPI.

## Siguiente paso

Tarea verificada; no quedan pasos pendientes dentro del alcance solicitado.