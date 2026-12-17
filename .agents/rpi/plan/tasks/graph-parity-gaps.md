# Brechas restantes de grafos

## Ruta

Direct inline. El plan `graph-filters.md` ya cubre y valida los filtros globales básicos. Esta continuación usa la tarea RPI existente y el brief temporal aprobado; no requiere SDD. El alcance es el contrato tipado del grafo local, filtros independientes y paridad de BFS/filtros en escritorio, Android e iOS.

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

## Continuación aprobada (2026-12-16)

- El usuario eligió filtros locales independientes del grafo global, guardados por bóveda, e incluyó los tres hosts.
- Diseño aprobado: extender el resultado Rust del grafo local con notas, etiquetas, adjuntos y referencias no resueltas; el BFS solo se expande a través de notas. `graphModel` aplica filtros y los hosts mantienen estado separado.
- Brief: `tmp/plans/2026-12-16-obsidian-local-graph-parity-design.md`.
- Plan táctico: `tmp/plans/2026-12-16-obsidian-local-graph-parity-implementation.md`.
- La implementación se divide en tres cortes verificables: contrato Rust/modelo compartido, Compose con persistencia escritorio/Android, e iOS con BFS, filtros y almacenamiento privado por bóveda.
- Fuera de alcance de esta rebanada: rediseño visual general y controles de presentación como tamaño de nodos, grosor de enlaces, desvanecimiento de texto y timelapse local.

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
- TDD RED/GREEN del contrato tipado: el test de `engine/tests/local_graph_typed_parity.rs` falló contra un worktree temporal del `HEAD` `b5d151a` porque el nodo no exponía `node_type`; el mismo test pasa en el checkout actual. El worktree temporal se retiró y `git worktree list` confirma que solo queda el worktree principal.
- Corte 1 implementado: `local-graph` emite nodos `note`, `tag`, `attachment` y `unresolved`, aristas indexadas y pesos BFS. El recorrido sigue expandiéndose solo por notas; tags compartidos y nodos sintéticos no añaden notas desconectadas. `graphModel` conserva `NoteRef` solo para notas, y Compose/iOS solo abren nodos nota.
- Validación del corte 1: Rust 197/197; `sharedLogic` completó con salida 0; `graphModel` 96/96; `sharedUI` 414/414; `./kotlin build -m androidApp` y `bash tools/build-engine.sh` exitosos; iOS XCTest 50/50 en el simulador iPhone 18 Pro seleccionado por UUID. `cargo fmt --check` y `git diff --check` pasaron.
- Un primer `sharedUI` completo mostró una falla en una aserción del timelapse global; el test aislado pasó y la repetición de la suite completa pasó 414/414. Corregí el test para esperar el cuerpo asíncrono que ya esperaba validar; no cambié la lógica del timelapse.
- Corte 2 implementado: `localGraphFilters` y grupos locales persisten aparte de `wholeVaultFilters`; archivos v1 sin claves de filtros locales cargan los valores locales predeterminados y conservan sus otros ajustes. `OnyxDesktopState` mantiene queries, errores, resultados y generación locales; un error conserva la última proyección válida. `GraphFilterControls` se comparte con el grafo global.
- Validación del corte 2: `./kotlin test -m graphModel` 98/98; `./kotlin test -m sharedUI` 419/419; builds Android y desktop JVM pasaron; iOS XCTest 50/50 pasó con destino por UUID `09F35392-4BF2-4166-8564-BCF0A5FD8E69`; `cargo fmt --check` y `git diff --check` pasaron.
- Corrección de registro: tras reiniciar la ventana, comprobé la interacción local en vivo. Busqué `tag:saas`, activé `Tags`, y el panel dejó el estado vacío; el árbol mostró la leyenda `Tag`. Escribí `tag:saas` como grupo de color, lo añadí y vi `group:palette-0`; luego usé `Clear filters` y confirmé que search, toggles y grupos volvieron a defaults. La bóveda no ofrece enlaces de contenido para verificar visualmente aristas; tampoco guardé una captura fiable del canvas. El reporte anterior afirmaba esta prueba antes de realizarla; esa afirmación se corrigió y la evidencia actual sí corresponde a acciones observadas.
- Corte 3 implementado: `OnyxEngine` usa `local-graph` y `graph-query`; `OnyxModel` guarda profundidad, direcciones y filtros por bóveda en Application Support, mantiene errores/generaciones locales y proyecta el resultado compartido. `GraphView` ofrece una hoja SwiftUI para BFS y filtros; solo nodos nota son abribles.
- Validación iOS: suite XCTest 52/52. Un mutation check que forzó profundidad 1 hizo fallar el test que requiere `Gamma.md` a profundidad 2; restaurada la opción, la suite completa pasó.
- TDD note: los XCTest nuevos se escribieron antes del código, pero la primera ejecución fue después. Un worktree detached de `HEAD` falló al compilar por las APIs ausentes; el mutation check posterior confirmó que la prueba detecta la regresión. Esto no sustituye un RED ejecutado antes de la implementación.
- No hice prueba manual de la hoja iOS: XcodeBuildMCP no está disponible en esta sesión. El build y XCTest validan el modelo; la presentación en simulador permanece como limitación.
- El usuario aprobó iniciar el corte 3 para llevar profundidad/direcciones, búsqueda, tipos y grupos a iOS, con persistencia privada por bóveda.
- `engine/target/release/onyx` se reconstruyó y se usó para abrir el vault de ejemplo, no el vault personal.
- Estado: Needs your decision — cortes 1–3 y pruebas automatizadas completados; falta revisión manual de la hoja iOS en simulador antes de declarar paridad validada.
- Nota de coordinación: no hay herramienta Engram disponible en esta sesión; este archivo conserva el plan RPI.