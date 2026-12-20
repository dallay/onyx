# Onyx · MVP local

La CLI de Onyx convierte un directorio de notas Markdown en un grafo semántico consultable. Los archivos son los datos persistentes. Cada consulta vuelve a leer la raíz de notas y reconstruye el grafo en memoria para reflejar los cambios hechos desde cualquier editor.

La raíz de notas es el propio directorio del espacio, así que un vault de Obsidian funciona apuntando `-w` a él: se leen todos los `.md` de forma recursiva y no hace falta ninguna carpeta `notes/`. `--notes-root <DIR>` limita el indexado a un subdirectorio, siempre relativo al espacio. Las rutas que se muestran son relativas a la raíz de notas, así que un archivo en `<vault>/cortex/foo.md` se anuncia como `cortex/foo.md`. Las entradas ocultas se ignoran: `.obsidian`, `.git`, `.DS_Store` y la papelera `.trash` nunca se convierten en notas. El motor salta cualquier directorio que empiece por punto, así que una nota borrada deja el árbol, el grafo y la búsqueda sin tocar el indexador.

La raíz de notas tiene que existir y ser un directorio. Si no existe, o si existe pero es un archivo, cualquier comando de lectura y también `serve` fallan antes de leer nada, con la ruta resuelta en el mensaje y un código de salida distinto de cero: `Error: Notes root does not exist: /tmp/onyx-demo` o `Error: Notes root is not a directory: /tmp/onyx-demo/notes.md`. Así un directorio equivocado no se confunde con un vault vacío. Un directorio que existe, se puede leer y no contiene ningún Markdown sí es un vault válido: informa de `0 notes, 0 relationships.` y termina con código 0. La única excepción es `new`, que crea la raíz cuando falta porque escribir la primera nota es una escritura explícita.

## Probar la demo

Desde la raíz del repositorio, con Cargo instalado. La demo guarda sus notas en `notes/`, así que indica `--notes-root notes` para indexar solo ese directorio:

```sh
cd engine
cargo build --locked
./target/debug/onyx -w examples/profile-tailors --notes-root notes check
./target/debug/onyx -w examples/profile-tailors --notes-root notes graph Kotlin --direction incoming --predicate USES --type Project
./target/debug/onyx -w examples/profile-tailors --notes-root notes shared "Profile Tailors" Cortex --predicate USES --type Technology
./target/debug/onyx -w examples/profile-tailors --notes-root notes graph PostgreSQL --direction incoming --type Decision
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

`new` crea la nota en la raíz de notas con el nombre de archivo que dicta el título y le asigna un ID persistente; si el directorio no existe, lo crea, y es el único comando que lo hace. El nombre es el título tal como se escribió, recortado en los extremos y sin ningún otro cambio: se conservan las mayúsculas, los espacios, los acentos y cualquier alfabeto, así que `Reunión de Equipo` escribe `Reunión de Equipo.md` y `日本語のノート` escribe `日本語のノート.md`. Solo desaparecen los caracteres que ningún sistema de archivos admite —`/`, `\`, `:`, `*`, `?`, `"`, `<`, `>`, `|` y los de control— y un punto o un espacio final, que no forma parte de un nombre en todas las plataformas: `Diseño Ágil: café & código / 2024` escribe `Diseño Ágil café & código  2024.md` y `Cierre.` escribe `Cierre.md`. Los acentos ya no se despliegan ni se recorta nada más: un espacio doble del título sigue siendo un espacio doble. El nombre se limita a 200 bytes de UTF-8, sin partir un carácter, para que con `.md` y un número de colisión siga por debajo del límite de 255 que imponen APFS, ext4 y NTFS. Un título que no deja nada con lo que nombrar el archivo —vacío, solo caracteres prohibidos o sin ninguna letra ni ningún número— se rechaza con `Error: A note title needs a letter or a number` y no escribe nada. Un título que empieza por un punto también se rechaza, con `Error: A note title cannot begin with a dot: ".NET" names a hidden file, which the vault does not index`, porque el indexador ignora todo lo que empieza por un punto: nombrar así la nota escribiría un archivo que el vault no vuelve a ver. Los puntos interiores no son un problema: `Kotlin 1.8` escribe `Kotlin 1.8.md`. Si el nombre ya existe no se sobrescribe nada: la nota siguiente es `Kotlin JVM 1.md`, después `Kotlin JVM 2.md`, y así sucesivamente. Con `--notes-root <DIR>` la nota nace dentro de ese subdirectorio, que también se crea si falta. `edit` abre el Markdown desde esa misma raíz en el ejecutable indicado por `--editor`, `VISUAL` o `EDITOR`, con `vi` como valor por defecto. Si el editor necesita argumentos, puedes pasar la ruta de un script que lo invoque. También puedes editar los archivos directamente. Para crear una relación en una nota existente, añádela al campo `relations` y guarda el archivo.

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

Un destino puede ser un ID, un nombre de nota o una ruta relativa a la raíz de notas. Usa el ID cuando la referencia no deba depender de un nombre: un renombrado reescribe los `[[enlaces]]` y las `relations`, pero nunca toca un ID. Las notas sin frontmatter usan el nombre del archivo como título y el tipo `Note`. Los tipos y predicados son abiertos. La búsqueda literal y los filtros ignoran mayúsculas y minúsculas. El motor modela cinco claves del frontmatter (`id`, `title`, `type`, `tags` y `relations`); las demás no las interpreta, pero tampoco las pierde: `set-body`, `set-property` y `set-properties` las conservan byte a byte y `show --json` las publica en el campo `frontmatter`.

`check` comprueba el frontmatter, los IDs duplicados y los destinos que falten o tengan varias coincidencias. Devuelve un código de error si hay incidencias. Las demás consultas muestran los avisos y operan sobre los datos que pudieron leer y resolver. El cuerpo de una nota también crea relaciones: cada `[[Destino]]` escrito en el texto añade una relación `LINKS`, de modo que `graph <nota> --direction incoming --predicate links` lista las notas que la enlazan. Los destinos entre acentos graves o dentro de un bloque de código no cuentan, y los enlaces del cuerpo y los del frontmatter conviven en el mismo grafo.

