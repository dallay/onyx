# Búsqueda global de Obsidian

**Ruta:** Direct inline por cortes verificables; ejecución inline aprobada.
**Estado:** Working — RPI-001 y RPI-002 implementados; prueba de escritorio y comparación `file:` aprobadas; QA móvil y comparación de otros operadores pendientes.
**Diseño:** `tmp/plans/2026-12-16-global-search-design.md`.
**Plan:** `tmp/plans/2026-12-16-global-search-implementation.md`.
**Memoria Engram:** No disponible en esta sesión; este archivo es el registro local.

## Alcance

- **RPI-001 — Búsqueda de notas:** comando Rust `global-search`, operadores literales `file:`, `path:`, `content:`, `tag:` y `line:` combinados con AND, fragmentos numerados y estado/UI en Compose e iOS. Mantener intactos `search` y `QuickSwitcher`.
- **RPI-002 — Adjuntos:** incluir resultados por nombre/ruta y abrirlos con el handler nativo en desktop, Android e iOS; rechazar rutas fuera del vault.

## Criterios de aceptación

- Consultas entrecomilladas, filtros AND, tags de frontmatter e inline, líneas y fragmentos producen resultados deterministas.
- Escritorio, Android e iOS muestran resultados globales; las respuestas obsoletas no reemplazan la consulta actual.
- `QuickSwitcher` conserva su búsqueda literal y su navegación existente.
- Los adjuntos pueden abrirse de forma segura desde los resultados y no se concede acceso de escritura al handler Android.
- Las pruebas de cada comportamiento siguen RED → GREEN → REFACTOR; la paridad exacta con Obsidian 1.15.1 solo se declara si se compara en ejecución.

## Evidencia y progreso

- Rutas RPI verificadas antes de crear este archivo: `.agents/rpi/plan/tasks/` existe; `plan/tasks/` no existe.
- Conservados sin stage/commit los cambios locales preexistentes.
- RPI-001 y RPI-002: todas las suites `cargo test --locked --manifest-path engine/Cargo.toml` pasaron; `cargo fmt --manifest-path engine/Cargo.toml -- --check`, `cargo clippy --locked --manifest-path engine/Cargo.toml --all-targets` y `git diff --check` pasaron. `global_search` pasó 9/9; `sharedLogic` 220/220; `sharedUI` 425/425 JVM y 4/4 Android; `desktopApp` 21/21; XCTest 55/55; `./kotlin build -m androidApp` pasó.
- `AndroidAttachmentOpenTest` pasó 1/1 y `AndroidAttachmentPathJvmTest` pasó 1/1; las pruebas cubren URI de solo lectura y contención en `filesDir/vault`/`filesDir/selected-vaults`. `bash tools/build-engine.sh` reconstruyó el binario desktop, 3 símbolos JNI Android y ABI C iOS.
- Las capturas de escritorio y teléfono muestran notas, adjuntos, ruta y fragmentos. El runtime Compose encontró `Attachments/sample-image.png` con `file:sample-image`; al tocarlo, Preview abrió `sample-image.png`. Android importó por SAF la bóveda temporal con dos notas; `file:sample-image` y `tag:saas` devolvieron los resultados esperados, y al tocar el adjunto Google Photos mostró el PNG (captura estable: `tmp/onyx-android-parity-attachment-settled.png`). Obsidian 1.15.1 devuelve el mismo adjunto con `file:sample-image`. El servidor Rust de Onyx devuelve una nota para `tag:saas`, una nota (`Projects/Release-Plan.md`, línea 11) para `path:Projects line:"Line two"`, dos notas para `staged release notes` y cero para `deployment blockers`. Obsidian muestra cero para `deployment blockers`, lo que confirma AND en este caso. Las capturas de Obsidian muestran `Projects/Release-Plan.md` para path+line y `Release-Plan`/`Weekly Review` para texto literal; Obsidian indica dos resultados para path+line y diez para texto literal, frente a una y dos notas en Onyx. La captura de Obsidian `tag:saas` solo muestra la sugerencia `#saas`, no un resultado ejecutado. La ayuda de Obsidian enumera `path:`, `file:`, `tag:`, `line:`, `section:` y propiedades; no enumera `content:`. Evidencia: `tmp/obsidian-parity-evidence-20261216/obsidian-search-pane.png`, `obsidian-file-search.png` y las capturas del usuario del 16–17 de diciembre. El simulador iPhone 18 Pro abre Onyx, pero solo muestra un vault antiguo como `Missing`; Quick Look aún no se probó. Preparé `tmp/obsidian-parity-ios-fixture.zip` con dos notas y un PNG (SHA-256 `5de78307786467cdc90d04ef3629bc4fef83c17a37d7c2c92d51bb63efc231f6`) para importarlo por Files. No se declara paridad exacta. `cargo clippy` pasó con advertencias de estilo preexistentes y no relacionadas con este cambio.

## Próximo paso

Ejecutar `tag:saas` en Obsidian seleccionando la sugerencia `#saas`; revisar los conteos de coincidencias y fragmentos para `path:Projects line:"Line two"` y `staged release notes`. La consulta `deployment blockers` confirmó AND en ambos productos. Tratar `content:` como extensión de Onyx, no como operador nativo demostrado. En iOS, añadir `tmp/obsidian-parity-ios-fixture.zip` a Files, descomprimirlo, elegir la carpeta en Onyx y probar Quick Look. Android SAF y apertura por FileProvider están validados.