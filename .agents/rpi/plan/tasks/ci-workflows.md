# Workflows de CI para Onyx

## Ruta

Delegated direct. El repositorio no tiene workflows y combina un proyecto Kotlin Multiplatform con un engine Rust; la validación merece separarse por toolchain. No se requieren artefactos SDD duraderos.

## Objetivo

Agregar workflows de GitHub Actions para validar los cambios Kotlin y Rust en pushes y pull requests, con permisos mínimos, concurrencia segura y acciones fijadas a commits inmutables.

## Tareas

- Agregar un workflow de Kotlin que compile el engine host y ejecute `./kotlin test --platform jvm` y `./kotlin build --platform jvm` en macOS.
- Agregar un workflow del engine en Linux que ejecute `cargo fmt`, `cargo clippy` y `cargo test` con el manifiesto y lockfile del engine.
- Validar la sintaxis de los workflows y revisar el diff.

## Fuera de alcance

- Publicación o despliegue: el proyecto no define un destino de distribución.
- Compilaciones Android/iOS y compilación nativa completa de `tools/build-engine.sh`: dependen de Xcode, Android NDK y targets Rust adicionales; su configuración de runner no está definida.

## Criterios de aceptación

- Ambos workflows se ejecutan en `push` y `pull_request`.
- El token `GITHUB_TOKEN` tiene permisos de solo lectura.
- Las ejecuciones obsoletas de la misma rama se cancelan.
- Las acciones externas usan SHA completo y comentario de versión.
- Los comandos de validación corresponden a los documentados o configurados por este repositorio.