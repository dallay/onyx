# Análisis de paridad de interfaz con Obsidian

- **Estado:** primera iteración visual aplicada; comparación preliminar, sin evaluación de usabilidad con participantes
- **Fecha:** 2026-12-13
- **Ruta:** Direct inline
- **Objetivo:** continuar la ingeniería inversa de Obsidian, conservar la evidencia y delimitar la brecha de interfaz de Onyx sin duplicar capacidades ya implementadas.

## Resumen

Onyx conserva una interfaz de tres paneles: árbol de notas, nota y panel contextual. En esta iteración, las pestañas pasan al inicio del panel central y las acciones menos frecuentes se agrupan en menús compactos. La nota tiene más espacio visual, pero este cambio no demuestra por sí solo que la interfaz sea más fácil de aprender o usar.

Esta actualización incorpora una captura interactiva reciente de Onyx después del ajuste. La comparación con Obsidian sigue sin ser controlada: las bóvedas, notas, paneles y tamaños de ventana difieren. No hay pruebas de tareas con usuarios; por tanto, no afirmo una medida de similitud ni una diferencia demostrada de facilidad de uso.

La nueva pasada REA sobre el renderer no pudo analizar las relaciones semánticas de `app.js`: alcanzó el límite de estados de alias. Guardé los dos bundles REA v2 pequeños y completos en este repositorio. Los bundles anteriores de `tmp/` son grandes, están ignorados por Git y su formato v1 no se puede importar con la versión REA usada aquí.

## Alcance y procedencia

- Aplicación: `/Applications/Obsidian.app`, versión `1.15.1`; Electron `43.8.9`.
- Renderer: `Resources/obsidian.asar`, SHA-256 `42bf7f34782752f159d63c17ac6bac4ad01dd55709578f9879f76f8295abb2eb`.
- Shell: `Resources/app.asar`, SHA-256 `0bac4f2447a262757a5e19b54cbaba5e77344d4dd0f6cb7129113f4d42073ad1`.
- Alcance funcional previo: empezar por el explorador de bóveda. Esa capacidad ya existe en Onyx; esta pasada no la vuelve a implementar.
- El análisis REA es estático. No ejecutó JavaScript de Obsidian ni observó una sesión de la aplicación.

## Registro de evidencia REA

| Evidencia | Resultado | Límite importante |
| --- | --- | --- |
| `ev_cb8b4c7012c39a24673b2b71d77e9f99971fc18511a5494e86a23ffa895fea52` — [`obsidian-renderer-structure-evidence.json`](obsidian-renderer-structure-evidence.json) | Análisis de `app.js` con `structure-only`; el bundle v2 conserva el registro completo. | `app.js` es 1 de 38 archivos relevantes; 37 quedaron fuera. El análisis de mutaciones superó 524.288 estados de alias; hay 384 incógnitas semánticas. No produjo un grafo semántico utilizable. |
| `ev_ee031ab037fa2c6a0fb8e96f25a186c0cdbe4e992932cdf9555723a4488d3580` — [`obsidian-ui-semantic-evidence.json`](obsidian-ui-semantic-evidence.json) | Nueva pasada de `app.js` con `semantic_analysis: complete`; el bundle v2 conserva el registro completo. | El mismo límite de 524.288 estados impidió completar el análisis: 0 módulos y 0 nodos AST visitados, 384 incógnitas semánticas y 38 incógnitas de aplicación. Esos ceros no prueban que la aplicación carezca de módulos o relaciones. |
| `ev_7fcc1b8683eb2dad256b1e547779e2007c4e05231f1f13315242bcb69768ab89` — `tmp/obsidian-1.15.1-static-evidence.json` | Un análisis anterior del renderer informó 2.066 hallazgos. | Se agotó el límite de 300.000 ms y el presupuesto de alias; un script inline y `lib/pdfjs/wasm/openjpeg_nowasm_fallback.js` quedaron sin analizar. El bundle local es de unos 216 MB y está ignorado por Git. |
| `ev_c23c313475f06d9b932b54fe7fe15278350d744ce872007adfb407c06cec15bc` — `tmp/obsidian-asar-2026-12-12-evidence.json` | Pase acotado sobre `app.js`, `worker.js` y `package.json`; informó 255 hallazgos y completó su operación. | Solo dos archivos JavaScript fueron analizados; 35 archivos inventariados quedaron fuera. El bundle local es de unos 86 MB y está ignorado por Git. |
| `ev_2dde556124217448e4d4dce5c3e27bd925e34fdfcb3afce17af3491bb5811c1c` — `tmp/obsidian-1.15.1-shell-evidence.json` | Análisis anterior de `app.asar`; informó 138 hallazgos en 15 archivos JavaScript y cobertura parcial de límites Electron. | Se registraron discrepancias de integridad para `node_modules/btime/binding.node` y `node_modules/get-fonts/binding.node`; esos bytes están marcados como no confiables. No uso esta evidencia para afirmar comportamiento del renderer. |

