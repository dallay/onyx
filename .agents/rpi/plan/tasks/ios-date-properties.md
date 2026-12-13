# Propiedades Date en iOS

## Ruta

Delegated direct. El usuario autorizó ampliar la edición de propiedades Date a iOS. No hay subagentes disponibles en esta sesión, así que la exploración, implementación y validación se harán inline.

## Objetivo

Permitir que la app SwiftUI muestre las propiedades del frontmatter y añada o edite una propiedad Date con un selector nativo. Guardar la fecha como texto canónico `YYYY-MM-DD` mediante el contrato existente `set-properties`, sin modificar el cuerpo ni las demás propiedades.

## Tareas

- Aplicar TDD a la validación compartida de fechas ISO reales y al envío de propiedades de texto; cubrir fechas válidas, bisiestas, imposibles y formato no canónico.
- Conservar las propiedades de `ShowResult` al construir el modelo `NoteDocument` de Swift.
- Añadir una sección SwiftUI de propiedades que muestre los valores y permita añadir o editar una Date mediante `DatePicker`.
- Mantener el día del calendario sin desplazamientos de zona horaria; cancelar no escribe y un error de guardado conserva el borrador.
- Validar las pruebas compartidas, los builds JVM/Android/iOS y el flujo de guardado en un simulador iOS antes de abrir la PR.

## Fuera de alcance

- Edición genérica de texto, números, listas y checkboxes en iOS.
- Cambios al protocolo, al motor Rust o a las funciones de grafos.
- Afirmar compatibilidad de edición Date en iOS hasta validar el flujo en runtime.

## Criterios de aceptación

- La app iOS muestra las propiedades del frontmatter de la nota seleccionada.
- El usuario puede añadir una Date con una clave nueva o editar una Date existente.
- El valor guardado es una cadena ISO `YYYY-MM-DD` y conserva el día elegido.
- Cancelar no modifica el vault; un fallo del engine no descarta los datos del formulario.
- Las pruebas comunes y los builds disponibles pasan; la prueba interactiva iOS se completa en un simulador.

## Evidencia y progreso

- Inventario: `.agents/rpi/plan/tasks/` existe y `plan/tasks/` está ausente; no se requiere migración.
- El cliente Kotlin ya expone `ShowResult.properties` y `OnyxClient.setProperties`; la capa Swift actual no conserva las propiedades.
- `iosApp/module.xcodeproj` solo declara el target `app`; no hay target XCTest en el proyecto.
- `sharedLogic` JVM: 172/172 tests; `sharedUI` JVM: 361/361 tests.
- Builds de `desktopApp` JVM, `androidApp` Android e `iosApp` `iosSimulatorArm64`: exitosos.
- En iPhone 18 Pro se guardó `date: "2026-12-11"` en `welcome.md`; la ficha volvió a mostrarlo tras cerrar y relanzar la app.
- El guardado Android y de escritorio también se verificó en el vault de prueba; las propiedades temporales de esos vaults se retiraron.
- La interacción iOS se hizo con ayuda manual del usuario: esta sesión no tiene herramientas XcodeBuildMCP para tocar controles o leer el árbol semántico.
- El usuario aprobó una excepción de tamaño para mantener el cambio Date multiplataforma en una sola PR; se excluyeron los cambios locales de grafos y configuración.
- PR borrador creada: `https://github.com/dallay/onyx/pull/4`, rama `feat/property-date`, base `main`.
- No hay herramienta Engram disponible en esta sesión; este archivo conserva el plan RPI.
- Estado: Ready.