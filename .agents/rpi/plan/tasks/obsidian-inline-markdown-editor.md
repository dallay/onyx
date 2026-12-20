# Tareas: editor Markdown en línea con tres modos

- **Ruta:** Direct inline (RPI)
- **Estado:** Ready for review; manual iOS UI inspection remains pending
- **Alcance:** editor de notas de Compose (desktop/Android) y SwiftUI (iOS)

## Objetivo

La nota abierta ofrece tres modos: lectura renderizada, edición `Live Preview` y edición `Source`. Los modos de edición operan en el lugar del cuerpo de la nota, sin abrir una hoja ni reemplazar la nota por un formulario separado.

## Criterios de aceptación

- `Read`, `Live Preview` y `Source` se pueden seleccionar desde la nota abierta.
- `Read` usa el renderizador Markdown actual y no permite modificar el documento.
- `Live Preview` y `Source` editan el mismo borrador en el espacio del cuerpo; el primero aplica los estilos inline existentes y el segundo muestra la sintaxis fuente.
- El cambio entre los dos modos editables conserva texto, selección y posición del caret.
- Guardar y cancelar conservan el comportamiento actual; guardar persiste solo el cuerpo y nunca modifica el frontmatter.
- En iOS, editar no presenta otra hoja. En Compose, el editor no reemplaza el resto del contenido de la nota.
- Plantillas, comandos slash, captura de audio y errores de guardado siguen disponibles durante la edición.

## Tareas y validación

- [x] Añadir pruebas del cambio de modo, preservación del borrador/selección y protección contra descarte sin confirmación.
- [x] Integrar el selector de tres modos y el campo editable en línea en Compose y SwiftUI.
- [x] Verificar la interacción del editor en Compose Hot Reload y ejecutar las suites `sharedUI` y XCTest.
- [ ] Inspeccionar visualmente el editor inline en el simulador iOS; la prueba XCTest valida el modelo, pero no sustituye esta revisión de UI.

## Evidencia

- `./kotlin test -m sharedUI`: 420/420 pruebas aprobadas.
- `xcodebuild -project iosApp/module.xcodeproj -scheme app -configuration Debug -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69' -derivedDataPath build/ios-simulator test`: 53/53 XCTest aprobadas.
- Compose Hot Reload confirmó los tres controles y el mismo campo `Body` al cambiar entre modos; `git diff --check` pasó.
- Nota de proceso: las pruebas se escribieron antes del cambio, pero no se ejecutó el caso RED antes de implementar. Las cifras anteriores corresponden solo a la validación GREEN.

## Fuera de alcance

- No se cambia el parser, el protocolo Rust, la semántica del Markdown ni el guardado automático.
- No se rediseña la UI general ni se añaden nuevos formatos de vista previa más allá de los ya soportados por el renderizador y la transformación inline.