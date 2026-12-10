# Filtros del grafo global

## Ruta

Delegated direct. El grafo actual no transporta adjuntos, etiquetas ni enlaces sin resolver, así que los filtros requieren coordinar el contrato Rust, el modelo Kotlin y la vista Compose. La revisión de QA ayuda a definir pruebas de escritorio reproducibles; no se requieren artefactos SDD duraderos.

## Objetivo

Implementar filtros funcionales en el grafo de todo el vault: adjuntos, etiquetas, nodos huérfanos, enlaces sin resolver y búsqueda por ruta, título o etiqueta. Al filtrar, el grafo muestra solo los nodos permitidos y las relaciones cuyos dos extremos siguen visibles.

## Tareas

- Extender el payload del motor para incluir los tipos de nodo y metadatos necesarios; conservar relaciones resolubles y representar referencias sin resolver sin reutilizar código de Obsidian.
- Añadir al modelo de grafo una transformación pura para combinar filtros, mantener nodos recuperables al cambiar opciones y excluir relaciones con extremos ocultos.
- Exponer controles accesibles para los cuatro filtros y la búsqueda en la vista global; mostrar el resultado vacío y permitir restaurar el grafo al limpiar los filtros.
- Usar TDD para el contrato del motor, las combinaciones del modelo y el estado observable de los controles.
- Ejecutar pruebas Kotlin y Rust; iniciar el escritorio con Compose Hot Reload y validar con un vault desechable la activación, combinación, limpieza y restauración de filtros mediante la UI.

## Fuera de alcance

- Filtros del grafo local: profundidad BFS y direcciones de entrada/salida.
- Timelapse, grupos de color y gramática avanzada de búsqueda (`line:` o expresiones regulares).
- Persistir las opciones entre sesiones.

## Criterios de aceptación

- Los nodos de adjunto, etiqueta y enlace sin resolver se incluyen u ocultan según su opción; los nodos huérfanos siguen su opción correspondiente.
- La búsqueda ignora mayúsculas y encuentra por ruta, título o etiqueta.
- Ninguna relación visible tiene un extremo oculto; combinar filtros produce el resultado de todas las reglas activas y limpiar filtros permite recuperar los nodos originales.
- Las pruebas cubren cada regla, combinaciones, grafo vacío y enlaces a nodos ocultos.
- Un recorrido manual en el escritorio confirma que controles y resultados cambian como se espera, que limpiar restaura el grafo y que el vault de prueba no modifica datos del usuario.

## Evidencia y progreso

- Inventario: `.agents/rpi/plan/tasks/` existe y `plan/tasks/` no contiene archivos; no se requiere migración.
- Evidencia de referencia: `docs/obsidian-techniques.md` documenta los filtros observados; `engine/src/lib.rs` y `WholeVaultEngine.kt` ahora transportan los nodos y metadatos necesarios.
- Pruebas Rust: `cargo test --locked --manifest-path engine/Cargo.toml` — terminó con código 0; todas las pruebas pasaron.
- Pruebas Kotlin/JVM: `./kotlin test -p jvm -m graphModel -m graphCanvas -m sharedLogic -m sharedUI -m desktopApp` — 339/339 pasaron en la ejecución completa final. Una ejecución anterior tuvo un timeout en la prueba de cierre durante el layout; la ejecución aislada y la completa posterior pasaron.
- Formato y diff: `cargo fmt --manifest-path engine/Cargo.toml -- --check` y `git diff --check` finalizaron con código 0.
- Prueba manual: Compose Hot Reload conectó sin errores; `#backend` con etiquetas ocultas mostró 1 nodo/0 relaciones, al incluir etiquetas mostró 2/1 y `Clear filters` restauró 6/6. No se adjunta captura porque expone nombres y etiquetas del vault.
- Estado: Ready.
- Nota de coordinación: no hay herramienta Engram disponible en esta sesión; este archivo conserva la evidencia RPI.