# Onyx · MVP local

La CLI de Onyx convierte un directorio de notas Markdown en un grafo semántico consultable. Los archivos son los datos persistentes. Cada consulta vuelve a leer `notes/` y reconstruye el grafo en memoria para reflejar los cambios hechos desde cualquier editor.

## Probar la demo

Desde la raíz del repositorio, con Cargo instalado:

```sh
cd engine
cargo build --locked
./target/debug/onyx -w examples/profile-tailors check
./target/debug/onyx -w examples/profile-tailors graph Kotlin --direction incoming --predicate USES --type Project
./target/debug/onyx -w examples/profile-tailors shared "Profile Tailors" Cortex --predicate USES --type Technology
./target/debug/onyx -w examples/profile-tailors graph PostgreSQL --direction incoming --type Decision
```

La demo incluye seis notas y seis relaciones. Profile Tailors y Cortex usan Kotlin y PostgreSQL. Profile Tailors también usa Spring Boot. La decisión «Persistencia de perfiles» está vinculada a PostgreSQL.

## Crear un espacio propio

```sh
./target/debug/onyx -w /tmp/onyx-demo new Kotlin --type Technology
./target/debug/onyx -w /tmp/onyx-demo new "Mi proyecto" --type Project --tag backend --body "Prototipo local" --relation 'USES=[[Kotlin]]'
./target/debug/onyx -w /tmp/onyx-demo list --type Project
./target/debug/onyx -w /tmp/onyx-demo search prototipo
./target/debug/onyx -w /tmp/onyx-demo show "Mi proyecto"
./target/debug/onyx -w /tmp/onyx-demo edit "Mi proyecto"
./target/debug/onyx -w /tmp/onyx-demo graph "Mi proyecto"
```

`new` crea el directorio `notes/` si hace falta y asigna un ID persistente a cada archivo. `edit` abre el Markdown en el ejecutable indicado por `--editor`, `VISUAL` o `EDITOR`, con `vi` como valor por defecto. Si el editor necesita argumentos, puedes pasar la ruta de un script que lo invoque. También puedes editar los archivos directamente. Para crear una relación en una nota existente, añádela al campo `relations` y guarda el archivo.

```markdown
---
id: mi-proyecto
title: Mi proyecto
type: Project
tags: [backend]
relations:
  - predicate: USES
    target: "[[Kotlin]]"
---

Prototipo local.
```

Un destino puede ser un ID, un nombre de nota o una ruta relativa a `notes/`. Usa el ID para conservar la referencia al cambiar el título o mover el archivo. Las notas sin frontmatter usan el nombre del archivo como título y el tipo `Note`. Los tipos y predicados son abiertos. La búsqueda literal y los filtros ignoran mayúsculas y minúsculas.

`check` comprueba el frontmatter, los IDs duplicados y los destinos que falten o tengan varias coincidencias. Devuelve un código de error si hay incidencias. Las demás consultas muestran los avisos y operan sobre los datos que pudieron leer y resolver. El cuerpo de una nota también crea relaciones: cada `[[Destino]]` escrito en el texto añade una relación `LINKS`, de modo que `graph <nota> --direction incoming --predicate links` lista las notas que la enlazan. Los destinos entre acentos graves o dentro de un bloque de código no cuentan, y los enlaces del cuerpo y los del frontmatter conviven en el mismo grafo.

`graph` consulta relaciones directas y `shared` encuentra destinos comunes. El recorrido completo de `notes/` es adecuado para validar el flujo con un espacio pequeño. El puente a Compose, el indexado incremental y las consultas vectoriales quedan fuera de esta prueba.

## Salida JSON

La bandera global `--json` sustituye el texto por un objeto JSON de una sola línea, pensado para un cliente de escritorio que consume el motor por un subproceso. Funciona con `check`, `list`, `search`, `graph`, `shared` y `show`; `new` y `edit` no la usan. Sin la bandera, cada comando imprime exactamente lo mismo que antes, incluidos los avisos `Warning:` en la salida de error.

Una nota se serializa como `{id, title, kind, path, tags}`: `id` vale `null` si el frontmatter no declara ninguno y `path` es la ruta relativa a `notes/`, con `/` como separador. Todas las respuestas llevan `warnings` en el nivel superior, así que un cliente ve los destinos que faltan o son ambiguos en un solo sitio. Con `--json` no se escribe ninguna línea `Warning:`; los errores de resolución siguen saliendo en la salida de error con el mismo código de salida que el modo de texto.

| Comando | Respuesta |
| --- | --- |
| `check` | `{notes, relationships, warnings}`, con los mismos recuentos que el texto |
| `list`, `search`, `shared` | `{notes, warnings}` |
| `show` | los campos de la nota, `source` con el Markdown original y `links` con los destinos `[[...]]` del cuerpo |
| `graph` | `{edges, warnings}`, y cada arista es `{source, predicate, target}` con notas en los dos extremos |

```sh
./target/debug/onyx -w examples/profile-tailors --json check
./target/debug/onyx -w examples/profile-tailors --json graph --predicate USES | python3 -m json.tool
./target/debug/onyx -w examples/profile-tailors --json shared "Profile Tailors" Cortex --predicate USES --type Technology
./target/debug/onyx -w examples/profile-tailors --json show "Profile Tailors"
```

`check` sigue devolviendo un código de error cuando hay avisos, aunque los publique dentro del JSON.

```sh
cargo test --locked
```