`tmp/obsidian-installed-2026-12-12-evidence.json` contiene el mismo Evidence ID y digest que el registro de `app.asar` anterior; no es una quinta observación independiente. Los bundles históricos de `tmp/` usan Evidence v1. El REA actual rechazó su importación porque espera revisión 2. Sus resúmenes se conservan aquí; no copié archivos de 13 a 216 MB al repositorio.

## Lo que muestra Onyx

Fuentes principales: `sharedUI/src/OnyxScreen.kt`, `sharedUI/src/OnyxNoteTree.kt`, `sharedUI/src/VaultBar.kt` y `design/README.md`.

- En escritorio, la composición muestra el árbol, la nota y backlinks en tres paneles; el árbol tiene 340 dp y backlinks 300 dp en la distribución documentada. En menos de 720 dp, Onyx muestra un panel por vez y un selector `Notes · Note · Backlinks`.
- El explorador construye una jerarquía de carpetas, notas y archivos. Los controles de fila permiten navegar con flechas, abrir carpetas y activar notas con `Enter`; los menús contextuales se abren con clic secundario o pulsación larga.
- La cabecera `Notes` deja visibles `New note` y `Starred`; `Refresh`, `Import` cuando el host puede elegir carpetas, ZK Prefixer, creación de Zettel y workspaces quedan en el menú `⋯`.
- En el panel central, las pestañas preceden al selector `Note / Graph / Vault`. `Edit body`, `Present` cuando hay slides y `Star` siguen visibles; `Snapshots`, `Rename` y `Delete` están en un menú. `Save` y `Cancel` siguen visibles durante la edición.
- El panel derecho conserva `Outline`, backlinks, menciones no enlazadas y enlaces salientes. Las acciones reubicadas mantienen sus etiquetas en los menús y sus descripciones semánticas.
- La captura [`onyx-interactive-after-2026-12-13.png`](onyx-interactive-after-2026-12-13.png) documenta la UI actual en ejecución. La captura anterior [`design/shared-screen-desktop-window.png`](../design/shared-screen-desktop-window.png) sigue siendo un render de prueba, no una sesión interactiva.

## Lo que sabemos de la superficie de Obsidian

El inventario estático anterior de `app.js` registra capacidades locales como `file-explorer`, `global-search`, `switcher`, `command-palette`, `graph`, `backlink`, `outgoing-link`, `tag-pane`, `page-preview` y `workspaces`. Las notas existentes sobre el grafo, renderizado Markdown, propiedades y backlinks están en [`obsidian-techniques.md`](obsidian-techniques.md).

Este inventario confirma nombres de capacidades, no su disposición visual, prominencia, facilidad de descubrimiento ni comportamiento en ejecución. La nueva pasada REA tampoco resolvió esas relaciones porque excedió el límite de alias.

## Evaluación inicial de la brecha

1. **Jerarquía visual:** Onyx mantiene tres paneles y su propia paleta; esta iteración pone las pestañas encima de las acciones del documento y reduce la cantidad de acciones visibles en las cabeceras. Las capturas siguen sin permitir medir similitud porque los estados y tamaños difieren.
2. **Familiaridad del flujo, parcialmente cubierta:** el árbol, las pestañas, el selector rápido, la paleta de comandos y las acciones del explorador ya forman parte de Onyx. La existencia de controles equivalentes no garantiza que tengan la misma jerarquía o que se descubran igual de fácil.
3. **Facilidad de uso, aún desconocida:** no se ejecutó una comparación de tareas ni una prueba con usuarios. La cantidad de opciones visibles en la cabecera del explorador es un punto para validar, no una conclusión.
4. **Riesgo de priorizar el parecido superficial:** copiar colores o iconos no resolvería una diferencia en organización, navegación o descubrimiento. La recomendación inicial es comparar primero los mismos flujos con la misma bóveda y tamaño de ventana, y después decidir cuánto conservar de la identidad visual de Onyx.

## Incógnitas y siguiente paso recomendado

- Repetir la comparación con una bóveda y una nota compartidas, paneles equivalentes y el mismo tamaño de ventana. Las capturas actuales son interactivas, pero Obsidian muestra `Welcome` y `Graph view`, mientras Onyx muestra `Profile Tailors` y backlinks.
- Comparar tareas concretas: localizar y abrir una nota, crear una nota dentro de una carpeta, renombrar o mover una nota y recuperar una nota enviada a la papelera.
- Evaluar por separado escritorio y móvil; Onyx comparte gran parte de la pantalla Compose entre escritorio y Android, mientras iOS usa SwiftUI.
- Resolver el límite de alias de REA antes de afirmar detalles de implementación interna de `app.js`; el resultado actual deja esas relaciones desconocidas.

## Registro de decisiones y persistencia

