# Resultados globales, timelapse y preferencias

## Ruta

Delegated direct. El cambio integra resultados de `graph-query` con el cliente activo, estado temporal de reproducción y preferencias del grafo local/global. No hacen falta artefactos SDD duraderos; esta sesión no tiene una herramienta Engram disponible para duplicar el plan.

## Objetivo

Completar la integración de resultados avanzados del grafo global, añadir reproducción determinista y cancelable del timelapse, y restaurar/guardar opciones locales y globales por vault fuera del vault. Mantener intactas las posiciones calculadas durante el layout y no cambiar UI Compose ni archivos host.

## Tareas

- Añadir primero pruebas RED para consultas globales en lote, respuestas obsoletas, errores por consulta y preservación de la imagen ante fallo del query principal.
- Implementar estado y acciones de reproducción, pausa y reinicio; avanzar el playhead de forma determinista con un reloj coroutine cancelable y filtrar la imagen sin relayout.
- Añadir `GraphPreferences` y un `GraphPreferencesStore` por vault; derivar su ubicación de `PropertiesRecentVaultsStore`, usar rutas absolutas normalizadas y cubrir el proveedor in-memory.
- Persistir filtros, grupos y opciones BFS; excluir playhead y viewport; probar restauración, separación por vault y carga segura ante datos corruptos.
- Ejecutar pruebas Kotlin/JVM enfocadas RED → GREEN → REFACTOR y revisar el diff contra las rutas protegidas.

## Fuera de alcance

- Cambios Compose o ediciones de `NoteGraphPane.kt`, `WholeVaultGraphPane.kt`, `GraphCanvas.kt` o `GraphPainter.kt`.
- Cambios a `desktopApp/src/main.kt` o `androidApp/src/MainActivity.kt`.
- Cambios a `.agents/rpi/plan/tasks/graph-parity-gaps.md`.
- Persistir playhead o viewport.

## Evidencia y progreso

- Inventario: `.agents/rpi/plan/tasks/` existe y `plan/tasks/` no contiene archivos; no se requiere migración.
- El cliente activo ya ofrece `OnyxClient.graphQuery(List<String>)`; el transporte de `graph-all`/`layout` es temporal y se cierra al terminar.
- `graphModel` ya ofrece `WholeVaultQueryMatches`, grupos, conteo de revelado, índices visibles y filtrado por `visibleNoteIndices`.
- RED: `./kotlin test -p jvm -m sharedUI --include-test='com.dallay.onyx.WholeVaultStateTest.whole-vault timelapse pauses resets and completes without another layout'` falló antes de implementar el render inicial vacío; el mensaje indicó que la imagen vacía no apareció dentro del timeout.
- GREEN: `./kotlin test -p jvm -m sharedUI --include-classes com.dallay.onyx.WholeVaultStateTest --include-classes com.dallay.onyx.GraphPreferencesStoreTest --include-classes com.dallay.onyx.WholeVaultEngineTest` — 25/25 pruebas, con preservación ante consultas inválidas, reutilización de resultados, respuestas obsoletas, timelapse, restauración por vault y valores predeterminados ante almacenamiento corrupto.
- GREEN: `./kotlin test -p jvm -m graphModel --include-classes com.dallay.onyx.graphmodel.WholeVaultGraphTest` — 19/19 pruebas.
- GREEN: `./kotlin build -m sharedUI -p android` — compilación Android correcta.
- Revisión: `git diff --check` sin errores; no se modificaron las rutas Compose ni los entrypoints host enumerados.
- Archivos de implementación: `sharedUI/src/OnyxDesktopState.kt`, `sharedUI/src/GraphPreferences.kt`.
- Archivos de prueba: `sharedUI/test@jvm/WholeVaultStateTest.kt`, `sharedUI/test@jvm/GraphPreferencesStoreTest.kt`.
- Estado: Ready.