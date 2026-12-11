# Brechas restantes de grafos

## Ruta

Delegated direct. El plan `graph-filters.md` ya cubre y valida los filtros globales básicos; este trabajo implementa las brechas restantes en el motor Rust, los modelos Kotlin, el estado desktop y la UI Compose. No se requieren artefactos SDD duraderos.

## Objetivo

Completar los comportamientos de grafo local y global registrados en `docs/obsidian-techniques.md`, manteniendo el payload compacto y sin escribir preferencias dentro de los vaults.

## Tareas

- Añadir TDD para un BFS local con profundidad 1–5 (predeterminada 1), toggles independientes de enlaces salientes y entrantes (ambos activados por defecto), y enlaces entre nodos ya incluidos (desactivados por defecto). Los nodos de etiqueta no expanden el recorrido; la profundidad determina el peso visual del nodo.
- Ampliar el zoom global a `[1/128, 8]`; compensar el radio de nodo con `sqrt(scale)` y conservar trazos de aristas constantes, hit testing correcto y el comportamiento actual del grafo local.
- Añadir al filtro global búsquedas `path:`, `tag:`, `line:` y regex, y grupos de color con precedencia por primer grupo coincidente. Evaluar el contenido en el motor y devolver coincidencias compactas, sin enviar los cuerpos Markdown al modelo del grafo.
- Añadir timelapse determinista: ordenar notas por `min(ctime, mtime)` disponible, revelar nodos progresivamente con el ritmo observado `clamp(0.5 * sqrt(numLinks), 5, 100)` nodos por segundo y mantener visibles solo aristas cuyos extremos ya aparecieron.
- Persistir las opciones del grafo local y global por vault en el almacenamiento de aplicación, fuera del vault; incluir filtros y grupos de color, pero no el estado temporal de reproducción.
- Usar TDD para contratos Rust, proyecciones de `graphModel`, límites de zoom, estado/persistencia y casos inválidos. Integrar controles accesibles en `NoteGraphPane` y `WholeVaultGraphPane` y validarlos con Compose Hot Reload conectado.

## Fuera de alcance

- El tipo fecha del panel de propiedades, que es una brecha independiente del grafo.
- Rehacer los filtros básicos globales ya implementados y verificados en `graph-filters.md`.
- Afirmar paridad o rendimiento de Obsidian en runtime; la referencia disponible es lectura estática parcial del bundle.

## Criterios de aceptación

- El grafo local respeta profundidad, dirección y enlaces entre nodos incluidos; ciclos y relaciones duplicadas no duplican nodos ni aristas.
- El zoom global alcanza ambos límites especificados; el tamaño del nodo sigue la compensación de raíz cuadrada y las aristas conservan su grosor visual.
- Búsquedas por ruta, etiqueta, línea y regex combinan con los filtros de tipos existentes; una consulta inválida no rompe ni borra la imagen válida anterior.
- Los grupos de color asignan el primer color coincidente y permiten filtrar grupos; ninguna arista visible apunta a un nodo excluido.
- El timelapse es reproducible, se puede iniciar, pausar, reiniciar y completar; nodos sin fecha tienen un orden estable y nunca desaparecen de forma permanente.
- Las preferencias sobreviven al cierre y reapertura de la aplicación, se aíslan por vault y no crean ni modifican archivos dentro del vault.
- Las pruebas Kotlin y Rust pasan; con Hot Reload conectado, una prueba manual de escritorio valida los controles y la restauración de preferencias.

## Evidencia y progreso

- Inventario: `.agents/rpi/plan/tasks/` existe; `plan/tasks/` no contiene archivos. Se conserva `graph-filters.md` sin cambios.
- Referencia de comportamiento: `docs/obsidian-techniques.md` describe profundidad/direcciones locales, rango de zoom, consultas, grupos de color y progresión del timelapse.
- Auditoría inicial: BFS requería datos de más de un salto; `graph-all` no publicaba timestamps; `OnyxDesktopState` mantenía filtros solo en memoria; el motor ya conserva los cuerpos de notas.
- Ruta de pruebas prevista: `cargo test --locked --manifest-path engine/Cargo.toml` y `./kotlin test -p jvm -m graphModel -m graphCanvas -m sharedUI -m desktopApp`.
- BFS local implementado hasta motor, protocolo, modelo y estado; TDD RED/GREEN reportado. Validación independiente: Rust `local_graph` 4/4, `EngineClientTest` 23/23, `LocalNoteGraphTest` 20/20 y `OnyxDesktopStateJvmTest` 96/96.
- El motor/protocolo de consultas avanzadas y timestamps está implementado; validación independiente: Rust `cargo test --locked --manifest-path engine/Cargo.toml` 190/190, `GraphQueryProtocolTest` 1/1, `WholeVaultEngineTest` 3/3, `cargo fmt --check` y `git diff --check`.
- `graphModel` contiene grupos de color, precedencia, filtros y cálculo determinista del timelapse; `GraphPreferencesStore` y `OnyxDesktopState` integran consultas, reproducción cancelable y persistencia por vault fuera del vault.
- Validación final: `sharedLogic` 169/169; lote Kotlin `sharedLogic`, `graphModel`, `graphCanvas` y `sharedUI` exit 0; `./kotlin build -m sharedUI -p android` exitoso; Rust 190 pruebas pasaron.
- El zoom global conserva el rango `1/128..8` y ahora compensa el radio con `sqrt(zoom)`; las aristas mantienen su escala y las áreas de clic siguen el radio visible.
- Los controles Compose locales exponen profundidad, salientes, backlinks y enlaces internos. Los puntos locales reflejan el peso BFS con un tamaño visible entre `0.65×` y `1×`.
- Los controles globales exponen búsqueda avanzada (`path:`, `tag:`, `line:`, regex y `line:/regex/`), creación/visibilidad/eliminación de grupos con colores elegibles y reproducción/pausa/reinicio del timelapse con progreso.
- Validación de esta implementación: `graphModel` 95/95, `graphCanvas` 4/4 y `sharedUI` 358/358; `./kotlin build -m desktopApp -p jvm` y `git diff --check` pasaron.
- Compose Hot Reload permaneció conectado (`connected: true`, estado `ok`, 0 recargas fallidas); la recarga recompiló correctamente. La captura muestra el vault descartable `profile-tailors` con seis notas, pero el árbol semántico sigue mostrando el lanzador y no permite interactuar con los controles del grafo.
- `engine/target/release/onyx` se reconstruyó y se usó para abrir el vault de ejemplo, no el vault personal.
- Estado: Needs your decision.
- Nota de coordinación: no hay herramienta Engram disponible en esta sesión; este archivo conserva el plan RPI.