- **Ruta:** Direct inline; el usuario aprobó la dirección visual y se aplicó una primera iteración de UI, sin SDD.
- **Límite de alcance:** cambios solo en `sharedUI`; no se alteraron el motor, el protocolo, las notas ni sus operaciones.
- **Evidencia conservada:** los bundles REA v2 de `app.js` y las capturas interactivas de Obsidian y Onyx están en `docs/`. La documentación permanente de grafo y renderizado permanece en `docs/obsidian-techniques.md`.
- **Engram:** no se pudo guardar una memoria remota: no hay servidor ni herramienta Engram disponible en esta sesión. Este documento conserva localmente los resultados y la decisión de ruta; no afirma que se haya escrito en Engram.

## Comparación visual de capturas (2026-12-13)

### Capturas

- **Obsidian 1.15.1:** [`obsidian-quickstart-2026-12-13.png`](obsidian-quickstart-2026-12-13.png), captura de la bóveda de demostración `Obsidian Vault`. El límite de ventana reportado por macOS fue de 1024 × 800 puntos; el archivo de captura mide 1136 × 912 píxeles e incluye el margen de captura.
- **Obsidian interactiva:** [`obsidian-interactive-2026-12-13.png`](obsidian-interactive-2026-12-13.png), captura directa de la ventana activa `Welcome - Obsidian Vault - Obsidian 1.15.1`. La ventana mide 1024 × 800 puntos; el PNG mide 1070 × 846 píxeles y muestra `Welcome` con `Graph view` abierto. SHA-256: `1f74238da494bc7583a8a1050d37992ab948b9bae3a66ad53a9993ab7b3a142b`.
- **Onyx interactiva:** [`onyx-interactive-2026-12-13.png`](onyx-interactive-2026-12-13.png), captura nativa de la ventana de escritorio en ejecución, de 1226 × 806 píxeles incluido el marco. Muestra la bóveda `profile-tailors` (6 notas), la nota `Profile Tailors`, sus propiedades y dos menciones no enlazadas.
- **Onyx interactiva tras el ajuste:** [`onyx-interactive-after-2026-12-13.png`](onyx-interactive-after-2026-12-13.png), captura nativa de la UI actual. El área de la ventana mide 1180 × 760 puntos; el PNG mide 1292 × 872 píxeles e incluye el marco y el margen de captura. Muestra `Profile Tailors` con pestañas al inicio del panel central y las acciones secundarias en los menús `⋯`. SHA-256: `ea042a2d28bb49dd26a3514104c08852de1294416546c902c3101674978f9951`.
- **Render anterior de Onyx:** [`../design/shared-screen-desktop-window.png`](../design/shared-screen-desktop-window.png), render de prueba de 1180 × 760 píxeles con la bóveda `Onyx Vault` y la nota `Bienvenido` abierta. No es una captura de una ejecución interactiva; Compose Hot Reload no estaba conectado durante esa comparación.
- Los estados no son equivalentes: Obsidian muestra la nota `Welcome` y un panel `Graph view`; la captura interactiva de Onyx muestra `Profile Tailors` y el panel `Backlinks`, con menciones no enlazadas. Las bóvedas, el contenido, los paneles y los tamaños de ventana difieren.

### Hallazgos observables

1. **Estructura comparable:** ambas imágenes organizan la pantalla en tres regiones verticales: exploración a la izquierda, nota en el centro y un panel contextual a la derecha. Ambas usan un tema oscuro, separadores finos, pestañas y acentos violetas.
2. **Jerarquía diferente:** Obsidian dedica su barra superior a pestañas y navegación, y usa controles compactos en el explorador. Onyx ahora coloca las pestañas antes de la barra de modos y acciones; `Refresh`, `Snapshots`, `Rename` y `Delete` ya no ocupan espacio permanente en las cabeceras. Onyx conserva la barra de bóveda global y los controles principales con texto.
3. **Panel derecho diferente:** la captura de Obsidian usa un grafo con nodos, conexiones y controles de vista. La captura interactiva de Onyx muestra `Outline`, backlinks, dos menciones no enlazadas y enlaces salientes; `Graph` aparece como un modo seleccionable dentro del panel de nota, no como el panel derecho de esta captura.
4. **Presentación de la nota diferente:** Onyx muestra las seis propiedades de `Profile Tailors` antes del contenido. La nota `Welcome` de Obsidian muestra texto y enlaces, sin propiedades visibles en esa captura; esto no demuestra que la función falte en Obsidian.
5. **Acciones secundarias:** Onyx reduce el número de controles simultáneos y conserva nombres claros dentro de los menús. La disminución de densidad visible no demuestra por sí sola que las acciones sean más fáciles de descubrir.

### Conclusión y límites

La captura interactiva actual de Onyx muestra una primera mejora de jerarquía: pestañas al inicio del panel central y menos acciones de baja frecuencia en las cabeceras. Ambas aplicaciones comparten explorador, nota y panel contextual, pero Obsidian muestra un grafo a la derecha y Onyx conserva backlinks y menciones. Onyx mantiene sus propiedades y la barra global de bóveda.

Esta comparación confirma diferencias de composición, no una medida de similitud ni una conclusión de usabilidad. Para una comparación controlada falta usar la misma bóveda y nota, igualar el tamaño de ventana y seleccionar paneles equivalentes. La UI móvil no se validó visualmente en esta iteración.