`graph` consulta relaciones directas y `shared` encuentra destinos comunes. `backlinks <nota>` lista las notas cuyas relaciones apuntan a la nota indicada, una línea por arista y con el mismo formato que `graph <nota> --direction incoming`. `graph-all` devuelve el vault entero en una forma compacta, pensada para dibujar el grafo completo en lugar de leerlo, y `layout` calcula en el motor las posiciones de ese dibujo (ver [El vault entero](#el-vault-entero-graph-all-y-layout)). El recorrido completo de la raíz de notas es adecuado para validar el flujo con un espacio pequeño. Para un espacio grande, el servidor local mantiene el grafo en memoria; el puente a Compose y las consultas vectoriales quedan fuera de esta prueba.

## Salida JSON

La bandera global `--json` sustituye el texto por un objeto JSON de una sola línea, pensado para un cliente de escritorio que consume el motor por un subproceso. Funciona con `check`, `list`, `search`, `graph`, `graph-all`, `layout`, `shared`, `backlinks`, `show`, `rename`, `delete`, `tree`, `new-note`, `new-folder`, `import-markdown`, `create-zettel`, `move`, `trash`, `snapshots`, `restore-snapshot` y `set-properties`; `new`, `edit` y `set-body` no la usan, y `serve` la acepta pero la ignora porque su salida ya es JSON. En `rename` y `delete` el objeto es el mismo que responde el protocolo: `rename` publica además `previous_path`, `rewritten` y `rewritten_paths`, y el aviso de enlaces rotos viaja dentro de `broken_links` en vez de por la salida de error, y `move` publica además `links_updated` y `updated_paths` (ver más abajo). Sin la bandera, cada comando imprime exactamente lo mismo que antes, incluidos los avisos `Warning:` en la salida de error.

Una nota se serializa como `{id, title, kind, path, tags}`: `id` vale `null` si el frontmatter no declara ninguno y `path` es la ruta relativa a la raíz de notas, con `/` como separador. Todas las respuestas llevan `warnings` en el nivel superior, así que un cliente ve los destinos que faltan o son ambiguos en un solo sitio. Con `--json` no se escribe ninguna línea `Warning:`; los errores de resolución siguen saliendo en la salida de error con el mismo código de salida que el modo de texto. Una raíz de notas ausente o que no es un directorio también es un fallo en este modo: no se imprime ningún objeto en la salida estándar, el mensaje sale en la salida de error y el código de salida no es cero.

| Comando | Respuesta |
| --- | --- |
| `check` | `{notes, relationships, warnings}`, con los mismos recuentos que el texto |
| `list`, `search`, `shared` | `{notes, warnings}` |
| `show` | los campos de la nota, `source` con el Markdown original, `links` con los destinos `[[...]]` del cuerpo y `frontmatter` con todas las claves del bloque, modeladas o no |
| `graph` | `{edges, warnings}`, y cada arista es `{source, predicate, target}` con notas en los dos extremos |
| `backlinks` | `{backlinks, warnings}`, y cada entrada es `{source, predicate}`: la nota que apunta y la relación con la que lo hace |
| `rename` | la nota en la forma de `show` más `previous_path` (la ruta que tenía), `rewritten` y `rewritten_paths` (las notas reescritas) y `broken_links` |
| `delete` | `{path, trashed, warnings}`, con la ruta que tenía la nota y la de la papelera relativa al vault |
| `tree` | `{entries, warnings}`, y cada entrada es `{kind, path}`: `folder`, `note` o `file` (un adjunto —un archivo que no es Markdown, con la extensión que sea o sin ella—), con la ruta relativa a la raíz de notas, ordenada por ruta |
| `new-note` | la nota en la forma de `show`, porque el archivo acaba de escribirse y no lleva frontmatter |
| `new-folder` | `{path, warnings}`, con la ruta relativa a la raíz de notas |
| `import-markdown` | `{count, imported}`, con el total y las rutas relativas de los archivos copiados |
| `create-zettel` | la nota creada en la forma de `show`, con el ID final y su path único |
| `move` | `{path, previous_path, links_updated, updated_paths, warnings}`, con la ruta que la entrada tiene ahora, la que tenía, cuántas referencias `[[...]]` se reescribieron y en qué notas |
| `trash` | `{path, trashed, warnings}`, con la ruta que tenía la entrada y el camino absoluto donde la papelera del sistema la dejó |
| `snapshots` | `{path, snapshots, warnings}`, y cada entrada es `{index, timestamp, op}` con el índice (0 la más nueva), la hora y la operación que produjo el snapshot |
| `restore-snapshot` | la nota en la forma de `show`, reescrita entera con los bytes del snapshot restaurado |
| `set-properties` | la nota en la forma de `show`, con el frontmatter que quedó tras el lote (ver más abajo) |
| `graph-all` | `{nodes, predicates, edges, warnings}`, el vault entero sin repetir ninguna nota (ver abajo) |
| `layout` | `{points, nodes, offset, converged, tolerance, movement, seed, millis}`, las posiciones del dibujo |

### El vault entero: `graph-all` y `layout`

`graph` responde una relación con las dos notas enteras en cada extremo, así que un `graph` sin filtro sobre un vault real son decenas de megabytes de los mismos títulos, tipos, rutas y etiquetas escritos una vez por arista. `graph-all` publica el mismo grafo sin repetir nada: una lista plana de notas y una lista de relaciones hechas de números.

```json
{
  "nodes": [
    {"index": 0, "path": "notes/Kotlin.md", "title": "Kotlin", "kind": "Technology"},
    {"index": 1, "path": "notes/Cortex.md", "title": "Cortex", "kind": "Project"}
  ],
  "predicates": ["LINKS", "USES"],
  "edges": [[0, 1, 0], [1, 0, 1]],
  "warnings": []
}
```

Cada nota lleva exactamente lo que el dibujo lee: su sitio en la lista, su ruta, su título y su tipo. Cada relación es un trío `[origen, destino, predicado]`, donde los dos primeros son índices de `nodes` y el tercero un índice de `predicates`: los predicados se escriben una vez y las aristas los referencian. El orden de las notas es el del grafo —la raíz de notas recorrida por nombre de archivo—, así que el índice de un trío significa lo mismo en las dos orillas del protocolo y dos lecturas del mismo vault dan el mismo dibujo.

`layout` calcula las posiciones de ese dibujo en el motor, para que todos los clientes compartan una sola implementación. Sin argumentos hace una simulación completa y publica dónde quedó cada nota:

```sh
./target/debug/onyx -w /tmp/vault --json layout | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["nodes"], d["offset"], d["converged"], d["millis"])'
```

`points` son dos números por nota —`x` e `y` intercalados, en el orden de `graph-all`— dentro del cuadrado unitario. El motor no los normaliza al recuadro del dibujo: normalizar a mitad de una tanda movería la imagen entre dos respuestas que tienen que coincidir, así que el cliente los lleva a su propio espacio (y a su vez `graphModel` los ajusta al recuadro que va a dibujar).

El algoritmo es una simulación de fuerzas de Fruchterman–Reingold en un cuadrado unitario: los enlaces tiran de sus dos extremos con un muelle que descansa a `1,5` veces la separación ideal, cada par de notas dentro de un radio de corte se repele con `k²/d` (`k = 1/√n`), una gravedad débil mantiene la imagen en el recuadro y un enfriamiento lineal limita cuánto puede moverse una nota por iteración. La repulsión se suma sólo sobre las nueve celdas de una rejilla alrededor de cada nota, con el lado de la celda igual al radio de corte, así que cada iteración es lineal en el número de notas y no cuadrática. La rejilla se rellena con un ordenamiento por conteo en orden de nota, de modo que no hay ninguna tabla con orden de iteración propio: la misma semilla y el mismo vault dan siempre el mismo dibujo.

La simulación **termina sola** por dos caminos, y siempre informa por cuál:

* `converged: true` — la última iteración no movió ninguna nota más de `tolerance` (`0.001` por defecto, un píxel en un recuadro de mil), o sea que la imagen dejó de cambiar. `offset` dice en qué iteración pasó.
* `converged: false` — se agotó el presupuesto de iteraciones (`600` por defecto), que es el tope duro que hace que el bucle sea acotado. `offset` es entonces el presupuesto.

`movement` es la mayor distancia que se movió una nota en la última iteración, así que se puede comparar directamente con `tolerance`; `millis` es lo que tardó esa llamada, medido a su alrededor y nunca usado para decidir cuándo parar. Con el enfriamiento por defecto la imagen se asienta unas pocas iteraciones antes del presupuesto; para pedir más refinamiento se sube `--iterations`, y para ver el presupuesto agotarse se pasa `--tolerance 0`.

El protocolo acepta además tandas: `{"cmd": "layout", "seed": 1, "iterations": 100, "budget": 600, "offset": 0, "points": [...]}` devuelve las posiciones tras cien iteraciones y el `offset` alcanzado, y una segunda petición con `offset` igual a ese número y `points` igual a lo recibido continúa donde quedó. El enfriamiento es función del `offset`, no de la llamada, así que dos tandas de cien iteraciones dan exactamente el mismo dibujo que una sola de doscientas. Eso es lo que permite a una vista mostrar progreso y dibujar el grafo mientras se acomoda, en vez de esperar en bloque.

Defectos conocidos de la simulación, medidos y no supuestos: una imagen grande no llega al equilibrio de fuerzas —queda tensión interna congelada por el enfriamiento— y el criterio de parada es por lo tanto el movimiento, no el equilibrio; y `LayoutResponse.movement` mide lo que se movió, no la fuerza que queda, precisamente porque la fuerza que queda nunca llega a cero en un grafo real.

Los comandos `tree`, `new-note`, `new-folder`, `move` y `trash` existen en las dos superficies: como subcomandos de la CLI y en el protocolo (ver [La estructura del vault](#la-estructura-del-vault-tree-new-note-new-folder-move-y-trash)). Los comandos del protocolo que quedan sin subcomando (`create`, `create-zettel`, `set-body`, `set-property`, `set-starred`, `import-markdown`, `zk-prefixer-config` y `set-zk-prefixer-config`) se piden por `serve` o por `Session`.

```sh
./target/debug/onyx -w examples/profile-tailors --notes-root notes --json check
./target/debug/onyx -w examples/profile-tailors --notes-root notes --json graph --predicate USES | python3 -m json.tool
./target/debug/onyx -w examples/profile-tailors --notes-root notes --json shared "Profile Tailors" Cortex --predicate USES --type Technology
./target/debug/onyx -w examples/profile-tailors --notes-root notes --json show "Profile Tailors"
```

`check` sigue devolviendo un código de error cuando hay avisos, aunque los publique dentro del JSON.

### El frontmatter completo en `show`

`show` añade el campo `frontmatter`: un objeto con **todas** las claves del bloque, las modele el motor o no, cada una con su nombre original (`type`, no `kind`) y ordenadas por clave, de modo que el panel de propiedades se dibuja siempre igual. Los campos `id`, `title`, `kind`, `path` y `tags` conservan su significado. `starred` también aparece como campo propio, pero representa el estado del manifiesto del vault, no una clave YAML.

```json
{
  "id": "profile-tailors",
  "title": "Profile Tailors",
  "kind": "Project",
  "path": "profile.md",
  "tags": ["saas"],
  "starred": false,
  "source": "---\nid: profile-tailors\n...",
  "links": [],
  "frontmatter": {
    "author": "Alguien",
    "id": "profile-tailors",
    "published": "2024-01-02",
    "tags": ["saas"],
    "title": "Profile Tailors",
    "type": "Project",
    "weight": 7
  },
  "warnings": []
}
```

Los valores conservan la forma que tienen en el YAML: una cadena sigue siendo una cadena, un entero no se convierte en decimal, y las listas y los mapas anidados llegan como listas y objetos JSON anidados. Una nota sin frontmatter publica `{}`, nunca `null`, así que el panel puede dibujar una tabla vacía sin distinguir los dos casos. Ningún otro payload lleva este campo; la respuesta de `set-body` lo incluye porque tiene exactamente la misma forma que `show`, y también lo publican el protocolo, la ABI de C y JNI sin código extra, porque las tres superficies comparten el mismo constructor de payload.

Dos claves repetidas en el mismo bloque invalidan el bloque entero, como antes: la nota no se carga y `check` informa `duplicate mapping key` con la línea del archivo.

### Favoritos del vault

`starred` aparece en los objetos de nota de `list`, `search`, `graph`, backlinks y `show`. El motor obtiene el valor de `.onyx/starred.json`, un arreglo JSON de rutas relativas a la raíz de notas. Ordena las rutas de forma estable y no modifica los archivos Markdown. Una clave YAML llamada `starred` sigue siendo un dato de frontmatter y no cambia el estado de favorito.

El protocolo usa `set-starred` para marcar o desmarcar una nota; la respuesta tiene la misma forma que `show`:

```json
{"id":42,"cmd":"set-starred","note":"Profile Tailors","starred":true}
```

El motor actualiza las rutas del manifiesto al renombrar o mover notas y carpetas, y elimina las referencias cuando una nota o carpeta pasa a Trash.

### Importar archivos Markdown

`import-markdown` copia archivos `.md` desde un archivo individual, una carpeta o un ZIP. Para una carpeta, busca de forma recursiva; para ZIP, conserva las rutas internas seguras. Ignora archivos que no sean Markdown y rutas ocultas. No convierte el formato de las notas.

```json
{"id":43,"cmd":"import-markdown","source":"/Users/me/Export","destination":"Imported"}
```

`destination` es opcional; una cadena vacía importa en la raíz de notas. El motor rechaza el lote completo si una ruta ya existe, si el origen está dentro del vault, si el archivo no es UTF-8 o si un ZIP contiene una ruta insegura. No reemplaza ni modifica archivos existentes. La respuesta enumera los paths copiados; el límite es 20.000 archivos, 32 MiB por archivo y 256 MiB en total.

### ZK Prefixer

ZK Prefixer usa un formato de fecha para formar el prefijo del nombre de una nota. El default es `YYYYMMDDHHmm`; si ese path ya existe, el cliente añade `-1`, `-2` y así sucesivamente. Una plantilla Markdown es opcional y se expande con el mismo prefijo como título. El formato y la plantilla se guardan por vault en `.onyx/zk-prefixer.json`.

```json
{"id":44,"cmd":"zk-prefixer-config"}
{"id":45,"cmd":"set-zk-prefixer-config","format":"YYYYMMDD-HHmmss","template":"Templates/Zettel.md"}
{"id":46,"cmd":"create-zettel","prefix":"202612121329","body":"Created 202612121329.\n"}
```

`template` puede ser `null`; los formatos vacíos, separadores de ruta, caracteres de control y plantillas que no sean paths Markdown relativos se rechazan. El ZK Prefixer conserva las notas existentes y usa el mismo `create` sin sobrescritura.

## Editar el cuerpo de una nota

`set-body` escribe el cuerpo de una nota ya existente. El frontmatter se conserva byte a byte, incluidas las claves que el motor no modela:

```sh
printf 'Cuerpo nuevo.\n' | ./target/debug/onyx -w /tmp/onyx-demo set-body "Mi proyecto"
```

`set-body` lee el cuerpo nuevo de la entrada estándar e imprime la ruta relativa de la nota escrita. Es la ruta que evita perder `status`, `aliases` o cualquier otra clave que el motor no interprete: nunca se reconstruye el archivo a partir del modelo, solo se sustituye lo que sigue al bloque de frontmatter.

## Renombrar y borrar notas

`rename` hace lo que hace Obsidian: el archivo pasa a llamarse como el título nuevo, la clave `title` lo sigue si la nota tiene una, y **todos los enlaces que apuntaban a la nota se reescriben**. La escritura de cada archivo es atómica. Imprime la ruta relativa que la nota tiene ahora.

```sh
./target/debug/onyx -w /tmp/onyx-demo rename "Mi proyecto" "Mi primer proyecto"
# Mi primer proyecto.md
```

El nombre nuevo sigue la misma regla que `new`, y nunca pisa un archivo que ya exista: `Kotlin JVM.md` pasa a `Kotlin JVM 1.md` si el primero está ocupado. El nombre se resuelve dentro de la carpeta de la nota, así que un renombrado nunca la mueve de sitio. El `id` no cambia nunca: sigue siendo la referencia estable que el frontmatter guarda.

Los enlaces que se reescriben son los que **resolvían a esta nota antes del renombrado**, en el cuerpo y en el `target` de las `relations` del frontmatter, en cualquiera de sus formas: `[[Kotlin]]`, `[[Kotlin|el lenguaje]]` (el alias se conserva), `[[Kotlin#Uso]]` y `[[Kotlin^bloque]]` (el sufijo se conserva), y también cuando el destino es una ruta o el nombre del archivo sin extensión (`[[tech/Kotlin]]` pasa a `[[tech/Kotlin JVM]]`). Un `[[Kotlin]]` que apuntaba a otra nota, o que ya estaba roto, no se toca: solo cambia lo que resolvía aquí. Los enlaces se editan como texto, nunca reconstruyendo el documento, así que las claves que el motor no modela, los finales de línea (incluido CRLF) y el formato del cuerpo quedan byte a byte como estaban. Los `[[enlaces]]` dentro de un bloque de código o entre acentos graves tampoco se tocan, igual que en el grafo.

El renombrado escribe primero el archivo movido y después las notas que lo enlazan. Si una escritura falla, se detiene y responde con la lista exacta de lo que sí cambió y lo que no, para que un renombrado a medias nunca sea silencioso:

```
Error: Rename stopped: Permission denied (os error 13). The note is Kotlin JVM.md (was k1.md). Changed: Kotlin JVM.md; not changed: cortex.md, profile.md
```

Una nota sin `title` en el frontmatter no recibe la clave: su título es el nombre del archivo, que es justo lo que el renombrado cambia, así que el archivo se mueve y su bloque queda intacto. Una nota nombrada con un uuid sigue funcionando sin tocarla y gana un nombre propio la primera vez que se renombra. Un título vacío se rechaza con `Error: A note needs a title`, uno sin letras ni números con `Error: A note title needs a letter or a number` y uno que empieza por un punto con `Error: A note title cannot begin with a dot: ...`, la misma regla que aplica `new`; en todos los casos no se escribe nada.

`broken_links` sigue existiendo y cuenta las notas que tienen un enlace al nombre nuevo que aun así no resuelve —una ambigüedad con otra nota, por ejemplo—; cuando el renombrado puede reescribirlo todo vale `0`, y en la CLI el aviso `Warning: ...` solo aparece si no lo es.

`delete` **nunca borra una nota**: mueve el archivo a `<vault>/.trash/<timestamp>-<ruta relativa>` y conserva sus bytes intactos. La ruta relativa se mantiene, así que dos notas con el mismo nombre de archivo en carpetas distintas no colisionan, y el sello de tiempo (UTC, `AAAA-MM-DDTHHMMSS`) separa dos borrados de la misma ruta. La papelera vive en el vault, no en la raíz de notas: con `--notes-root notes`, un borrado acaba en `<workspace>/.trash/...` y la raíz de notas no guarda copia. El movimiento es un `rename` del sistema de archivos, nunca una copia, así que si falla la nota original sigue donde estaba y el comando termina con error. `delete` imprime la ruta de la papelera relativa al vault:

```sh
./target/debug/onyx -w /tmp/onyx-demo delete "Mi primer proyecto"
# .trash/2026-06-01T120000-Mi primer proyecto.md
```

Se rechazan las rutas que se salen de la raíz de notas y una raíz de notas que quede fuera del vault, porque mover una nota a un vault del que no salió no es un borrado. Con `--json`, los dos comandos publican el mismo objeto que el protocolo (ver más abajo).

## La estructura del vault: `tree`, `new-note`, `new-folder`, `move` y `trash`

Estos cinco comandos gestionan la jerarquía del vault por ruta, igual que el explorador de archivos de Obsidian, y existen en la CLI y en el protocolo. Las rutas que piden y contestan son relativas a la raíz de notas, con `/` como separador, y siguen las mismas reglas que el resto del motor: una ruta que se sale de la raíz de notas, que trepa con `.` o `..`, que lleva un componente oculto —todo lo que empieza por punto es invisible para el indexador— o que lleva un carácter de control se rechaza antes de tocar nada.

`tree` devuelve la estructura completa: carpetas, notas Markdown y adjuntos, recursivamente, como una lista plana ordenada por ruta. Los adjuntos son los archivos que no son Markdown —cualquier extensión, y también un archivo sin extensión— y viajan como `kind: "file"`; el Markdown es siempre `note`, sin distinguir mayúsculas en la extensión, y los adjuntos no son notas: no entran en el grafo ni en las listas de notas. Una carpeta vacía forma parte de la estructura —es una carpeta donde se puede crear una nota—; las entradas ocultas, la papelera `.trash` y los enlaces simbólicos —que ni se listan ni se recorren— no lo son, exactamente igual que el indexador ve el vault:

```sh
./target/debug/onyx -w /tmp/onyx-demo tree
# note  kotlin.md
# folder  projects
# note  projects/plan.md
# file  projects/img.png

./target/debug/onyx -w /tmp/onyx-demo --json tree
```

```json
{"entries": [{"kind": "folder", "path": "projects"}, {"kind": "note", "path": "kotlin.md"}, {"kind": "file", "path": "projects/img.png"}], "warnings": []}
```

`new-note <ruta>` crea una nota Markdown vacía en la ruta pedida y crea las carpetas que falten por el camino. Nada se inventa para ella: es un archivo vacío, sin título y sin frontmatter, así que su título es el nombre del archivo. Una ruta que un archivo ya ocupa se rechaza, y nada se sobrescribe nunca. La ruta tiene que acabar en `.md`.

`new-folder <ruta>` crea la carpeta pedida, también creando las de arriba, y rechaza una ruta que un archivo o una carpeta ya ocupen.

`move <ruta> <ruta-nueva>` mueve o renombra una nota o una carpeta —con todo lo que cuelga de ella— a la ruta nueva. El movimiento es un `rename` del sistema de archivos, nunca una copia: los bytes de cada archivo que se mueve son exactamente los que eran, frontmatter incluido. Una ruta destino que ya esté ocupada se rechaza, y también una destino fuera de la raíz de notas; un movimiento que no puede hacerse deja el origen donde estaba. Mover una nota fuera de su carpeta deja la carpeta en el sitio, como carpeta vacía.

Como el `rename` de Obsidian (`fileManager.renameFile`), el movimiento reescribe cada `[[wikilink]]` que resolvía a una de las notas que se movieron, en la nota que lo escribió, de modo que los enlaces siguen apuntando a la nota después del cambio. La reescritura es la misma edición de texto que hace `rename`: sólo cambia el nombre dentro de los corchetes —la forma `[[ruta]]`, la forma `[[ruta|alias]]` y la forma con `.md` conservan la suya—, los bloques de código cercado y el código en línea se dejan como estaban, y todo lo demás de la nota que apunta, frontmatter incluido, queda byte a byte como era. Una referencia que sigue nombrando a su nota sin reescribirse —una que dice el título, o el nombre del archivo de una nota que no cambia de nombre— no se toca, y tampoco una que apuntaba a otra nota o a ninguna. Si la nota se movió dentro de una carpeta movida, se reescribe en el sitio al que llegó. En el modo de texto el comando imprime `Updated N links in M notes.` cuando la reescritura tocó alguna nota; con `--json` y en el protocolo el recuento viaja en `links_updated` y las notas reescritas, con la ruta que tienen ahora, en `updated_paths`.

Si la reescritura de los enlaces se corta a mitad —un fallo de escritura, por ejemplo— el error lo dice: `Move stopped: …`, con las notas ya reescritas y las que quedaron como estaban, y el subárbol movido se queda donde el movimiento lo puso.

`trash <ruta>` manda una nota o una carpeta a la papelera del sistema operativo, nunca a un borrado permanente. En macOS el archivo se manda en el propio proceso por `NSFileManager trashItemAtURL:resultingItemURL:error:`, y el comando imprime el camino absoluto donde la papelera lo dejó. En plataformas sin papelera del sistema el pedido se rechaza con `Error: Cannot move ... to the OS trash: this platform has no OS trash, and Onyx never deletes a note permanently`, y el archivo queda exactamente donde estaba: Onyx nunca borra una nota permanentemente. La papelera del vault que usa `delete` (`.trash`, dentro del vault) es otra cosa: `trash` manda el archivo fuera del vault, así que desaparece del árbol, del grafo y de la búsqueda en la misma respuesta.

Tras cada operación que toca el disco —crear, mover, mandar a la papelera— el índice se invalida y el vault se releen, así que la siguiente consulta (`list`, `tree`, `backlinks`) ve el vault como quedó. El frontmatter de las notas que la operación toca queda byte a byte como estaba; en `move`, además, las notas cuyos enlaces siguen a la que se movió sólo cambian en los bytes del enlace, exactamente como en `rename`.

## Recuperación de archivos: snapshots de cada escritura

Como el plugin `file-recovery` de Obsidian, el motor guarda una copia del contenido que cada escritura reemplaza, en una carpeta oculta dentro del vault: `<vault>/.onyx/snapshots/`. Como la papelera, vive en el vault y no en la raíz de notas, así que sobrevive donde el vault se sincronice; y como es una ruta oculta —todo lo que empieza por punto— el indexador nunca la lee: los snapshots no son notas, no entran en `list`, `search`, `graph` ni `tree`, y los recuentos de `check` no se mueven por ellos.

La estructura del almacén es un directorio por nota, que refleja la ruta relativa de la nota, y dentro de él dos archivos por snapshot: el contenido completo de la nota —frontmatter incluido— tal como estaba, y un manifiesto con la ruta de la nota, la hora y la operación que lo produjo:

```text
<vault>/.onyx/snapshots/langs/kotlin.md/
  0001796848149062-set-body.md        ← el contenido completo que la escritura reemplazó
  0001796848149062-set-body.json      ← {"path":"langs/kotlin.md","timestamp":"2026-...Z","op":"set-body"}
```

El nombre lleva la hora en milisegundos desde la época, rellenada a cero y adelantada de milisegundo en milisegundo hasta que el nombre esté libre, así que los archivos se ordenan alfabéticamente exactamente en el orden en que se tomaron. Un snapshot nunca se reescribe: se añade, y se podan los enteros, del más viejo al más nuevo.

Toma un snapshot cada escritura que hace el motor, siempre del contenido **anterior** —lo que la operación está a punto de reemplazar—, con la operación que lo produjo en el nombre y en el manifiesto:

| Operación | Qué se guarda |
| --- | --- |
| `set-body`, `set-property`, `set-properties` | el contenido antes de la escritura; un lote que no cambia nada —una no-op— no escribe ni snapshot |
| `new-note` | el estado vacío con el que la nota nace: no había contenido anterior que reemplazar, así que su primer snapshot es su acta de creación |
| `move` | cada nota que se movió, guardada en la ruta a la que llegó, y cada nota cuyos enlaces se reescribieron, guardada en la suya — antes de reescribir un byte |
| `rename` | la nota renombrada, en el nombre que tiene ahora, y cada nota reescrita, en la suya |
| `delete` | la nota antes de que su archivo entre en `.trash` |
| `trash` | cada nota que la papelera del sistema se lleva —la de una carpeta movida es una por nota—; un `trash` rechazado no guarda nada, porque nada salió |
| `restore-snapshot` | la propia restauración es una escritura: guarda primero lo que reemplaza, exactamente como un `set-body` |

Cada nota guarda como máximo **50 snapshots** (`MAX_SNAPSHOTS_PER_NOTE`); cada snapshot nuevo poda el más viejo de los que pasen de ese tope. Si una escritura no puede guardar su snapshot —un disco lleno, por ejemplo— la escritura se rechaza y la nota queda tal como estaba: nunca se pierde el contenido anterior por escribir encima.

`snapshots <nota>` lista la historia de una nota, de la más nueva a la más vieja, con el índice (0 es la más nueva), la hora y la operación de cada snapshot; sin snapshots contesta una lista vacía, no un error:

```sh
./target/debug/onyx -w /tmp/onyx-demo snapshots "Mi proyecto"
# 0  2026-07-13T10:15:30.123Z  set-body
# 1  2026-07-13T10:14:02.456Z  new-note

./target/debug/onyx -w /tmp/onyx-demo --json snapshots "Mi proyecto"
```

```json
{"path": "Mi proyecto.md", "snapshots": [{"index": 0, "timestamp": "2026-07-13T10:15:30.123Z", "op": "set-body"}], "warnings": []}
```

`restore-snapshot <nota> <índice>` restaura un snapshot: reescribe el archivo **entero** con los bytes del snapshot, frontmatter incluido. Es la diferencia con `set-body`, que conserva el frontmatter que la nota tiene ahora: un snapshot guarda el contenido completo que la nota tenía, y restaurarlo devuelve exactamente esos bytes, sea cual sea el frontmatter que haya ganado o perdido desde entonces. La restauración pasa por el camino normal de escritura, así que el contenido que reemplaza se guarda antes como un snapshot más (`op: "restore-snapshot"`), y siempre se puede volver atrás. Imprime la ruta de la nota; con `--json` y en el protocolo responde la nota en la misma forma que `show`. Un índice sin snapshot se rechaza y el archivo queda como estaba.

```sh
./target/debug/onyx -w /tmp/onyx-demo restore-snapshot "Mi proyecto" 0
# Mi proyecto.md
```

Borrar o mover el almacén oculto está rechazado por la misma regla que rechaza cualquier entrada oculta: `trash .onyx/snapshots` falla con `A vault path cannot hold a hidden component…`, `move` lo rechaza igual y `delete` no lo encuentra porque el grafo nunca lo indexó. Nada de esto toca el almacén.

## Servidor local

El comando `set-body` también existe en el protocolo. Escribe el cuerpo y responde con la nota tal como queda, con la misma forma que `show`, de modo que un cliente no necesita una segunda petición después de guardar:

```json
{"id": 7, "cmd": "set-body", "note": "Mi proyecto", "body": "Cuerpo nuevo.\n"}
```

Tras guardar, la caché de esa nota se invalida antes de reindexar, así que una reescritura del mismo tamaño jamás devuelve el contenido que se acaba de sustituir. Si la nota no existe o falta `body`, la respuesta es `ok: false` con el motivo y el archivo no se toca.

### Editar una propiedad del frontmatter

`set-property` escribe o borra **una** clave del frontmatter:

```json
{"id": 11, "cmd": "set-property", "note": "Mi proyecto", "key": "status", "value": "active"}
{"id": 12, "cmd": "set-property", "note": "Mi proyecto", "key": "status", "remove": true}
```

La petición nombra una de dos cosas, nunca las dos: `value`, que se escribe, o `remove: true`, que borra esa entrada. El bloque se edita como texto sobre el tramo de esa única entrada, nunca reconstruyendo el documento, así que las demás claves, su orden, sus comentarios, sus comillas, los finales de línea (incluido CRLF) y el cuerpo quedan byte a byte como estaban. Una clave que no existe se añade al final del bloque, y una nota sin frontmatter gana el bloque mínimo que la puede contener. Un borrado que quita una clave que la nota no tiene no reescribe el archivo.

El tipo JSON que se envía es el tipo YAML que queda en el archivo, y nada se adivina por el aspecto del texto: una cadena sigue siendo cadena —se entrecomilla cuando YAML la leería de otro modo, así que `"7"`, `"true"` y `"2024-01-02"` no se convierten en número, booleano ni fecha—, un número sigue siendo número y un booleano, booleano. Una lista se escribe en una sola línea, en estilo flujo (`tags: [a, b]`), y cada elemento se entrecomilla solo si lo necesita. Un valor que no sea cadena, número, booleano o una lista de esos se rechaza.

Se rechazan con `ok: false` y sin tocar el archivo: una clave vacía (`A property needs a key`), la clave `id` (`The id of a note cannot be changed from its properties: its vault refers to the note by it`), una clave con una comilla doble, una barra invertida o un carácter de control, un valor de un tipo no admitido, una petición con `value` y `remove` a la vez, y un bloque que no puede recibir la edición, como un mapeo en estilo flujo. Antes de escribir, la reescritura se vuelve a leer y tiene que contener la clave con el valor pedido: si no, se rechaza en lugar de dejar una nota que el motor no podría volver a leer.

La respuesta es la nota tal como queda, con la misma forma que `show`, con `source` y `frontmatter` incluidos, de modo que un cliente no necesita una segunda petición. La caché de esa nota se invalida antes de reindexar, así que la respuesta nunca es el bloque que la edición acaba de sustituir.

### Editar varias propiedades a la vez: `set-properties`

`set-properties` aplica un lote de operaciones al frontmatter en **una sola escritura atómica**, sin tocar el cuerpo ni un byte de las claves que el lote no nombra. Existe en las dos superficies: como subcomando de la CLI y en el protocolo, y `--json` publica el mismo payload en las dos.

En el protocolo, `ops` es un array de operaciones, cada una un objeto que nombra exactamente una de `set`, `remove` o `rename`:

```json
{"id": 13, "cmd": "set-properties", "note": "Mi proyecto", "ops": [
  {"set": "status", "value": "done"},
  {"set": "areas", "value": ["perfiles", "saas"]},
  {"set": "weight", "value": 7},
  {"set": "draft", "value": false},
  {"remove": "legacy"},
  {"rename": "autor", "to": "author"}
]}
```

En la CLI, las mismas tres clases de operación son banderas repetibles. El orden en que se aplican es fijo: primero todos los `--set`, después todos los `--remove`, después todos los `--rename`:

```sh
./target/debug/onyx -w /tmp/onyx-demo set-properties "Mi proyecto" \
  --set 'status=done' --set 'weight=7' --set 'draft=true' \
  --set 'areas=["perfiles","saas"]' \
  --remove legacy --rename autor=author
# Mi proyecto.md
```

El valor de un `--set` es JSON cuando el texto se puede leer como un valor JSON y una cadena literal en caso contrario: `7` es un número, `true` un booleano, `["a","b"]` una lista, y `activo` o `2024-01-02` cadenas. Cuando un valor tendría que leerse como otra cosa, se escribe entrecomillado: `--set 'code="7"'` escribe la cadena `"7"`, nunca el número. Las listas tienen que ser arrays JSON.

Las reglas de serialización son las propiedades de Obsidian: una cadena se escribe sin comillas cuando es un escalar simple y entrecomillada cuando YAML la leería de otro modo —`"7"`, `"true"`, `"2024-01-02"`, un valor con dos puntos o con un indicador al principio—, un número y un booleano van sin comillas (`true`/`false`), y una lista se escribe en estilo bloque:

```yaml
areas:
  - perfiles
  - "a: b"
```

La única excepción es una lista vacía, que se escribe en estilo flujo —`key: []`— porque una lista de bloque sin elementos es lo que YAML lee de vuelta como un nulo. El tipo JSON que se envía es el tipo YAML que queda en el archivo, y nada se adivina por el aspecto del texto.

El bloque se edita como texto sobre el tramo de cada entrada, nunca reconstruyendo el documento: las claves que el lote no nombra conservan su orden, sus comentarios, sus comillas y su ortografía, los finales de línea (incluido CRLF) se quedan como estaban y el cuerpo sigue intacto. Un `set` sustituye las líneas que su clave posee o añade la clave al final del bloque cuando es nueva; un borrado se lleva la entrada y nada más; un renombrado sustituye la clave en la línea de la entrada y conserva los bytes del valor tal como estaban, comillas incluidas. Una nota sin frontmatter gana el bloque mínimo que puede contener el lote, y el resto del archivo queda donde estaba.

Un lote que no cambia nada —poner el valor que la clave ya tiene, borrar una clave que no existe— responde como éxito sin reescribir el archivo. Poner un valor que la clave ya tiene pero con otra ortografía (sin las comillas que tenía, por ejemplo) es un éxito de valor idéntico pero un cambio de bytes: la entrada se reescribe con la ortografía propia del motor.

Se rechazan con `ok: false` (o un código de salida distinto de cero en la CLI) y sin tocar el archivo: un valor que no sea cadena, número, booleano o lista de esos, una operación que no nombre exactamente una de `set`, `remove` o `rename`, un `set` sin `value`, un `rename` sin `to`, renombrar una clave que la nota no tiene (`Cannot rename "x": the note has no such key`), renombrar sobre una clave que ya existe —la que ya estaba en el bloque o la que una operación anterior del mismo lote acaba de crear— (`Cannot rename "x" to "y": the note already has a "y" key`), y las mismas claves que rechaza `set-property`: vacía, con comilla, barra invertida o carácter de control, o la clave `id`. Antes de escribir, la reescritura se vuelve a leer y tiene que contener cada clave con el valor pedido, cada borrada ausente y cada renombrada bajo su nombre nuevo; si no, se rechaza en lugar de dejar una nota que el motor no podría volver a leer. Las operaciones se aplican en orden: una operación posterior ve el resultado de las anteriores, así que un `set` y después un `rename` de esa misma clave se encadenan en el mismo lote, y el rechazo de una operación a mitad del lote no escribe nada.

Dos claves repetidas en el mismo bloque invalidan el bloque entero, igual que en la lectura: la nota no se indexa y ninguna superficie puede alcanzarla para editarla, así que el motor nunca tiene que elegir entre duplicados.

`rename` mueve el archivo, actualiza su `title` y reescribe los enlaces que apuntaban a la nota, y responde con la nota en la misma forma que `show` más lo que cambió a su alrededor:

```json
{"id": 9, "cmd": "rename", "note": "Mi proyecto", "title": "Mi primer proyecto"}
```

```json
{"id": 9, "ok": true, "result": {"id": "mi-proyecto", "title": "Mi primer proyecto", "kind": "Project",
  "path": "Mi primer proyecto.md", "previous_path": "Mi proyecto.md", "tags": ["backend"],
  "source": "---\nid: mi-proyecto\n...", "links": [], "frontmatter": {},
  "rewritten": 2, "rewritten_paths": ["cortex.md", "profile.md"], "broken_links": 0, "warnings": []}}
```

La respuesta publica `id`, `title`, `kind`, `path`, `tags`, `source`, `links`, `frontmatter`, `previous_path`, `rewritten`, `rewritten_paths`, `broken_links` y `warnings`, leídos del archivo que se acaba de escribir. `previous_path` es la ruta que la nota tenía, que es la que un cliente todavía tiene abierta en una pestaña; `rewritten` y `rewritten_paths` son las **otras** notas cuyo texto cambió para seguir al nombre nuevo, ordenadas por ruta; `broken_links` cuenta las notas con un enlace al nombre nuevo que aun así no resuelve. Un título vacío, una nota que no existe o una escritura que falló a medias responden `ok: false` con el motivo y, en el último caso, la lista de archivos cambiados y no cambiados.

`delete` mueve la nota a `<vault>/.trash` y responde con lo que se movió:

```json
{"id": 10, "cmd": "delete", "note": "Mi primer proyecto"}
```

```json
{"id": 10, "ok": true, "result": {"path": "Mi proyecto.md", "trashed": ".trash/2026-06-01T120000-Mi proyecto.md", "warnings": []}}
```

El archivo conserva sus bytes; solo cambia de sitio. La nota desaparece del árbol, del grafo y de la búsqueda en la misma respuesta, porque la papelera es un directorio oculto que el indexador nunca lee. Una nota que no existe o una ruta que se sale del vault responden `ok: false` y nada se mueve.

`create` hace por el protocolo lo mismo que `new` por la línea de comandos: crea la nota en la raíz de notas, con el mismo nombre de archivo y la misma escritura atómica, y responde con la nota en la misma forma que `show`, de modo que un cliente no necesita una segunda petición después de crearla. `title` es obligatorio; `type` es opcional y vale `Note` cuando falta; `tags` es un array de cadenas y `body` es opcional:

```json
{"id": 8, "cmd": "create", "title": "Mi proyecto", "type": "Project", "tags": ["backend"], "body": "Prototipo local.\n"}
```

Un título vacío, un título que no deja nada con lo que nombrar el archivo, un título que empieza por un punto, un `type` en blanco, unos `tags` que no son un array de cadenas o una petición sin `title` responden `ok: false` con el motivo y no crean ningún archivo. Un título repetido no es un problema: la segunda nota se llama `<nombre> 1.md` en vez de pisar a la primera, así que dos notas pueden llamarse igual y cada una conserva su propia ruta. La respuesta es el archivo que acaba de escribirse — `id`, `title`, `kind`, `path`, `tags`, `source`, `links`, `frontmatter` y `warnings` —, no una suposición de lo que contendrá.

### La estructura del vault por el protocolo

Los cinco comandos de estructura del vault están en el protocolo, con el mismo payload que `--json` publica en la CLI:

```json
{"id": 21, "cmd": "tree"}
```

```json
{"id": 21, "ok": true, "result": {"entries": [{"kind": "folder", "path": "projects"},
  {"kind": "note", "path": "projects/plan.md"}, {"kind": "file", "path": "projects/img.png"}], "warnings": []}}
```

`new-note` crea la nota vacía —creando sus carpetas— y responde con ella en la misma forma que `show`, así que el cliente no necesita una segunda petición después de crearla; `new-folder` responde `{path, warnings}`:

```json
{"id": 22, "cmd": "new-note", "path": "projects/ideas/hoy.md"}
{"id": 23, "cmd": "new-folder", "path": "projects/archive"}
```

`move` mueve la nota o la carpeta —con su subárbol— y responde con `{path, previous_path, links_updated, updated_paths, warnings}`:

```json
{"id": 24, "cmd": "move", "path": "projects/plan.md", "new_path": "projects/archive/plan.md"}
```

```json
{"id": 24, "ok": true, "result": {"path": "projects/archive/plan.md", "previous_path": "projects/plan.md", "links_updated": 2, "updated_paths": ["reader.md"], "warnings": []}}
```

`links_updated` cuenta las referencias `[[...]]` que se reescribieron para que siguieran resolviendo a lo que se movió, y `updated_paths` lista las notas reescritas, ordenadas, con la ruta relativa a la raíz de notas que tienen ahora —una nota dentro del subárbol movido aparece donde llegó. Un movimiento sobre la ruta que la entrada ya tiene responde con los contadores a cero y no toca nada.

`trash` manda la nota o la carpeta a la papelera del sistema operativo y responde con `{path, trashed, warnings}`, donde `trashed` es el camino absoluto donde la papelera lo dejó. En macOS la papelera del sistema se usa en el propio proceso; en una plataforma sin papelera la respuesta es `ok: false` con el motivo —Onyx nunca borra permanentemente— y nada se mueve.

```json
{"id": 25, "cmd": "trash", "path": "projects/archive/plan.md"}
```

Una ruta que trepa fuera de la raíz de notas, que lleva un componente oculto o de control, que no acaba en `.md` para `new-note`, o un destino ya ocupado para `new-note`, `new-folder` y `move` responden `ok: false` con el motivo y no tocan nada.


`onyx serve` atiende un cliente de escritorio sin volver a leer el espacio en cada consulta. El proceso vive hasta que se cierra su entrada estándar y entonces termina con código 0. El protocolo es JSON por líneas: cada línea de la entrada es una petición y genera exactamente una línea de respuesta, en el mismo orden. Por la salida estándar solo salen respuestas; los diagnósticos van a la salida de error.

La raíz de notas se valida al arrancar, antes de leer la primera petición. Si no existe o no es un directorio, el proceso termina con un código de salida distinto de cero y el mensaje en la salida de error, sin responder nada por la salida estándar: es un fallo de configuración, no un vault vacío.

```sh
./target/debug/onyx -w examples/profile-tailors --notes-root notes serve
```

Una petición es un objeto con `id`, `cmd` y los parámetros del comando: `query`, para `search` y `global-search`; `note`, para `show`, `graph`, `backlinks`, `rename`, `delete`, `snapshots` y `restore-snapshot`; `index`, además, para `restore-snapshot`; `path`, para `new-note`, `new-folder`, `move` y `trash`; `path` y `new_path`, para `move`; `left` y `right`, para `shared`; `title`, `type`, `tags` y `body`, para `create`; `title`, además, para `rename`; y `type`, `predicate` y `direction`, como filtros opcionales. El campo `id` admite cualquier valor JSON y se devuelve sin cambios, para que el cliente pueda emparejar cada respuesta con su petición:

```json
{"id": 7, "cmd": "graph", "note": "Kotlin", "direction": "incoming"}
{"id": "siguiente", "cmd": "search", "query": "prototipo", "type": "Project"}
```

`global-search` es una búsqueda distinta del selector rápido `search`: su consulta admite términos literales y los operadores `file:`, `path:`, `content:`, `tag:` y `line:`. Varias condiciones se combinan con AND y no distinguen mayúsculas; se pueden entrecomillar valores con espacios. Los términos sin operador buscan en título, ruta y cuerpo Markdown. `file:` limita la coincidencia al nombre del archivo, `path:` a su ruta relativa, `content:` al cuerpo, `line:` a una línea individual y `tag:` a tags de frontmatter o tags inline fuera de código. Un prefijo que no sea uno de esos operadores se interpreta como texto literal. Las consultas mal formadas responden `ok: false` con un error legible; `search` conserva su contrato anterior.

Los resultados incluyen notas Markdown y adjuntos. Cada entrada lleva `title`, `path`, `type` (`note` o `attachment`) y `snippets`; un resultado de nota puede llevar hasta tres fragmentos con `line` (número 1-based del archivo completo) y el texto de la línea, y un adjunto lleva una lista vacía. `file:` y `path:` buscan en notas y adjuntos; el texto literal también puede coincidir con una ruta de adjunto. `content:`, `tag:` y `line:` se aplican solo a Markdown y el motor nunca lee bytes de adjuntos. La respuesta lleva además `warnings`:

```json
{"id": 26, "cmd": "global-search", "query": "path:\"projects\" tag:#saas line:\"release plan\""}
{"id": 26, "ok": true, "result": {"results": [{"title": "Release plan", "path": "projects/release-plan.md", "type": "note",
  "snippets": [{"line": 5, "text": "Review the release plan."}]}], "warnings": []}}
{"id": 27, "cmd": "global-search", "query": "file:cover.pdf"}
{"id": 27, "ok": true, "result": {"results": [{"title": "cover.pdf", "path": "Attachments/cover.pdf", "type": "attachment", "snippets": []}], "warnings": []}}
```

Una respuesta correcta lleva `ok` en `true` y el mismo `id`: `{"id": 7, "ok": true, "result": {"edges": [...], "warnings": []}}`. El contenido de `result` es el mismo objeto que publica `--json` para ese comando, y `backlinks` devuelve `{backlinks, warnings}`. Un fallo devuelve `ok` en `false` con el mensaje en `error`, por ejemplo `{"id": 7, "ok": false, "error": "Note not found: \"Missing\""}`, y el proceso sigue atendiendo peticiones. Una línea que no es JSON válido se informa con `id` en `null`. A diferencia de la CLI, `check` no falla por avisos: los publica en `result.warnings` dentro de una respuesta correcta.

El proceso guarda cada nota analizada con su ruta, su fecha de modificación y su tamaño. En cada petición recorre la raíz de notas, vuelve a leer solo los archivos nuevos o cambiados, olvida los borrados y reconstruye los índices únicamente si ese conjunto cambió. Cuando nada cambió, la petición no analiza ningún archivo: solo comprueba los metadatos. El límite conocido es que una edición que conserve la fecha de modificación y el tamaño exactos no se ve hasta que el archivo vuelva a cambiar; un borrado o un renombrado sí se reflejan siempre, porque cambian el conjunto de rutas. No hay hilos, temporizadores ni vigilantes de archivos: la actualización ocurre al atender la petición.

```sh
printf '%s\n' '{"id":1,"cmd":"check"}' '{"id":2,"cmd":"backlinks","note":"Kotlin"}' | ./target/debug/onyx -w examples/profile-tailors --notes-root notes serve
```

La primera línea informa de los recuentos y la segunda de las notas que apuntan a Kotlin, las mismas que imprime `onyx -w examples/profile-tailors --notes-root notes backlinks Kotlin`.

## Sesión en proceso

El despachador de `serve` vive en la biblioteca, no en el binario: `onyx_cli::Session` lo
expone para un host que no puede abrir un proceso, como una app móvil. `Session::open`
valida la raíz de notas igual que `serve` al arrancar, y `Session::exchange` recibe una línea
de petición y devuelve la misma línea de respuesta que el proceso escribiría en su salida
estándar. `onyx serve` es ahora un bucle sobre la sesión, así que las dos superficies no
pueden divergir; `tests/session.rs` compara byte a byte la respuesta de la sesión con la del
proceso para el mismo vault.

```rust
use onyx_cli::Session;

let mut session = Session::open(workspace, notes_root)?;
let response = session.exchange(r#"{"id":1,"cmd":"check"}"#);
```

Una petición que no se puede responder devuelve una línea con `ok` en `false` y la sesión
sigue atendiendo la siguiente. El espacio en blanco alrededor de la línea, incluido el salto
de línea final, se ignora.

## ABI de C con sesión

`onyx_session_open(workspace, notes_root)` devuelve un puntero opaco a `OnyxSession` y
`onyx_session_exchange(session, line)` devuelve una línea de respuesta propia, que se libera
con `onyx_string_free`. `onyx_session_close(session)` libera el handle.

- `onyx_session_open` nunca devuelve nulo: si una ruta no se puede leer, o la raíz de notas
  falta o es un archivo, el handle informa el motivo como una línea `ok:false` en sus
  respuestas, así que el host nunca tiene que distinguir un puntero nulo antes de poder
  decir qué falló.
- `onyx_session_exchange` nunca devuelve nulo y nunca libera el handle. Un handle nulo, un
  handle ya cerrado y una línea de petición ilegible se informan también como una línea de
  error del protocolo.
- `onyx_session_close` acepta nulo y tolera una segunda llamada con el mismo handle: el
  handle es una clave de una tabla que posee el motor, no memoria que el host pueda tocar,
  así que solo la primera llamada libera la sesión y un handle ya cerrado solo produce una
  línea de error. Las claves no se reutilizan, así que un handle viejo nunca alcanza una
  sesión abierta después.
- Los intercambios de un mismo handle se serializan y cerrar mientras otro hilo intercambia
  es seguro: el intercambio en curso mantiene la sesión viva hasta responder.
- Ningún panic cruza la frontera: cada punto de entrada lo convierte en una línea de error.

`onyx_summarize` y `onyx_string_free` conservan el contrato que ya tenían.

## JNI para Android

Los puntos de entrada de JNI se compilan solo para Android, con `#[cfg(target_os = "android")]`
y una dependencia de `jni` limitada a ese destino, así que el staticlib de iOS no lleva
ningún símbolo `Java_`. La clase es `com.dallay.onyx.engine.NativeBridge`:

| Método | Símbolo exportado |
| --- | --- |
| `open(workspace: String, notesRoot: String): Long` | `Java_com_dallay_onyx_engine_NativeBridge_open` |
| `exchange(handle: Long, line: String): String` | `Java_com_dallay_onyx_engine_NativeBridge_exchange` |
| `close(handle: Long)` | `Java_com_dallay_onyx_engine_NativeBridge_close` |

El handle es el mismo puntero del ABI de C guardado en un `jlong`, y `open` nunca devuelve
cero: un open fallido se lee, igual que en C, en la primera respuesta. `close` acepta cero.

```sh
cargo test --locked
```
