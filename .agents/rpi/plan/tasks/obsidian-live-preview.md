# Tareas: vista previa en vivo de Markdown

- **Ruta:** Direct inline
- **Estado:** Ready
- **Alcance:** editor de notas de Onyx; Compose (desktop/Android) y SwiftUI (iOS)

## Objetivo

Añadir un modo de edición `Live Preview` que muestre el formato Markdown en el mismo editor sin cambiar el texto guardado. Mantener el modo de fuente disponible y conservar el flujo actual de guardar/cancelar.

## Criterios de aceptación

- `Live Preview` es el modo inicial de edición; el usuario puede alternar entre vista en vivo y fuente.
- El editor aplica formato inline a negrita, cursiva, código y enlaces, y revela sus marcadores cuando el caret o la selección entra en esa construcción.
- Los bloques, tablas, callouts y embeds permanecen sin transformar en este incremento.
- El borrador y la selección se mantienen en offsets UTF-16 del texto fuente; el formato visual no cambia el contenido que `save` envía al motor.
- La vista previa nunca expone ni modifica frontmatter, y `Save`, `Cancel`, errores de guardado y comandos existentes conservan su comportamiento.
- La funcionalidad está disponible en Compose para desktop/Android y en el editor SwiftUI de iOS.
- No se cambia el protocolo ni el almacenamiento del motor Rust.

## Tareas

- [x] Añadir pruebas RED/GREEN para rangos, marcadores, selección, offsets UTF-16, Unicode, CRLF, anidamiento, fences y edición que preserva delimitadores.
- [x] Añadir el procesador inline compartido sin alterar la semántica de `parseMarkdown`.
- [x] Integrar el campo Compose con alternancia de modo, estilos y mapeo de offsets.
- [x] Integrar `SelectableTextEditor` con `NSAttributedString` y selección en coordenadas fuente.
- [x] Ejecutar `./kotlin test --platform jvm -m sharedLogic`: 215 pruebas pasaron.
- [x] Ejecutar `./kotlin test --platform jvm -m sharedUI`: 414 pruebas pasaron.
- [x] Compilar `sharedUI` para Android, `iosApp` y el bundle XCTest arm64.
- [x] Ejecutar `xcodebuild test` en iPhone 18 Pro Simulator (iOS 27.2): 40 pruebas pasaron.
- [x] Validar `Live Preview`, `Source` y `Cancel` en Compose Hot Reload; la edición de prueba se canceló y no se ejecutó `Save`.

## Evidencia y límites

- El paquete local es Obsidian 1.15.1; `obsidian.asar` (`/Applications/Obsidian.app/Contents/Resources/obsidian.asar`) tiene SHA-256 `42bf7f34782752f159d63c17ac6bac4ad01dd55709578f9879f76f8295abb2eb`.
- La evidencia estática REA es `ev_f147bb62f730fa53014327b434b525095d01c0523465ec3ca86572ee9c4db3a5`. Identifica módulos CodeMirror/Markdown, pero `app.js` excedió el límite de 524288 estados de alias; la cobertura también llegó a límites semánticos. Es evidencia estática parcial, no observación de ejecución.
- La observación nativa posterior de Obsidian 1.15.1 en un vault aislado quedó registrada como `ev_8ebc3a9cf35dc9c7124c503af6fa6257955cd9dee6bb3ecdde41ce166b510eb3` y `ev_90a5233fbf9ee90d6106b424958175c9afed1c331bcde133cd35fd3ac57a8d10`. Confirmó formato visible para negrita, cursiva, código y enlaces; al mover el cursor fuera de la línea del enlace, se ocultaron sus delimitadores y destino, mientras se conservó Markdown en el archivo.
- La documentación oficial de Obsidian confirma que Live Preview muestra texto formateado inline, oculta la mayoría de la sintaxis y la revela cuando el cursor entra en el contenido; también indica que es el modo inicial: [Views and editing mode](https://obsidian.md/help/edit-and-read).
- Este incremento se limita a formato inline: negrita, cursiva, código, enlaces Markdown y wikilinks. La sintaxis de bloque, tablas, callouts y embeds queda como trabajo posterior.
- La interacción de Compose usó el vault y la nota que ya estaban abiertos; la edición de prueba se canceló y no se persistió ningún cambio. No fue un vault desechable.
- La observación REA capturó la interfaz de accesibilidad nativa; no inspeccionó el DOM, JavaScript, IPC ni el estado interno del editor. El análisis del paquete sigue siendo estático y parcial.
- El espejo a Engram no está disponible en esta sesión.