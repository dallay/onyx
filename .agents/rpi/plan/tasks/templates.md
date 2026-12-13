# Tareas: Templates multiplataforma

- **Ruta:** Delegated direct
- **Estado:** Ready
- **Diseño aprobado:** `tmp/plans/2026-12-11-templates-design.md`

## Objetivo

Implementar el flujo de Templates en desktop, Android e iOS, con configuración compartida en el vault, sustitución de variables e inserción segura en el borrador sin guardar automáticamente.

## Criterios de aceptación

- La carpeta de plantillas y los formatos por defecto se leen desde `.onyx/templates.json`; sin archivo se usan `Templates`, `YYYY-MM-DD` y `HH:mm`.
- Las plantillas Markdown se enumeran de forma recursiva y determinista; las rutas fuera del notes root, componentes ocultos y symlinks no se aceptan.
- La configuración se escribe atómicamente y un error no reemplaza la configuración válida existente.
- `{{title}}`, `{{date}}`, `{{time}}`, `{{date:formato}}` y `{{time:formato}}` se expanden con los tokens del diseño; los literales del patrón se escapan con corchetes Moment.js (`[literal]`).
- Insertar reemplaza la selección o usa el cursor actual en Compose e iOS; el cursor queda después del texto agregado y el archivo permanece intacto hasta que el usuario guarde.
- Los estados sin plantillas y los errores de lectura/configuración son visibles y no eliminan el borrador.

## Tareas

1. **Motor Rust y protocolo**
   - Añadir operaciones para leer/guardar la configuración, enumerar rutas Markdown y leer una plantilla seleccionada.
   - Validar rutas relativas a `notes_root`, excluir entradas ocultas y no seguir symlinks.
   - Escribir `.onyx/templates.json` de forma atómica.
   - RED→GREEN→REFACTOR con pruebas de protocolo para valores por defecto, lectura/escritura, orden, contenido, carpetas ausentes y rutas inválidas/traversal/symlinks.

2. **Lógica y cliente Kotlin multiplataforma**
   - Añadir modelos y métodos del protocolo en `sharedLogic`.
   - Añadir procesador común de variables/formato con reloj inyectable y operación de inserción por rangos UTF-16.
   - RED→GREEN→REFACTOR para codificación/decodificación, sustituciones, formatos y escape de literales, placeholders desconocidos, selección/cursor y Unicode.

3. **Desktop y Android Compose**
   - Integrar carga/configuración y selección de plantillas en `OnyxDesktopState`.
   - Añadir selector/ajustes al flujo del editor y `Insert template` a la barra y al command palette.
   - RED→GREEN→REFACTOR para estado, errores, disponibilidad de comando e inserción preservando el borrador.

4. **iOS SwiftUI**
   - Integrar la misma configuración y cliente compartido en `OnyxModel`.
   - Añadir selección explícita al editor y un selector/ajustes desde la barra, manteniendo el foco y el cursor tras insertar.
   - Añadir un target XCTest pequeño y pruebas RED→GREEN para conversión `NSRange`/UTF-16, selección reemplazada y cursor de inserción con Unicode.
   - Ejecutar `xcodebuild test` en un simulador iOS y compilar `iosApp` con el wrapper Kotlin.

5. **Verificación integrada**
   - Ejecutar primero pruebas focalizadas por capa y corregir cualquier regresión.
   - Ejecutar `cargo fmt --manifest-path engine/Cargo.toml -- --check` y `cargo test --locked --manifest-path engine/Cargo.toml`.
   - Ejecutar pruebas Kotlin JVM focalizadas y después `./kotlin test --platform jvm`.
   - Ejecutar `xcodebuild test` para las pruebas iOS y `./kotlin build -m iosApp`; registrar cualquier bloqueo del entorno con evidencia.
   - Revisar el diff final, sin commits salvo petición explícita.

## Dependencias y orden

`1 → 2 → 3 y 4 → 5`. Las tareas 3 y 4 comparten los contratos de la tarea 2 y pueden avanzar después de que ese contrato esté estable.

## Evidencia requerida

- Un test RED observado antes de cada cambio de comportamiento y su resultado GREEN posterior.
- Resultados reales de los comandos de verificación, con cualquier límite de plataforma documentado.
- Ningún test existente debilitado, omitido o deshabilitado.

## Verificación completada

- `cargo fmt --manifest-path engine/Cargo.toml -- --check` pasó; `cargo build --release --locked --manifest-path engine/Cargo.toml` y `cargo test --locked --manifest-path engine/Cargo.toml` pasaron, con 181 tests Rust exitosos.
- `cargo clippy --locked --manifest-path engine/Cargo.toml --all-targets` terminó con exit 0; mostró warnings de lint en código existente fuera de la implementación Templates.
- `./kotlin test --platform jvm` pasó con 372 tests y 4 pruebas de render exitosas, incluyendo `OnyxDesktopStateTemplatesJvmTest` (11 tests).
- `bash tools/build-engine.sh` compiló y verificó los símbolos JNI de Android y ABI de iOS; `./kotlin build -m androidApp` pasó.
- `./kotlin build -m iosApp` pasó con firma deshabilitada por falta de `DEVELOPMENT_TEAM`; tras reconstruir el motor nativo, `xcodebuild test` pasó con 6 tests XCTest.
- Compose Hot Reload recompiló `sharedUI` correctamente; no se hizo una comprobación visual manual del selector.
- `git diff --check` pasó.
- Desviación TDD: los tests de la primera implementación Rust/KMP se ejecutaron después de escribir ese código, no antes. El escape de literales, el estado Compose y la integración iOS tuvieron ciclos RED→GREEN; ninguna prueba se debilitó ni se omitió.