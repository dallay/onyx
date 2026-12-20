# Tareas: acercar la UI de Onyx a Obsidian

**Ruta:** Direct inline

**Estado:** Ready

**Diseño aprobado:** `tmp/plans/2026-12-13-obsidian-ui-design.md`

## Objetivo

Reducir el ruido visual de las cabeceras de la bóveda y dar prioridad a las pestañas y al documento, con una jerarquía familiar para usuarios de Obsidian. Conservar las capacidades actuales de Onyx, la paleta y la adaptación de escritorio/Android.

## Criterios de aceptación

- En escritorio, la pantalla conserva sus tres paneles y la barra de bóveda compacta.
- En el explorador, `New note` y el filtro `Starred` siguen visibles; el menú conserva `Refresh`, `Import` si el host lo permite, ZK Prefixer, creación de Zettel y guardar/restaurar workspaces.
- En el panel central, las pestañas preceden a la barra compacta de modos y acciones; no aparece la fila redundante `Note`.
- `Edit body`, `Present` cuando aplica y `Star` permanecen visibles; el menú conserva `Snapshots`, `Rename` y `Delete`. `Save` y `Cancel` permanecen visibles durante la edición.
- El panel derecho conserva Outline, backlinks, menciones y enlaces salientes.
- Android mantiene su patrón de un panel por vez y controles táctiles legibles; no se altera el contrato con el motor ni el formato Markdown.
- Las pruebas existentes y la inspección de la UI confirman que los callbacks siguen funcionando y las acciones son accesibles.

## Tareas

1. Usar la app de escritorio en modo Compose Hot Reload y capturar la UI abierta antes de la edición.
2. Compactar la cabecera de `NotesPane` y agrupar las acciones secundarias en su menú, manteniendo callbacks y condiciones actuales.
3. En `NotePane`, colocar las pestañas antes de la barra de modos/acciones y eliminar el título redundante; mantener el menú de acciones del documento y los estados de edición.
4. Verificar los comportamientos existentes con pruebas de `sharedUI`, el árbol semántico y una captura en ejecución. Comprobar que Android mantiene etiquetas y objetivos táctiles.

## Verificación

- Ejecutar `./kotlin test -m sharedUI`.
- Aplicar cambios con Compose Hot Reload; revisar conexión, árbol semántico, menús y captura de escritorio.
- Revisar `git diff --check` y preservar la evidencia previa sin seguimiento.

## Evidencia

- `./kotlin test -m sharedUI`: 414/414 tests aprobados; también pasaron los 3 tests de plataforma.
- Compose Hot Reload quedó conectado con `lastError: null`; la compilación final terminó correctamente y no había clases pendientes de recargar.
- El árbol semántico expone las acciones principales y los elementos de ambos menús; la captura final del escritorio está en `docs/onyx-interactive-after-2026-12-13.png`.
- `SharedScreenHostTest` cubre el breakpoint de 411 dp. No se pudo revisar el layout en vivo a ese ancho: `desktopApp` fija `window.minimumSize = Dimension(960, 620)` y no se conectó un dispositivo Android.

## Límites

- No cambiar `engine/`, el protocolo, las funciones del vault ni introducir capacidades nuevas.
- No modificar ni reemplazar planes de otras iniciativas.
- No crear commits ni incluir capturas temporales en los cambios.

## Memoria

- Engram no está disponible en esta sesión; este documento guarda localmente la decisión y el plan.