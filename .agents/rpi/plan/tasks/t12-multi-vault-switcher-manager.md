# Selector y gestor de múltiples vaults

## Ruta

Delegated direct. El selector, la persistencia de recents y el gestor ya tienen cambios locales; la revisión encontró que un cambio fallido puede dejar visible el vault anterior sin un cliente activo. No se requieren artefactos SDD duraderos.

## Objetivo

Completar T12 sin sobrescribir los cambios locales existentes. Un cambio exitoso activa el nuevo vault y actualiza la lista de recents; un cambio fallido conserva operativo el vault actual y muestra el error.

## Tareas

- Agregar una prueba de regresión que confirme que el cliente del vault actual sigue respondiendo tras fallar el cambio a otro vault.
- Preparar el cliente candidato y cargar su lista y estructura antes de reemplazar el cliente y el estado visibles.
- Cerrar los clientes candidatos que fallen o queden obsoletos; cerrar el cliente previo solo después de publicar correctamente el nuevo vault.
- Validar que la protección de borradores y la persistencia de recents existentes no cambien.

## Fuera de alcance

- Cambios del navegador de snapshots de T11 y otras modificaciones locales no relacionadas.
- Nuevas capacidades de selección de carpetas en iOS o Android.
- Rediseño visual del selector o del gestor.

## Criterios de aceptación

- Un cambio exitoso publica el vault nuevo y lo coloca primero en los recents persistidos.
- Un cambio fallido conserva el vault previo, su cliente operativo y el orden de recents, y presenta el error.
- Un borrador abierto sigue bloqueando el cambio sin perder su texto.
- Quitar un vault de recents no elimina su carpeta ni sus archivos.
- Las pruebas JVM de `sharedUI` pasan.