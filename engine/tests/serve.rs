//! The `serve` protocol: newline-delimited JSON in, one response line out per request.
//!
//! Every test spawns the real binary and talks to it over pipes, so the assertions run
//! against exactly what a desktop client would see.

use serde_json::{Value, json};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::Path;
use std::process::{Child, ChildStdin, ChildStdout, Command, ExitStatus, Stdio};
use tempfile::tempdir;

const KOTLIN: &str = "---
id: kotlin
title: Kotlin
type: Technology
tags: [language]
---

Lenguaje tipado.
";

const CORTEX: &str = "---
id: cortex
title: Cortex
type: Project
relations:
  - predicate: USES
    target: \"[[Kotlin]]\"
---

Proyecto de ejemplo.
";

/// No frontmatter `id`, and three body links of which only `Kotlin` resolves.
const PROFILE: &str = "---
title: Profile Tailors
type: Project
relations:
  - predicate: USES
    target: \"[[Kotlin]]\"
---

Usa [[Kotlin]] y [[Spring Boot]] y [[Missing]].
";

/// A long-lived child process speaking the serve protocol.
struct Server {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
}

impl Server {
    fn open(workspace: &Path) -> Self {
        Self::open_at(workspace, None)
    }

    /// A server whose notes root is a subdirectory of the workspace.
    fn open_with_notes_root(workspace: &Path, notes_root: &str) -> Self {
        Self::open_at(workspace, Some(notes_root))
    }

    fn open_at(workspace: &Path, notes_root: Option<&str>) -> Self {
        let mut command = Command::new(env!("CARGO_BIN_EXE_onyx"));
        command.arg("--workspace").arg(workspace);
        if let Some(notes_root) = notes_root {
            command.arg("--notes-root").arg(notes_root);
        }
        let mut child = command
            .arg("serve")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .expect("serve must start");
        let stdin = child.stdin.take().unwrap();
        let stdout = BufReader::new(child.stdout.take().unwrap());
        Self {
            child,
            stdin,
            stdout,
        }
    }

    fn read_line(&mut self) -> Value {
        let mut line = String::new();
        let read = self
            .stdout
            .read_line(&mut line)
            .expect("reading one response line");
        assert!(read > 0, "serve closed stdout before answering");
        serde_json::from_str(&line).unwrap_or_else(|error| {
            panic!("every stdout line must be one JSON response, got {line:?} ({error})")
        })
    }

    /// One request line in, exactly one response line out.
    fn request(&mut self, request: Value) -> Value {
        self.send_raw(&serde_json::to_string(&request).unwrap());
        self.read_line()
    }

    fn send_raw(&mut self, line: &str) {
        writeln!(self.stdin, "{line}").expect("writing a request line");
        self.stdin.flush().expect("flushing a request line");
    }

    /// Write several requests first, then read the answers back, to pin ordering.
    fn pipelined(&mut self, requests: &[Value]) -> Vec<Value> {
        for request in requests {
            self.send_raw(&serde_json::to_string(request).unwrap());
        }
        requests.iter().map(|_| self.read_line()).collect()
    }

    /// Close stdin and collect the exit status, the diagnostics, and any stray stdout.
    fn close(mut self) -> (ExitStatus, String, String) {
        drop(self.stdin);
        let mut stray = String::new();
        self.stdout.read_to_string(&mut stray).unwrap();
        let mut stderr = String::new();
        self.child
            .stderr
            .take()
            .unwrap()
            .read_to_string(&mut stderr)
            .unwrap();
        let status = self.child.wait().unwrap();
        (status, stderr, stray)
    }
}

fn note_file(root: &Path, name: &str, contents: &str) {
    let path = root.join(name);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, contents).unwrap();
}

/// Three notes, three edges, and two unresolved body links.
fn broken_vault() -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "cortex.md", CORTEX);
    note_file(dir.path(), "projects/profile-tailors.md", PROFILE);
    dir
}

/// Two notes, one edge, no warnings.
fn healthy_vault() -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "cortex.md", CORTEX);
    dir
}

fn cli(workspace: &Path, args: &[&str]) -> std::process::Output {
    Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(workspace)
        .args(args)
        .output()
        .unwrap()
}

fn cli_json(workspace: &Path, args: &[&str]) -> Value {
    let mut args = args.to_vec();
    args.push("--json");
    let output = cli(workspace, &args);
    serde_json::from_slice(&output.stdout).unwrap_or_else(|error| {
        panic!(
            "{args:?} must print JSON, got {:?} ({error})",
            String::from_utf8_lossy(&output.stdout)
        )
    })
}

fn cli_text(workspace: &Path, args: &[&str]) -> String {
    let output = cli(workspace, args);
    assert!(
        output.status.success(),
        "{args:?} failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    String::from_utf8(output.stdout).unwrap()
}

/// Una nota con un comentario dentro del bloque, claves modeladas y no modeladas, y
/// valores con su ortografia propia: exactamente lo que `set-properties` no puede tocar.
const PROPERTIES_NOTE: &str = "---
# Editado por el panel de propiedades.
id: alpine
title: \"Alpine: a note\"
type: Note
status: 'active'
tags: [draft]
custom:
  nested: true
---

Cuerpo con [[Kotlin]].
";

#[test]
fn set_properties_sets_several_values_in_one_request_and_keeps_every_other_byte() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", PROPERTIES_NOTE);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-properties", "note": "Alpine: a note",
        "ops": [
            {"set": "tags", "value": ["perfiles", "a: b"]},
            {"set": "weight", "value": 7},
            {"set": "draft", "value": false},
            {"set": "alias", "value": "plan de montana"}
        ]
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    // Las listas se escriben en bloque, cada cadena sin comillas cuando es simple, un
    // numero y un booleano sin comillas, y una clave nueva al final del bloque.
    let expected = "---
# Editado por el panel de propiedades.
id: alpine
title: \"Alpine: a note\"
type: Note
status: 'active'
tags:
  - perfiles
  - \"a: b\"
custom:
  nested: true
weight: 7
draft: false
alias: plan de montana
---

Cuerpo con [[Kotlin]].
";
    assert_eq!(
        fs::read_to_string(workspace.path().join("alpine.md")).unwrap(),
        expected,
        "only the lines the edited keys own may differ"
    );
    // La respuesta es la nota tal como queda, en la misma forma que `show`.
    assert_eq!(response["result"]["source"], json!(expected), "{response}");
    assert_eq!(
        response["result"]["frontmatter"]["tags"],
        json!(["perfiles", "a: b"])
    );
    assert_eq!(response["result"]["frontmatter"]["weight"], json!(7));
    assert!(
        response["result"]["frontmatter"]["weight"].is_i64(),
        "{response}"
    );
    assert_eq!(response["result"]["frontmatter"]["draft"], json!(false));
    assert_eq!(response["result"]["frontmatter"]["status"], json!("active"));
    assert_eq!(
        response["result"]["frontmatter"]["custom"],
        json!({"nested": true})
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn set_properties_removes_and_renames_touching_only_the_lines_they_own() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", PROPERTIES_NOTE);
    // Una clave que se escribe entrecomillada se encuentra y se renombra igual, y el
    // nombre nuevo se entrecomilla solo cuando lo necesita.
    note_file(
        workspace.path(),
        "quoted.md",
        "---\ntitle: Quoted\n\"period:\": daily\n---\n\nCuerpo.\n",
    );
    let mut server = Server::open(workspace.path());

    // `status` es una clave que el motor no modela: se renombra igualmente, y su valor
    // conserva los bytes exactos que tenia, comillas incluidas.
    let response = server.request(json!({
        "id": 1, "cmd": "set-properties", "note": "Alpine: a note",
        "ops": [
            {"remove": "tags"},
            {"rename": "status", "to": "state"}
        ]
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    let expected = "---
# Editado por el panel de propiedades.
id: alpine
title: \"Alpine: a note\"
type: Note
state: 'active'
custom:
  nested: true
---

Cuerpo con [[Kotlin]].
";
    assert_eq!(
        fs::read_to_string(workspace.path().join("alpine.md")).unwrap(),
        expected,
        "a rename replaces the key on the entry's own line and keeps the value bytes"
    );
    assert_eq!(response["result"]["frontmatter"]["state"], json!("active"));
    assert!(
        response["result"]["frontmatter"].get("status").is_none(),
        "{response}"
    );
    assert!(
        response["result"]["frontmatter"].get("tags").is_none(),
        "{response}"
    );
    assert_eq!(
        response["result"]["frontmatter"]["custom"],
        json!({"nested": true})
    );

    // El renombrado conserva los bytes del valor, comillas incluidas.
    let quoted = server.request(json!({
        "id": 2, "cmd": "set-properties", "note": "Quoted",
        "ops": [{"rename": "period:", "to": "cadencia"}]
    }));
    assert_eq!(quoted["ok"], json!(true), "{quoted}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("quoted.md")).unwrap(),
        "---\ntitle: Quoted\ncadencia: daily\n---\n\nCuerpo.\n"
    );
    let back = server.request(json!({
        "id": 3, "cmd": "set-properties", "note": "Quoted",
        "ops": [{"rename": "cadencia", "to": "periodo:"}]
    }));
    assert_eq!(back["ok"], json!(true), "{back}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("quoted.md")).unwrap(),
        "---\ntitle: Quoted\n\"periodo:\": daily\n---\n\nCuerpo.\n"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn set_properties_creates_a_frontmatter_block_when_the_note_has_none() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "loose.md", "Solo un cuerpo.\n");
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-properties", "note": "loose",
        "ops": [
            {"set": "status", "value": "active"},
            {"set": "weight", "value": 7}
        ]
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("loose.md")).unwrap(),
        "---\nstatus: active\nweight: 7\n---\n\nSolo un cuerpo.\n",
        "the minimal block is created at the top and the body is left untouched"
    );

    // Un lote de solo borrados sobre una nota sin bloque no escribe nada.
    let removal = server.request(json!({
        "id": 2, "cmd": "set-properties", "note": "loose",
        "ops": [{"remove": "absent"}]
    }));
    assert_eq!(removal["ok"], json!(true), "{removal}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("loose.md")).unwrap(),
        "---\nstatus: active\nweight: 7\n---\n\nSolo un cuerpo.\n"
    );

    // Renombrar en una nota sin bloque se rechaza: no hay ninguna clave que mover.
    let renamed = server.request(json!({
        "id": 3, "cmd": "set-properties", "note": "loose",
        "ops": [{"rename": "absent", "to": "other"}]
    }));
    assert_eq!(renamed["ok"], json!(false), "{renamed}");
    assert!(
        renamed["error"].as_str().unwrap().contains("no such key"),
        "{renamed}"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn set_properties_allows_a_no_op_and_leaves_the_file_untouched() {
    let workspace = tempdir().unwrap();
    let before = "---\nid: alpine\ntitle: Alpine\nstatus: active\nweight: 7\n---\n\nCuerpo.\n";
    note_file(workspace.path(), "alpine.md", before);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-properties", "note": "Alpine",
        "ops": [
            {"set": "status", "value": "active"},
            {"set": "weight", "value": 7},
            {"remove": "absent"}
        ]
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("alpine.md")).unwrap(),
        before,
        "a request that changes nothing must not rewrite the file"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn set_properties_refuses_a_request_it_cannot_honour_without_writing() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", PROPERTIES_NOTE);
    let mut server = Server::open(workspace.path());

    let cases = [
        // Un objeto no es un valor de propiedad.
        json!({"id": 1, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"set": "meta", "value": {"a": 1}}]}),
        // Renombrar sobre una clave que ya existe se rechaza.
        json!({"id": 2, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"rename": "status", "to": "tags"}]}),
        // Renombrar una clave que la nota no tiene se rechaza.
        json!({"id": 3, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"rename": "absent", "to": "other"}]}),
        // La identidad del vault no se toca desde las propiedades.
        json!({"id": 4, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"remove": "id"}]}),
        // Una operacion sin una sola forma entre set, remove y rename.
        json!({"id": 5, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"set": "a", "value": "x", "remove": "b"}]}),
        json!({"id": 6, "cmd": "set-properties", "note": "Alpine: a note",
               "ops": [{"set": "a"}]}),
        // Una nota que no existe no se toca.
        json!({"id": 7, "cmd": "set-properties", "note": "Missing",
               "ops": [{"set": "a", "value": "x"}]}),
    ];
    for case in cases {
        let response = server.request(case.clone());
        assert_eq!(
            response["ok"],
            json!(false),
            "{case} must be refused: {response}"
        );
        assert!(response["error"].is_string(), "{response}");
    }

    assert_eq!(
        fs::read_to_string(workspace.path().join("alpine.md")).unwrap(),
        PROPERTIES_NOTE,
        "no refused request may touch the file"
    );
    // La sesion sigue contestando despues de los rechazos.
    let shown = server.request(json!({"id": 8, "cmd": "show", "note": "Alpine: a note"}));
    assert_eq!(shown["ok"], json!(true), "{shown}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn every_command_answers_one_round_trip_with_the_same_payload_as_the_json_cli() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root);

    let cases: [(Value, &[&str]); 11] = [
        (json!({"id": 1, "cmd": "check"}), &["check"]),
        (
            json!({"id": "dos", "cmd": "list", "type": "Technology"}),
            &["list", "--type", "Technology"],
        ),
        (
            json!({"id": {"n": 3}, "cmd": "search", "query": "lenguaje"}),
            &["search", "lenguaje"],
        ),
        (json!({"id": [4], "cmd": "graph"}), &["graph"]),
        (
            json!({
                "id": 5,
                "cmd": "graph",
                "note": "Kotlin",
                "direction": "incoming",
                "predicate": "links",
                "type": "Project",
            }),
            &[
                "graph",
                "Kotlin",
                "--direction",
                "incoming",
                "--predicate",
                "links",
                "--type",
                "Project",
            ],
        ),
        (
            json!({
                "id": null,
                "cmd": "shared",
                "left": "Cortex",
                "right": "Profile Tailors",
                "predicate": "USES",
            }),
            &["shared", "Cortex", "Profile Tailors", "--predicate", "USES"],
        ),
        (
            json!({"id": 1.5, "cmd": "show", "note": "Profile Tailors"}),
            &["show", "Profile Tailors"],
        ),
        (
            json!({"id": "ultimo", "cmd": "backlinks", "note": "Kotlin"}),
            &["backlinks", "Kotlin"],
        ),
        (json!({"id": 6, "cmd": "tree"}), &["tree"]),
        (
            // Sin escritura previa, la nota no tiene snapshots y las dos superficies
            // contestan la misma lista vacía.
            json!({"id": "snap", "cmd": "snapshots", "note": "Kotlin"}),
            &["snapshots", "Kotlin"],
        ),
        (
            // El servidor escribe primero, así que la CLI repite las mismas operaciones
            // sobre lo ya escrito: poner el valor que ya tiene y borrar una clave que no
            // existe son no-ops, y los dos payloads describen la misma nota.
            json!({
                "id": 7,
                "cmd": "set-properties",
                "note": "Kotlin",
                "ops": [
                    {"set": "status", "value": "done"},
                    {"remove": "absent"}
                ],
            }),
            &[
                "set-properties",
                "Kotlin",
                "--set",
                "status=done",
                "--remove",
                "absent",
            ],
        ),
    ];

    for (request, args) in cases {
        let id = request["id"].clone();
        let response = server.request(request);
        assert_eq!(
            response["id"], id,
            "the request id must be echoed verbatim for {args:?}"
        );
        assert_eq!(response["ok"], true, "{args:?} must succeed: {response}");
        assert_eq!(
            response["result"],
            cli_json(root, args),
            "{args:?} must reuse the shape the --json flag produces"
        );
    }

    let (status, stderr, stray) = server.close();
    assert!(status.success(), "serve must exit 0 when stdin closes");
    assert_eq!(stderr, "", "a healthy session writes no diagnostics");
    assert_eq!(stray, "", "stdout carries response lines only");
}

#[test]
fn a_check_with_warnings_stays_ok_inside_the_protocol() {
    let dir = broken_vault();
    let mut server = Server::open(dir.path());
    let response = server.request(json!({"id": 1, "cmd": "check"}));
    assert_eq!(response["ok"], true);
    assert_eq!(response["result"]["notes"], 3);
    assert_eq!(response["result"]["relationships"], 3);
    let warnings = response["result"]["warnings"].as_array().unwrap();
    assert_eq!(warnings.len(), 2);
    // The CLI still fails on warnings; the protocol reports them inside a success.
    assert!(!cli(dir.path(), &["check"]).status.success());
    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn several_requests_on_one_connection_answer_in_order() {
    let dir = healthy_vault();
    let mut server = Server::open(dir.path());
    let requests = (0..5)
        .map(|index| json!({"id": index, "cmd": "check"}))
        .collect::<Vec<_>>();
    let responses = server.pipelined(&requests);
    assert_eq!(responses.len(), 5);
    for (index, response) in responses.iter().enumerate() {
        assert_eq!(response["id"], index, "responses must preserve order");
        assert_eq!(response["ok"], true);
        assert_eq!(response["result"]["notes"], 2);
    }
    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "", "five requests must produce exactly five lines");
}

#[test]
fn an_unresolvable_note_fails_with_ok_false_and_the_session_continues() {
    let dir = broken_vault();
    let mut server = Server::open(dir.path());
    let response = server.request(json!({"id": 7, "cmd": "show", "note": "Spring Boot"}));
    assert_eq!(response["id"], 7);
    assert_eq!(response["ok"], false);
    assert_eq!(response["error"], "Note not found: \"Spring Boot\"");
    assert!(response.get("result").is_none());

    let after = server.request(json!({"id": 8, "cmd": "show", "note": "Kotlin"}));
    assert_eq!(after["ok"], true);
    assert_eq!(after["result"]["source"], KOTLIN);

    let unknown = server.request(json!({"id": 9, "cmd": "backlinks", "note": "Missing"}));
    assert_eq!(unknown["ok"], false);
    assert_eq!(unknown["error"], "Note not found: \"Missing\"");

    let (status, stderr, _) = server.close();
    assert!(
        status.success(),
        "a failed request must not kill the process"
    );
    assert_eq!(stderr, "");
}

#[test]
fn bad_requests_are_reported_without_closing_the_connection() {
    let dir = healthy_vault();
    let mut server = Server::open(dir.path());

    let unknown = server.request(json!({"id": 1, "cmd": "nope"}));
    assert_eq!(unknown["ok"], false);
    assert!(
        unknown["error"]
            .as_str()
            .unwrap()
            .contains("unknown command"),
        "{unknown}"
    );

    let missing_param = server.request(json!({"id": 2, "cmd": "show"}));
    assert_eq!(missing_param["ok"], false);
    assert!(
        missing_param["error"].as_str().unwrap().contains("note"),
        "{missing_param}"
    );

    let malformed = server.send_raw_then_read("{not json");
    assert_eq!(malformed["ok"], false);
    assert_eq!(malformed["id"], Value::Null);

    let good = server.request(json!({"id": 3, "cmd": "check"}));
    assert_eq!(good["ok"], true);
    assert_eq!(good["result"]["notes"], 2);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn a_note_edited_between_two_requests_is_reflected_in_the_second() {
    let dir = healthy_vault();
    let root = dir.path();
    let mut server = Server::open(root);
    assert_eq!(
        server.request(json!({"id": 1, "cmd": "check"}))["result"]["relationships"],
        1
    );

    note_file(
        root,
        "cortex.md",
        "---
id: cortex
title: Cortex
type: Project
relations:
  - predicate: USES
    target: \"[[Kotlin]]\"
  - predicate: REQUIRES
    target: \"[[Spring Boot]]\"
---

Proyecto de ejemplo que ahora enlaza [[Kotlin]] en el cuerpo.
",
    );

    let second = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(second["result"]["relationships"], 2);
    assert_eq!(
        second["result"]["warnings"],
        json!(["cortex.md: Note not found: \"[[Spring Boot]]\""])
    );
    let shown = server.request(json!({"id": 3, "cmd": "show", "note": "Cortex"}));
    assert!(
        shown["result"]["source"]
            .as_str()
            .unwrap()
            .contains("ahora enlaza")
    );
    assert_eq!(shown["result"]["links"], json!(["Kotlin"]));

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn a_deleted_note_disappears_and_takes_its_warnings_with_it() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root);
    let before = server.request(json!({"id": 1, "cmd": "check"}));
    assert_eq!(before["result"]["notes"], 3);
    assert_eq!(before["result"]["warnings"].as_array().unwrap().len(), 2);

    fs::remove_file(root.join("projects/profile-tailors.md")).unwrap();

    let after = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(after["result"]["notes"], 2);
    assert_eq!(after["result"]["relationships"], 1);
    assert_eq!(
        after["result"]["warnings"],
        json!([]),
        "a deleted note must not linger in the graph or the warnings"
    );
    let listed = server.request(json!({"id": 3, "cmd": "list"}));
    assert_eq!(listed["result"]["notes"].as_array().unwrap().len(), 2);
    let backlinks = server.request(json!({"id": 4, "cmd": "backlinks", "note": "Kotlin"}));
    let sources = backlinks["result"]["backlinks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|backlink| backlink["source"]["title"].as_str().unwrap().to_owned())
        .collect::<Vec<_>>();
    assert_eq!(
        sources,
        vec!["Cortex"],
        "the deleted note must stop pointing at Kotlin"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn a_renamed_note_is_served_under_its_new_path() {
    let dir = healthy_vault();
    let root = dir.path();
    let mut server = Server::open(root);
    let before = server.request(json!({"id": 1, "cmd": "list"}));
    assert_eq!(before["result"]["notes"][1]["path"], "kotlin.md");

    fs::rename(root.join("kotlin.md"), root.join("kotlin-language.md")).unwrap();

    let after = server.request(json!({"id": 2, "cmd": "list"}));
    assert_eq!(after["result"]["notes"][1]["path"], "kotlin-language.md");
    assert_eq!(after["result"]["notes"].as_array().unwrap().len(), 2);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn backlinks_agree_with_graph_direction_incoming_on_both_surfaces() {
    let dir = broken_vault();
    let root = dir.path();

    let human_backlinks = cli_text(root, &["backlinks", "Kotlin"]);
    assert_eq!(
        human_backlinks,
        cli_text(root, &["graph", "Kotlin", "--direction", "incoming"])
    );
    assert_eq!(
        human_backlinks.trim(),
        "Cortex [Project] -USES-> Kotlin [Technology]\n\
         Profile Tailors [Project] -LINKS-> Kotlin [Technology]\n\
         Profile Tailors [Project] -USES-> Kotlin [Technology]"
    );

    let payload = cli_json(root, &["backlinks", "Kotlin"]);
    assert_eq!(
        payload.as_object().unwrap().keys().collect::<Vec<_>>(),
        vec!["backlinks", "warnings"]
    );
    let backlinks = payload["backlinks"].as_array().unwrap();
    assert_eq!(backlinks.len(), 3);
    assert_eq!(backlinks[0]["source"]["title"], "Cortex");
    assert_eq!(backlinks[0]["predicate"], "USES");
    assert_eq!(backlinks[1]["source"]["title"], "Profile Tailors");
    assert_eq!(backlinks[1]["predicate"], "LINKS");
    assert_eq!(backlinks[2]["predicate"], "USES");
    assert!(backlinks[0].get("target").is_none());
    assert_eq!(payload["warnings"].as_array().unwrap().len(), 2);

    let mut server = Server::open(root);
    let served = server.request(json!({"id": 1, "cmd": "backlinks", "note": "Kotlin"}));
    assert_eq!(served["result"], payload);
    let incoming = server.request(json!({
        "id": 2,
        "cmd": "graph",
        "note": "Kotlin",
        "direction": "incoming",
    }));
    let edges = incoming["result"]["edges"].as_array().unwrap();
    assert_eq!(
        edges
            .iter()
            .map(|edge| json!({
                "source": edge["source"].clone(),
                "predicate": edge["predicate"].clone(),
            }))
            .collect::<Vec<_>>(),
        backlinks.clone()
    );

    let empty = server.request(json!({"id": 3, "cmd": "backlinks", "note": "Cortex"}));
    assert_eq!(empty["result"]["backlinks"], json!([]));
    assert_eq!(empty["result"]["warnings"].as_array().unwrap().len(), 2);
    assert_eq!(
        cli_text(root, &["backlinks", "Cortex"]).trim(),
        "No matching relationships."
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn unlinked_mentions_match_titles_and_list_aliases_in_prose_once_by_path() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "target.md",
        "---\ntitle: North Star\naliases:\n  - Polaris\n  - Guiding Star\n---\nTarget note.\n",
    );
    note_file(
        root,
        "a-source.md",
        "Guiding Star appears before Polaris and North Star.\n",
    );
    note_file(root, "b-source.md", "The north star is visible.\n");
    note_file(root, "c-source.md", "Polaris lights the way.\n");
    note_file(
        root,
        "d-indented.md",
        "    ```text\nNorth Star is prose after the indented code block.\n",
    );
    note_file(
        root,
        "excluded.md",
        "---\nsummary: North Star\n---\n\
         [[North Star|Polaris]] `North Star`\n\
         ```text\nGuiding Star\n```\n\
         North Starlight is not a match.\n",
    );
    note_file(
        root,
        "malformed-close.md",
        "```text\nNorth Star remains in code.\n```not-a-closer\nNorth Star is still code.\n",
    );
    let mut server = Server::open(root);

    let response = server.request(json!({
        "id": 1,
        "cmd": "unlinked-mentions",
        "note": "North Star",
    }));

    assert_eq!(response["ok"], true, "{response}");
    let mentions = response["result"]["mentions"].as_array().unwrap();
    assert_eq!(
        mentions
            .iter()
            .map(|mention| (
                mention["source"]["path"].as_str().unwrap(),
                mention["term"].as_str().unwrap(),
            ))
            .collect::<Vec<_>>(),
        vec![
            ("a-source.md", "Guiding Star"),
            ("b-source.md", "North Star"),
            ("c-source.md", "Polaris"),
            ("d-indented.md", "North Star"),
        ]
    );
    assert_eq!(response["result"]["warnings"], json!([]));

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn unlinked_mentions_accept_a_scalar_alias() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "target.md",
        "---\ntitle: Aurora\naliases: Borealis\n---\n",
    );
    note_file(root, "source.md", "Borealis rises in the morning.\n");
    let mut server = Server::open(root);

    let response = server.request(json!({
        "id": 1,
        "cmd": "unlinked-mentions",
        "note": "Aurora",
    }));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["mentions"][0]["term"], "Borealis");
    assert_eq!(
        response["result"]["mentions"][0]["source"]["path"],
        "source.md"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn unlinked_mentions_do_not_match_before_a_combining_mark() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "target.md", "---\ntitle: Cafe\n---\n");
    note_file(
        root,
        "decomposed.md",
        "Cafe\u{301} is spelled with a combining mark.\n",
    );
    let mut server = Server::open(root);

    let response = server.request(json!({
        "id": 1,
        "cmd": "unlinked-mentions",
        "note": "Cafe",
    }));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["mentions"], json!([]));

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn an_unchanged_stat_stamp_serves_the_cached_source() {
    // Documented staleness window: an edit that keeps both mtime and length is not seen.
    let dir = healthy_vault();
    let root = dir.path();
    let path = root.join("kotlin.md");
    let mut server = Server::open(root);
    assert_eq!(
        server.request(json!({"id": 1, "cmd": "show", "note": "Kotlin"}))["result"]["source"],
        KOTLIN
    );

    let modified = fs::metadata(&path).unwrap().modified().unwrap();
    let edited = KOTLIN.replace("tipado", "tipada");
    assert_eq!(edited.len(), KOTLIN.len(), "the edit must keep the length");
    fs::write(&path, &edited).unwrap();
    fs::OpenOptions::new()
        .write(true)
        .open(&path)
        .unwrap()
        .set_modified(modified)
        .unwrap();
    assert_eq!(
        fs::metadata(&path).unwrap().modified().unwrap(),
        modified,
        "this test needs a filesystem that round-trips modification times"
    );

    let cached = server.request(json!({"id": 2, "cmd": "show", "note": "Kotlin"}));
    assert_eq!(cached["result"]["source"], KOTLIN);

    // A real edit moves the mtime, and then it is re-read.
    fs::write(&path, &edited).unwrap();
    fs::OpenOptions::new()
        .write(true)
        .open(&path)
        .unwrap()
        .set_modified(modified + std::time::Duration::from_secs(1))
        .unwrap();
    let fresh = server.request(json!({"id": 3, "cmd": "show", "note": "Kotlin"}));
    assert_eq!(fresh["result"]["source"], edited);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn serve_refuses_to_start_when_the_notes_root_is_missing() {
    let parent = tempdir().unwrap();
    let workspace = parent.path().join("not-a-vault");
    let output = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(&workspace)
        .arg("serve")
        .output()
        .expect("serve must run");
    assert!(
        !output.status.success(),
        "serve must not start against a missing notes root"
    );
    assert!(
        output.stdout.is_empty(),
        "serve must not answer a request with an empty vault: {:?}",
        String::from_utf8_lossy(&output.stdout)
    );
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        format!(
            "Error: Notes root does not exist: {}\n",
            std::path::absolute(&workspace).unwrap().display()
        )
    );
}

#[test]
fn serve_refuses_to_start_when_the_notes_root_is_a_file() {
    let dir = healthy_vault();
    let root = dir.path();
    fs::write(root.join("notes.md"), "No es un directorio.\n").unwrap();
    let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(root)
        .arg("--notes-root")
        .arg("notes.md")
        .arg("serve")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("serve must run");
    // A request already piped in must not be answered from an empty vault.
    child
        .stdin
        .take()
        .unwrap()
        .write_all(b"{\"id\":1,\"cmd\":\"check\"}\n")
        .unwrap();
    let output = child.wait_with_output().unwrap();
    assert!(
        !output.status.success(),
        "serve must not start when the notes root is a file"
    );
    assert!(
        output.stdout.is_empty(),
        "serve must not answer a request with an empty vault: {:?}",
        String::from_utf8_lossy(&output.stdout)
    );
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        format!(
            "Error: Notes root is not a directory: {}\n",
            root.join("notes.md").display()
        )
    );
}

impl Server {
    fn send_raw_then_read(&mut self, line: &str) -> Value {
        self.send_raw(line);
        self.read_line()
    }
}

/// A vault with nested folders, an empty folder, a file that is not a note and hidden
/// entries: exactly the shapes the tree has to tell apart.
fn nested_vault() -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "cortex.md", CORTEX);
    note_file(dir.path(), "projects/README.md", "# Proyectos\n");
    note_file(
        dir.path(),
        "projects/2024/plan.md",
        "---\ntitle: Plan\n---\n\nCuerpo del plan.\n",
    );
    fs::create_dir_all(dir.path().join("projects/empty")).unwrap();
    fs::write(dir.path().join("notas.txt"), "No es una nota.\n").unwrap();
    fs::create_dir_all(dir.path().join(".hidden")).unwrap();
    fs::write(dir.path().join(".hidden/secret.md"), "Oculta.\n").unwrap();
    dir
}

#[test]
fn tree_lists_folders_and_notes_of_a_nested_vault_in_a_deterministic_order() {
    let dir = nested_vault();
    let root = dir.path();
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "tree"}));
    assert_eq!(response["id"], 1);
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"]["entries"],
        json!([
            {"kind": "note", "path": "cortex.md"},
            {"kind": "note", "path": "kotlin.md"},
            {"kind": "file", "path": "notas.txt"},
            {"kind": "folder", "path": "projects"},
            {"kind": "folder", "path": "projects/2024"},
            {"kind": "note", "path": "projects/2024/plan.md"},
            {"kind": "note", "path": "projects/README.md"},
            {"kind": "folder", "path": "projects/empty"},
        ]),
        "folders, notes and attachments, nested folders and empty folders, sorted by path: {response}"
    );
    assert_eq!(response["result"]["warnings"], json!([]));

    // The same payload the protocol publishes is what `--json` prints.
    assert_eq!(response["result"], cli_json(root, &["tree"]));

    // A second tree over the same vault answers identically: the order is not the walk's.
    let again = server.request(json!({"id": 2, "cmd": "tree"}));
    assert_eq!(again["result"]["entries"], response["result"]["entries"]);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

/// Un archivo sin extensión y uno con ella, un `.MD` en mayúsculas, entradas ocultas, la
/// papelera y un enlace: exactamente las formas en que un adjunto se distingue de una nota.
fn attachments_vault() -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    let root = dir.path();
    note_file(root, "kotlin.md", KOTLIN);
    fs::write(root.join("img.png"), "PNG").unwrap();
    note_file(root, "deep/nested/audio.mp3.txt.md", "# Doble extensión\n");
    fs::write(root.join("deep/nested/audio.mp3"), "MP3").unwrap();
    fs::write(root.join("LICENCIA"), "Sin extensión.\n").unwrap();
    // El indexador lee Markdown sin distinguir mayúsculas: un `.MD` es una nota, nunca un adjunto.
    note_file(root, "upper.MD", "# Mayúsculas\n");
    fs::create_dir_all(root.join(".oculto")).unwrap();
    fs::write(root.join(".oculto/adjunto.png"), "PNG").unwrap();
    fs::write(root.join(".secreto.txt"), "Oculta.\n").unwrap();
    fs::create_dir_all(root.join(".trash")).unwrap();
    fs::write(root.join(".trash/viejo.png"), "PNG").unwrap();
    // Un enlace no se lista ni se recorre, igual que el indexador lo ve.
    #[cfg(unix)]
    std::os::unix::fs::symlink(root.join("kotlin.md"), root.join("enlace.md")).unwrap();
    dir
}

#[test]
fn tree_lists_attachments_as_files_with_the_indexer_policy() {
    let dir = attachments_vault();
    let root = dir.path();
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "tree"}));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"]["entries"],
        json!([
            {"kind": "file", "path": "LICENCIA"},
            {"kind": "folder", "path": "deep"},
            {"kind": "folder", "path": "deep/nested"},
            {"kind": "file", "path": "deep/nested/audio.mp3"},
            {"kind": "note", "path": "deep/nested/audio.mp3.txt.md"},
            {"kind": "file", "path": "img.png"},
            {"kind": "note", "path": "kotlin.md"},
            {"kind": "note", "path": "upper.MD"},
        ]),
        "attachments as files, any extension, and an extensionless file too: {response}"
    );
    assert_eq!(response["result"]["warnings"], json!([]));

    // The same payload the protocol publishes is what `--json` prints.
    assert_eq!(response["result"], cli_json(root, &["tree"]));

    // A second tree over the same vault answers identically.
    let again = server.request(json!({"id": 2, "cmd": "tree"}));
    assert_eq!(again["result"]["entries"], response["result"]["entries"]);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn tree_picks_up_attachments_created_and_deleted_outside_the_vault() {
    let dir = nested_vault();
    let root = dir.path();
    let notes = [
        ("kotlin.md", KOTLIN),
        ("cortex.md", CORTEX),
        ("projects/README.md", "# Proyectos\n"),
    ];
    let mut server = Server::open(root);

    // An attachment an external editor drops into the vault is on the next tree.
    fs::write(root.join("projects/logotipo.png"), "PNG").unwrap();
    let created = server.request(json!({"id": 1, "cmd": "tree"}));
    assert_eq!(created["ok"], true, "{created}");
    let kinds = created["result"]["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| {
            (
                entry["path"].as_str().unwrap(),
                entry["kind"].as_str().unwrap(),
            )
        })
        .collect::<Vec<_>>();
    assert!(
        kinds.contains(&("projects/logotipo.png", "file")),
        "the external attachment is a file entry: {kinds:?}"
    );
    assert!(
        kinds.contains(&("notas.txt", "file")),
        "the attachments the vault already had stay: {kinds:?}"
    );

    // And one an external editor takes away is off the next tree.
    fs::remove_file(root.join("projects/logotipo.png")).unwrap();
    let deleted = server.request(json!({"id": 2, "cmd": "tree"}));
    assert_eq!(deleted["ok"], true, "{deleted}");
    assert_eq!(
        deleted["result"]["entries"],
        json!(
            created["result"]["entries"]
                .as_array()
                .unwrap()
                .iter()
                .filter(|entry| entry["path"] != "projects/logotipo.png")
                .cloned()
                .collect::<Vec<_>>()
        ),
        "the attachment that left the vault is gone from the tree: {deleted}"
    );

    // Reading the tree never writes: the notes are byte for byte what they were.
    for (path, body) in notes {
        assert_eq!(
            fs::read_to_string(root.join(path)).unwrap(),
            body,
            "{path} must be untouched"
        );
    }

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn new_note_creates_parent_folders_and_refuses_to_overwrite() {
    let workspace = tempdir().unwrap();
    let notes = workspace.path().join("notes");
    fs::create_dir_all(&notes).unwrap();
    let mut server = Server::open_with_notes_root(workspace.path(), "notes");

    let created = server.request(json!({
        "id": 1, "cmd": "new-note", "path": "projects/ideas/primera.md"
    }));
    assert_eq!(created["ok"], true, "{created}");
    assert_eq!(created["result"]["path"], "projects/ideas/primera.md");
    assert_eq!(created["result"]["title"], "primera");
    assert_eq!(created["result"]["id"], Value::Null, "no id is invented");
    assert_eq!(created["result"]["source"], "", "a new note is empty");
    let path = notes.join("projects/ideas/primera.md");
    assert!(path.is_file(), "the missing parent folders were created");
    assert_eq!(
        fs::read(&path).unwrap().len(),
        0,
        "the note is an empty file, so no byte is invented"
    );

    // The same path again is refused, and the file is exactly what it was.
    let again = server.request(json!({
        "id": 2, "cmd": "new-note", "path": "projects/ideas/primera.md"
    }));
    assert_eq!(again["ok"], false, "{again}");
    assert!(
        again["error"].as_str().unwrap().contains("already exists"),
        "{again}"
    );
    assert_eq!(fs::read(&path).unwrap().len(), 0, "{path:?} is untouched");

    // A path that climbs out of the notes root is refused, like every vault path.
    let escape = server.request(json!({
        "id": 3, "cmd": "new-note", "path": "../outside.md"
    }));
    assert_eq!(escape["ok"], false, "{escape}");
    assert!(
        escape["error"].as_str().unwrap().contains(". or .."),
        "{escape}"
    );

    // A hidden component is a file the indexer would never read back.
    let hidden = server.request(json!({
        "id": 4, "cmd": "new-note", "path": "projects/.oculta.md"
    }));
    assert_eq!(hidden["ok"], false, "{hidden}");

    // A note is a Markdown file: a path without the extension is refused.
    let without_extension = server.request(json!({
        "id": 5, "cmd": "new-note", "path": "projects/sin extension"
    }));
    assert_eq!(without_extension["ok"], false, "{without_extension}");
    assert!(
        without_extension["error"].as_str().unwrap().contains(".md"),
        "{without_extension}"
    );

    // Only the parents of the one accepted note exist.
    assert_eq!(
        files_under(notes.as_path()),
        vec!["projects/ideas/primera.md".to_owned()],
        "refused requests must not leave anything behind"
    );

    let (status, _, _) = server.close();
    assert!(status.success(), "refused requests never end the session");
}

#[test]
fn new_folder_creates_a_folder_and_refuses_a_duplicate_or_a_file() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "kotlin.md", KOTLIN);
    let mut server = Server::open(root);

    let created = server.request(json!({
        "id": 1, "cmd": "new-folder", "path": "projects/archive/2025"
    }));
    assert_eq!(created["ok"], true, "{created}");
    assert_eq!(created["result"]["path"], "projects/archive/2025");
    assert!(root.join("projects/archive/2025").is_dir());

    let again = server.request(json!({
        "id": 2, "cmd": "new-folder", "path": "projects/archive/2025"
    }));
    assert_eq!(again["ok"], false, "{again}");
    assert!(
        again["error"].as_str().unwrap().contains("already exists"),
        "{again}"
    );

    // A path a note already occupies is not a folder, and the note is untouched.
    let occupied = server.request(json!({"id": 3, "cmd": "new-folder", "path": "kotlin.md"}));
    assert_eq!(occupied["ok"], false, "{occupied}");
    assert_eq!(fs::read_to_string(root.join("kotlin.md")).unwrap(), KOTLIN);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn move_renames_notes_and_folder_subtrees_and_refuses_collisions_and_escapes() {
    let dir = nested_vault();
    let root = dir.path();
    let mut server = Server::open(root);

    // A note moves with a new name and a new folder in one request.
    let note = server.request(json!({
        "id": 1, "cmd": "move", "path": "kotlin.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(note["ok"], true, "{note}");
    assert_eq!(note["result"]["path"], "languages/kotlin.md");
    assert_eq!(note["result"]["previous_path"], "kotlin.md");
    assert!(
        !root.join("kotlin.md").exists(),
        "the note left its old path"
    );
    assert_eq!(
        fs::read_to_string(root.join("languages/kotlin.md")).unwrap(),
        KOTLIN,
        "the bytes of the note are exactly what they were"
    );
    let listed = server.request(json!({"id": 2, "cmd": "show", "note": "languages/kotlin"}));
    assert_eq!(listed["ok"], true, "{listed}");

    // A folder moves with everything under it.
    let folder = server.request(json!({
        "id": 3, "cmd": "move", "path": "projects/2024", "new_path": "archive"
    }));
    assert_eq!(folder["ok"], true, "{folder}");
    assert_eq!(folder["result"]["path"], "archive");
    assert_eq!(folder["result"]["previous_path"], "projects/2024");
    assert_eq!(
        fs::read_to_string(root.join("archive/plan.md")).unwrap(),
        "---\ntitle: Plan\n---\n\nCuerpo del plan.\n",
        "the subtree moved with its bytes intact"
    );
    assert!(!root.join("projects/2024").exists());

    // A collision is refused, and both sides stay where they were.
    let collision = server.request(json!({
        "id": 4, "cmd": "move", "path": "cortex.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(collision["ok"], false, "{collision}");
    assert!(
        collision["error"]
            .as_str()
            .unwrap()
            .contains("already exists"),
        "{collision}"
    );
    assert_eq!(
        fs::read_to_string(root.join("languages/kotlin.md")).unwrap(),
        KOTLIN,
        "a refused move never overwrites the destination"
    );
    assert_eq!(fs::read_to_string(root.join("cortex.md")).unwrap(), CORTEX);

    // A destination outside the notes root is refused.
    let escape = server.request(json!({
        "id": 5, "cmd": "move", "path": "cortex.md", "new_path": "../outside.md"
    }));
    assert_eq!(escape["ok"], false, "{escape}");
    assert!(
        escape["error"].as_str().unwrap().contains(". or .."),
        "{escape}"
    );

    // A source that does not exist is refused.
    let missing = server.request(json!({
        "id": 6, "cmd": "move", "path": "missing.md", "new_path": "languages/x.md"
    }));
    assert_eq!(missing["ok"], false, "{missing}");

    // The tree answers with the vault as it now stands.
    let tree = server.request(json!({"id": 7, "cmd": "tree"}));
    let paths = tree["result"]["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["path"].as_str().unwrap().to_owned())
        .collect::<Vec<_>>();
    assert!(
        paths.contains(&"archive/plan.md".to_owned()),
        "the moved subtree is where the move put it: {paths:?}"
    );
    assert!(
        !paths.iter().any(|path| path.starts_with("projects/2024")),
        "the old folder is gone from the tree: {paths:?}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success(), "a refused move never ends the session");
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn move_rewrites_the_wikilinks_that_resolved_to_the_moved_note() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "langs/kotlin.md",
        "---\nid: kotlin\ntitle: Kotlin\ntype: Technology\n---\n\nLenguaje tipado.\n",
    );
    // Every link form the vault's grammar has, plus the code the rewriting must skip.
    let cortex = "---\ntitle: Cortex\ntype: Project\nstatus: active\n---\n\nUsa [[langs/kotlin]], \
                 [[langs/kotlin|Kotlin notes]], [[langs/kotlin.md]] y [[Kotlin]].\n\n\
                 El nombre también aparece en un ejemplo:\n\n```md\n[[langs/kotlin]]\n```\n\n\
                 Y dentro de código en línea: `[[langs/kotlin]]`.\n";
    note_file(root, "cortex.md", cortex);

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "move", "path": "langs/kotlin.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["path"], "languages/kotlin.md");
    assert_eq!(response["result"]["previous_path"], "langs/kotlin.md");
    // Three references followed the note: the bare path, the alias and the .md form.
    // `[[Kotlin]]` names the note by its title, which the move did not change, and the
    // fenced block and the inline code are code, not references.
    assert_eq!(response["result"]["links_updated"], 3, "{response}");
    assert_eq!(response["result"]["updated_paths"], json!(["cortex.md"]));

    // Frontmatter, line endings and every other byte stay; only the three link names moved.
    let rewritten = "---\ntitle: Cortex\ntype: Project\nstatus: active\n---\n\n\
                     Usa [[languages/kotlin]], [[languages/kotlin|Kotlin notes]], \
                     [[languages/kotlin.md]] y [[Kotlin]].\n\n\
                     El nombre también aparece en un ejemplo:\n\n```md\n[[langs/kotlin]]\n```\n\n\
                     Y dentro de código en línea: `[[langs/kotlin]]`.\n";
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        rewritten
    );

    // The note that moved keeps its bytes exactly as they were.
    assert_eq!(
        fs::read_to_string(root.join("languages/kotlin.md")).unwrap(),
        "---\nid: kotlin\ntitle: Kotlin\ntype: Technology\n---\n\nLenguaje tipado.\n"
    );

    // The references still resolve to the note under its new path.
    let backlinks =
        server.request(json!({"id": 2, "cmd": "backlinks", "note": "languages/kotlin"}));
    let sources = backlinks["result"]["backlinks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|edge| edge["source"]["path"].as_str().unwrap().to_owned())
        .collect::<Vec<_>>();
    assert_eq!(sources, vec!["cortex.md"], "{backlinks}");
    let check = server.request(json!({"id": 3, "cmd": "check"}));
    assert_eq!(check["result"]["warnings"], json!([]), "{check}");

    // A move onto the path the entry already has updates nothing.
    let before = fs::read_to_string(root.join("cortex.md")).unwrap();
    let noop = server.request(json!({
        "id": 4, "cmd": "move", "path": "languages/kotlin.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(noop["ok"], true, "{noop}");
    assert_eq!(noop["result"]["links_updated"], 0, "{noop}");
    assert_eq!(noop["result"]["updated_paths"], json!([]), "{noop}");
    assert_eq!(fs::read_to_string(root.join("cortex.md")).unwrap(), before);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn move_of_a_folder_rewrites_the_links_to_every_note_under_it() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "langs/kotlin.md",
        "---\ntitle: Kotlin\n---\n\nLenguaje.\n",
    );
    note_file(root, "langs/java.md", "---\ntitle: Java\n---\n\nVerboso.\n");
    // A note inside the folder links its siblings by path: it moves with the folder,
    // and its links to them have to keep resolving from the new place.
    let index = "---\ntitle: Índice\n---\n\nVer [[langs/kotlin]] y [[langs/java]].\n";
    note_file(root, "langs/index.md", index);
    let reader = "---\ntitle: Lector\n---\n\nLee [[langs/kotlin]] y [[langs/java]].\n";
    note_file(root, "reader.md", reader);

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "move", "path": "langs", "new_path": "languages"
    }));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["path"], "languages");
    assert_eq!(response["result"]["previous_path"], "langs");
    assert_eq!(response["result"]["links_updated"], 4, "{response}");
    assert_eq!(
        response["result"]["updated_paths"],
        json!(["languages/index.md", "reader.md"]),
        "{response}"
    );

    assert_eq!(
        fs::read_to_string(root.join("reader.md")).unwrap(),
        "---\ntitle: Lector\n---\n\nLee [[languages/kotlin]] y [[languages/java]].\n"
    );
    // The note that moved with the folder was rewritten at the place it arrived at.
    assert_eq!(
        fs::read_to_string(root.join("languages/index.md")).unwrap(),
        "---\ntitle: Índice\n---\n\nVer [[languages/kotlin]] y [[languages/java]].\n"
    );

    // Every note under the moved folder is still linked where it now sits.
    for (id, target) in [(2, "languages/kotlin"), (3, "languages/java")] {
        let backlinks = server.request(json!({"id": id, "cmd": "backlinks", "note": target}));
        let mut sources = backlinks["result"]["backlinks"]
            .as_array()
            .unwrap()
            .iter()
            .map(|edge| edge["source"]["path"].as_str().unwrap().to_owned())
            .collect::<Vec<_>>();
        sources.sort();
        assert_eq!(
            sources,
            vec!["languages/index.md", "reader.md"],
            "{backlinks}"
        );
    }

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn move_rewrites_the_wikilink_inside_relations_too() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "langs/kotlin.md",
        "---\ntitle: Kotlin\n---\n\nLenguaje.\n",
    );
    let profile = "---\ntitle: Profile\nstatus: active\nrelations:\n  - predicate: USES\n    target: \"[[langs/kotlin]]\"\n---\n\nCuerpo.\n";
    note_file(root, "profile.md", profile);

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "move", "path": "langs/kotlin.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["links_updated"], 1, "{response}");

    // The relations target is a wikilink the graph resolves, so it follows the move;
    // the rest of the frontmatter block stays byte for byte as it was.
    assert_eq!(
        fs::read_to_string(root.join("profile.md")).unwrap(),
        "---\ntitle: Profile\nstatus: active\nrelations:\n  - predicate: USES\n    target: \"[[languages/kotlin]]\"\n---\n\nCuerpo.\n"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn trash_sends_to_the_os_trash_where_one_exists_and_never_deletes() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let body = "---\nid: alpine\ntitle: Alpine\nstatus: active\n---\n\nCuerpo con bytes.\n";
    note_file(root, "alpine.md", body);
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "trash", "path": "alpine.md"}));
    if cfg!(target_os = "macos") {
        assert_eq!(response["ok"], true, "{response}");
        assert_eq!(response["result"]["path"], "alpine.md");
        let trashed = response["result"]["trashed"].as_str().unwrap();
        assert!(
            !trashed.starts_with(".trash/"),
            "the OS trash is not the vault's own .trash: {trashed}"
        );
        assert!(!root.join("alpine.md").exists(), "the note left the vault");
        let check = server.request(json!({"id": 2, "cmd": "check"}));
        assert_eq!(
            check["result"]["notes"], 0,
            "the tree, the graph and the search stop seeing it at once: {check}"
        );
        // Where the file landed is the platform's business; the vault is empty, that is
        // everything this protocol can assert.
    } else {
        assert_eq!(response["ok"], false, "{response}");
        let message = response["error"].as_str().unwrap();
        assert!(message.contains("trash"), "{message}");
        assert!(
            message.contains("never deletes"),
            "the refusal says what never happens: {message}"
        );
        assert_eq!(
            fs::read_to_string(root.join("alpine.md")).unwrap(),
            body,
            "without an OS trash the file stays exactly where it was"
        );
    }

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn trash_sends_whole_folders_to_the_os_trash_or_refuses_without_deleting() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "archive/a.md",
        "---\ntitle: A\nstatus: active\n---\n\nCuerpo A.\n",
    );
    note_file(
        root,
        "archive/deep/b.md",
        "---\ntitle: B\nstatus: draft\n---\n\nCuerpo B.\n",
    );
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "trash", "path": "archive"}));
    if cfg!(target_os = "macos") {
        assert_eq!(response["ok"], true, "{response}");
        assert_eq!(response["result"]["path"], "archive");
        assert_eq!(
            files_outside_hidden(root),
            Vec::<String>::new(),
            "{response}"
        );
        let check = server.request(json!({"id": 2, "cmd": "check"}));
        assert_eq!(check["result"]["notes"], 0, "{check}");
    } else {
        assert_eq!(response["ok"], false, "{response}");
        assert_eq!(
            files_outside_hidden(root),
            vec!["archive/a.md".to_owned(), "archive/deep/b.md".to_owned(),],
            "without an OS trash nothing is deleted"
        );
    }

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn the_full_mutation_sequence_answers_over_one_connection_and_keeps_the_rest_intact() {
    // The sequence a desktop explorer performs: tree, create, move, tree, trash — the
    // folder the notes live in and the notes beside it must come out byte for byte.
    let dir = nested_vault();
    let root = dir.path();
    let untouched = [
        ("kotlin.md", KOTLIN),
        ("cortex.md", CORTEX),
        ("projects/README.md", "# Proyectos\n"),
    ];
    let mut server = Server::open(root);

    let tree = server.request(json!({"id": 1, "cmd": "tree"}));
    assert_eq!(tree["result"]["entries"].as_array().unwrap().len(), 8);

    let created = server.request(json!({
        "id": 2, "cmd": "new-note", "path": "projects/journal/hoy.md"
    }));
    assert_eq!(created["ok"], true, "{created}");

    let moved = server.request(json!({
        "id": 3, "cmd": "move", "path": "projects/journal/hoy.md", "new_path": "archive/hoy.md"
    }));
    assert_eq!(moved["ok"], true, "{moved}");
    assert_eq!(moved["result"]["path"], "archive/hoy.md");

    let after = server.request(json!({"id": 4, "cmd": "tree"}));
    let paths = after["result"]["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["path"].as_str().unwrap().to_owned())
        .collect::<Vec<_>>();
    assert_eq!(
        paths,
        vec![
            "archive".to_owned(),
            "archive/hoy.md".to_owned(),
            "cortex.md".to_owned(),
            "kotlin.md".to_owned(),
            "notas.txt".to_owned(),
            "projects".to_owned(),
            "projects/2024".to_owned(),
            "projects/2024/plan.md".to_owned(),
            "projects/README.md".to_owned(),
            "projects/empty".to_owned(),
            "projects/journal".to_owned(),
        ],
        "the journal folder stays as an empty folder when its note moves away: {paths:?}"
    );

    let trashed = server.request(json!({"id": 5, "cmd": "trash", "path": "archive/hoy.md"}));
    if cfg!(target_os = "macos") {
        assert_eq!(trashed["ok"], true, "{trashed}");
        assert!(!root.join("archive/hoy.md").exists());
    } else {
        assert_eq!(trashed["ok"], false, "{trashed}");
        assert!(root.join("archive/hoy.md").exists());
    }

    // Frontmatter of every note the sequence did not touch: byte for byte what it was.
    for (path, body) in untouched {
        assert_eq!(
            fs::read_to_string(root.join(path)).unwrap(),
            body,
            "{path} must be untouched"
        );
    }

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn set_body_preserves_the_frontmatter_and_answers_with_the_new_note() {
    let workspace = tempdir().unwrap();
    fs::write(
        workspace.path().join("note.md"),
        "---\nid: n\ntitle: Alpine\nstatus: active\n---\n\nViejo cuerpo.\n",
    )
    .unwrap();
    let mut server = Server::open(workspace.path());
    let response = server.request(json!({
        "id": 1, "cmd": "set-body", "note": "Alpine", "body": "Cuerpo nuevo.\n"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    let source = response["result"]["source"].as_str().unwrap().to_owned();
    assert!(
        source.contains("status: active"),
        "frontmatter lost: {source}"
    );
    assert!(source.contains("Cuerpo nuevo."), "{source}");
    assert!(!source.contains("Viejo cuerpo."), "{source}");

    let shown = server.request(json!({"id": 2, "cmd": "show", "note": "Alpine"}));
    assert_eq!(shown["result"]["source"].as_str().unwrap(), source);
}

#[test]
fn a_rewrite_of_the_same_length_is_visible_on_the_next_request() {
    let workspace = tempdir().unwrap();
    fs::write(
        workspace.path().join("note.md"),
        "---\ntitle: Alpine\n---\n\nAAAA\n",
    )
    .unwrap();
    let mut server = Server::open(workspace.path());
    let before = server.request(json!({"id": 1, "cmd": "show", "note": "Alpine"}));
    assert!(
        before["result"]["source"]
            .as_str()
            .unwrap()
            .contains("AAAA")
    );

    let saved = server.request(json!({
        "id": 2, "cmd": "set-body", "note": "Alpine", "body": "BBBB\n"
    }));
    assert_eq!(saved["ok"], json!(true), "{saved}");

    let after = server.request(json!({"id": 3, "cmd": "show", "note": "Alpine"}));
    let source = after["result"]["source"].as_str().unwrap();
    assert!(
        source.contains("BBBB"),
        "a save must never answer with the replaced body: {source}"
    );
    assert!(!source.contains("AAAA"), "{source}");
}

#[test]
fn show_carries_the_complete_frontmatter_over_the_protocol() {
    let workspace = tempdir().unwrap();
    fs::write(
        workspace.path().join("note.md"),
        "---\ntitle: Alpine\nsource: chat\nauthor: Alguien\npublished: 2024-01-02\ndraft: false\nweight: 7\nrating: 4.5\nareas:\n  - perfiles\nmeta:\n  origin: import\n---\n\nCuerpo.\n",
    )
    .unwrap();

    let mut server = Server::open(workspace.path());
    let response = server.request(json!({"id": 1, "cmd": "show", "note": "Alpine"}));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"]["frontmatter"],
        json!({
            "title": "Alpine",
            "source": "chat",
            "author": "Alguien",
            "published": "2024-01-02",
            "draft": false,
            "weight": 7,
            "rating": 4.5,
            "areas": ["perfiles"],
            "meta": {"origin": "import"},
        }),
        "the protocol must serve every frontmatter key in its own shape: {response}"
    );
    // The modelled fields still answer as their own fields.
    assert_eq!(response["result"]["title"], "Alpine");
    assert_eq!(response["result"]["kind"], "Note");
    assert_eq!(response["result"]["tags"], json!([]));
    assert_eq!(
        response["result"],
        cli_json(workspace.path(), &["show", "Alpine"]),
        "the protocol and --json must publish the same show payload"
    );

    // A save answers with the same shape, so the panel needs no follow-up request.
    let saved = server.request(json!({
        "id": 2, "cmd": "set-body", "note": "Alpine", "body": "Nuevo.\n"
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    assert_eq!(
        saved["result"]["frontmatter"],
        response["result"]["frontmatter"]
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn a_note_without_frontmatter_answers_an_empty_object_over_the_protocol() {
    let workspace = tempdir().unwrap();
    fs::write(workspace.path().join("loose.md"), "Sin frontmatter.\n").unwrap();

    let mut server = Server::open(workspace.path());
    let response = server.request(json!({"id": 1, "cmd": "show", "note": "loose"}));
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["frontmatter"], json!({}), "{response}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn set_body_rejects_an_unknown_note_and_a_missing_body() {
    let workspace = tempdir().unwrap();
    fs::write(
        workspace.path().join("note.md"),
        "---\ntitle: Alpine\n---\n\nBody.\n",
    )
    .unwrap();
    let mut server = Server::open(workspace.path());

    let unknown = server.request(json!({
        "id": 1, "cmd": "set-body", "note": "Missing", "body": "x"
    }));
    assert_eq!(unknown["ok"], json!(false));
    assert!(
        unknown["error"].as_str().unwrap().contains("not found"),
        "{unknown}"
    );

    let missing = server.request(json!({"id": 2, "cmd": "set-body", "note": "Alpine"}));
    assert_eq!(missing["ok"], json!(false));
    assert!(
        missing["error"].as_str().unwrap().contains("body"),
        "{missing}"
    );

    let shown = server.request(json!({"id": 3, "cmd": "show", "note": "Alpine"}));
    assert!(
        shown["result"]["source"]
            .as_str()
            .unwrap()
            .contains("Body.")
    );
}

#[test]
fn create_writes_the_note_in_the_notes_root_and_answers_like_show() {
    let workspace = tempdir().unwrap();
    let notes = workspace.path().join("notes");
    fs::create_dir_all(&notes).unwrap();
    let mut server = Server::open_with_notes_root(workspace.path(), "notes");

    let response = server.request(json!({
        "id": 1,
        "cmd": "create",
        "title": "Mi proyecto",
        "type": "Project",
        "tags": ["backend", "local"],
        "body": "Prototipo local.\n",
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    let result = response["result"].clone();
    assert_eq!(result["title"], "Mi proyecto");
    assert_eq!(result["kind"], "Project");
    assert_eq!(result["tags"], json!(["backend", "local"]));
    assert_eq!(result["links"], json!([]));

    // The file is named after the title; the id lives in the frontmatter and names nothing.
    let id = result["id"].as_str().unwrap();
    let path = result["path"].as_str().unwrap();
    assert_eq!(path, "Mi proyecto.md", "{result}");
    assert!(
        notes.join(path).is_file(),
        "a created note belongs in the notes root, not the workspace root"
    );
    assert_eq!(
        fs::read_dir(&notes).unwrap().count(),
        1,
        "one file, not a temp file beside it"
    );
    assert_eq!(
        fs::read_dir(workspace.path()).unwrap().count(),
        1,
        "nothing may land beside the notes root"
    );

    // The frontmatter carries what the request asked for, plus the generated id.
    let source = fs::read_to_string(notes.join(path)).unwrap();
    assert!(source.starts_with("---\n"), "{source}");
    assert!(source.contains(&format!("id: {id}")), "{source}");
    assert!(source.contains("title: Mi proyecto"), "{source}");
    assert!(source.contains("type: Project"), "{source}");
    assert!(source.contains("backend"), "{source}");
    assert!(source.contains("local"), "{source}");
    assert!(source.contains("Prototipo local."), "{source}");

    // The answer is already the note, so the client needs no follow-up request.
    let shown = server.request(json!({"id": 2, "cmd": "show", "note": path}));
    assert_eq!(shown["ok"], json!(true), "{shown}");
    assert_eq!(shown["result"], result);
    let listed = server.request(json!({"id": 3, "cmd": "list"}));
    assert_eq!(listed["result"]["notes"].as_array().unwrap().len(), 1);
    assert_eq!(listed["result"]["notes"][0]["title"], "Mi proyecto");

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn create_accepts_a_duplicate_title_and_defaults_the_type() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let first = server.request(json!({"id": 1, "cmd": "create", "title": "Kicker"}));
    assert_eq!(first["ok"], json!(true), "{first}");
    assert_eq!(first["result"]["kind"], "Note", "an omitted type is Note");
    assert_eq!(first["result"]["tags"], json!([]));

    // Two notes share a title on purpose: the next file gets a number instead of replacing the
    // first, so nothing is ever overwritten.
    assert_eq!(first["result"]["path"], "Kicker.md", "{first}");
    let second = server.request(json!({"id": 2, "cmd": "create", "title": "Kicker"}));
    assert_eq!(second["ok"], json!(true), "{second}");
    assert_eq!(
        second["result"]["path"], "Kicker 1.md",
        "a duplicate title must still be a distinct note"
    );
    let third = server.request(json!({"id": 3, "cmd": "create", "title": "Kicker"}));
    assert_eq!(third["ok"], json!(true), "{third}");
    assert_eq!(
        third["result"]["path"], "Kicker 2.md",
        "the column keeps counting: Note.md, Note 1.md, Note 2.md"
    );
    assert_eq!(
        fs::read_dir(workspace.path()).unwrap().count(),
        3,
        "every note is a real file of its own"
    );

    let listed = server.request(json!({"id": 4, "cmd": "list"}));
    let titles = listed["result"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .map(|note| note["title"].as_str().unwrap())
        .collect::<Vec<_>>();
    assert_eq!(titles, vec!["Kicker", "Kicker", "Kicker"]);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn create_rejects_a_request_it_cannot_honour_without_writing_a_file() {
    let workspace = tempdir().unwrap();
    let empty = fs::read_dir(workspace.path()).unwrap().count();
    let mut server = Server::open(workspace.path());

    let blank = server.request(json!({"id": 1, "cmd": "create", "title": "   "}));
    assert_eq!(blank["ok"], json!(false), "{blank}");
    assert!(
        blank["error"].as_str().unwrap().contains("title"),
        "{blank}"
    );

    let missing = server.request(json!({"id": 2, "cmd": "create"}));
    assert_eq!(missing["ok"], json!(false), "{missing}");
    assert!(
        missing["error"].as_str().unwrap().contains("title"),
        "{missing}"
    );

    let bad_tags = server.request(json!({
        "id": 3, "cmd": "create", "title": "Kicker", "tags": "backend"
    }));
    assert_eq!(bad_tags["ok"], json!(false), "{bad_tags}");
    assert!(
        bad_tags["error"].as_str().unwrap().contains("tags"),
        "{bad_tags}"
    );

    // A title made only of characters a file name cannot hold is refused, not written as `-.md`.
    let punctuation = server.request(json!({"id": 5, "cmd": "create", "title": "???"}));
    assert_eq!(punctuation["ok"], json!(false), "{punctuation}");
    assert!(
        punctuation["error"]
            .as_str()
            .unwrap()
            .contains("letter or a number"),
        "{punctuation}"
    );

    // A name that starts with a dot is a hidden file the vault never indexes, so it is refused
    // before a file the engine cannot read back is written.
    let hidden = server.request(json!({"id": 6, "cmd": "create", "title": ".NET"}));
    assert_eq!(hidden["ok"], json!(false), "{hidden}");
    assert!(
        hidden["error"]
            .as_str()
            .unwrap()
            .contains("cannot begin with a dot"),
        "{hidden}"
    );

    // None of the refused requests left anything behind, and the session still answers.
    assert_eq!(fs::read_dir(workspace.path()).unwrap().count(), empty);
    let listed = server.request(json!({"id": 4, "cmd": "list"}));
    assert_eq!(listed["result"]["notes"], json!([]));

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn create_names_the_file_after_the_title_as_it_was_written() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let cases = [
        // Capitals and spaces are the title, not something to fold away.
        ("Kotlin JVM", "Kotlin JVM.md"),
        // Accents are kept as written, never folded to ASCII.
        ("Reunión de Equipo", "Reunión de Equipo.md"),
        // Only the characters a file name cannot hold are dropped: `:` and `/` here.
        (
            "Diseño Ágil: café & código / 2024",
            "Diseño Ágil café & código  2024.md",
        ),
        // A trailing dot is not part of a name on every platform, so it is trimmed.
        ("Cierre.", "Cierre.md"),
        // A non-Latin title keeps its own script.
        ("日本語のノート", "日本語のノート.md"),
    ];
    for (index, (title, expected)) in cases.iter().enumerate() {
        let created = server.request(json!({"id": index + 1, "cmd": "create", "title": title}));
        assert_eq!(created["ok"], json!(true), "{created}");
        assert_eq!(created["result"]["path"], *expected, "{created}");
        assert_eq!(
            created["result"]["title"], *title,
            "the title is what the user wrote, never the file name: {created}"
        );
        assert!(
            workspace.path().join(expected).is_file(),
            "{expected} must be the file on disk: {created}"
        );
    }

    let (status, _, _) = server.close();
    assert!(status.success());
}

/// Every file under `root`, relative with `/`, so a test can say exactly what a move left behind.
fn files_under(root: &Path) -> Vec<String> {
    let mut files = Vec::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(directory) = stack.pop() {
        for entry in fs::read_dir(&directory).unwrap() {
            let entry = entry.unwrap();
            let path = entry.path();
            if entry.file_type().unwrap().is_dir() {
                stack.push(path);
            } else {
                files.push(
                    path.strip_prefix(root)
                        .unwrap()
                        .components()
                        .map(|part| part.as_os_str().to_str().unwrap())
                        .collect::<Vec<_>>()
                        .join("/"),
                );
            }
        }
    }
    files.sort();
    files
}

/// The files under [root] that are not inside the vault's own hidden folders —
/// `.trash`, the trash of `delete`, and `.onyx`, the snapshot store — relative with `/`.
fn files_outside_hidden(root: &Path) -> Vec<String> {
    files_under(root)
        .into_iter()
        .filter(|file| !file.starts_with(".trash/") && !file.starts_with(".onyx/"))
        .collect()
}

#[test]
fn delete_moves_the_note_into_the_vault_trash_and_answers_what_moved() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let body = "---\nid: alpine\ntitle: Alpine summit\ntype: Note\nstatus: active\n---\n\nCuerpo con bytes.\n";
    note_file(root, "alpine.md", body);
    // Same file name in another folder: the two notes can only be told apart by their path.
    note_file(
        root,
        "projects/alpine.md",
        "---\ntitle: Alpine copy\n---\n\nOtra nota.\n",
    );
    note_file(
        root,
        "cortex.md",
        "---\ntitle: Cortex\n---\n\nEnlaza [[Alpine summit]].\n",
    );

    let mut server = Server::open(root);
    let response = server.request(json!({"id": 1, "cmd": "delete", "note": "alpine.md"}));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(response["result"]["path"], "alpine.md");
    let trashed = response["result"]["trashed"].as_str().unwrap().to_owned();
    assert!(
        trashed.starts_with(".trash/"),
        "the trash lives in the vault: {trashed}"
    );
    assert!(trashed.ends_with("-alpine.md"), "{trashed}");
    assert_eq!(
        response["result"]["warnings"].as_array().unwrap().len(),
        1,
        "Cortex links to the note that just left: {response}"
    );
    assert!(
        response["result"]["warnings"][0]
            .as_str()
            .unwrap()
            .starts_with("cortex.md: Note not found"),
        "{response}"
    );

    // Nothing was deleted: the same bytes are at the trashed path, under the vault.
    assert_eq!(fs::read_to_string(root.join(&trashed)).unwrap(), body);
    assert_eq!(
        files_outside_hidden(root),
        vec!["cortex.md".to_owned(), "projects/alpine.md".to_owned()],
        "the note left the notes root and nothing else moved"
    );

    // The tree, the search and the graph no longer see it, even though it is still in the vault.
    let listed = server.request(json!({"id": 2, "cmd": "list"}));
    let titles = listed["result"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .map(|note| note["title"].as_str().unwrap())
        .collect::<Vec<_>>();
    // The listing keeps the order of the walk, which is the file name order.
    assert_eq!(titles, vec!["Cortex", "Alpine copy"], "{listed}");
    let searched = server.request(json!({"id": 3, "cmd": "search", "query": "Cuerpo con bytes"}));
    assert_eq!(searched["result"]["notes"], json!([]), "{searched}");
    let check = server.request(json!({"id": 4, "cmd": "check"}));
    assert_eq!(
        check["result"]["notes"], 2,
        "a trashed note is not indexed: {check}"
    );

    // The second note has the same file name and gets its own trashed path, folder included.
    let second = server.request(json!({"id": 5, "cmd": "delete", "note": "projects/alpine.md"}));
    assert_eq!(second["ok"], json!(true), "{second}");
    assert_eq!(second["result"]["path"], "projects/alpine.md");
    let other = second["result"]["trashed"].as_str().unwrap().to_owned();
    assert!(other.ends_with("-projects/alpine.md"), "{other}");
    assert_ne!(
        trashed, other,
        "two notes with one file name must not collide"
    );
    assert_eq!(
        fs::read_to_string(root.join(&other)).unwrap(),
        "---\ntitle: Alpine copy\n---\n\nOtra nota.\n"
    );
    assert_eq!(files_outside_hidden(root), vec!["cortex.md".to_owned()]);

    let (status, stderr, stray) = server.close();
    assert!(status.success(), "a delete must not end the session");
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn delete_puts_the_trash_beside_a_narrowed_notes_root_and_not_inside_it() {
    let workspace = tempdir().unwrap();
    let notes = workspace.path().join("notes");
    fs::create_dir_all(&notes).unwrap();
    fs::write(
        notes.join("alpha.md"),
        "---\ntitle: Alpha\n---\n\nCuerpo.\n",
    )
    .unwrap();

    let mut server = Server::open_with_notes_root(workspace.path(), "notes");
    let response = server.request(json!({"id": 1, "cmd": "delete", "note": "Alpha"}));
    assert_eq!(response["ok"], json!(true), "{response}");
    let trashed = response["result"]["trashed"].as_str().unwrap().to_owned();
    assert!(
        trashed.starts_with(".trash/") && trashed.ends_with("-alpha.md"),
        "the trash belongs to the vault, not to the notes root: {trashed}"
    );
    assert!(workspace.path().join(&trashed).is_file());
    let visible: Vec<String> = files_under(workspace.path())
        .into_iter()
        .filter(|file| !file.starts_with(".onyx/"))
        .collect();
    assert_eq!(
        visible,
        vec![trashed],
        "the notes root keeps no copy of the note"
    );
    let check = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(check["result"]["notes"], 0, "{check}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn delete_refuses_a_notes_root_that_escapes_the_vault() {
    let parent = tempdir().unwrap();
    let vault = parent.path().join("vault");
    fs::create_dir_all(&vault).unwrap();
    let loose = "---\ntitle: Loose\n---\n\nFuera del vault.\n";
    fs::write(parent.path().join("loose.md"), loose).unwrap();

    // A notes root of `..` reads notes from outside the vault. Trashing one of them would move a
    // file into a vault it did not come from, so the delete is refused before anything moves.
    let mut server = Server::open_at(&vault, Some(".."));
    let response = server.request(json!({"id": 1, "cmd": "delete", "note": "Loose"}));
    assert_eq!(response["ok"], json!(false), "{response}");
    let message = response["error"].as_str().unwrap();
    assert!(message.contains("outside the vault"), "{message}");
    assert_eq!(
        fs::read_to_string(parent.path().join("loose.md")).unwrap(),
        loose,
        "a refused delete leaves the original untouched"
    );
    assert_eq!(
        files_under(&vault),
        Vec::<String>::new(),
        "nothing may be written into the vault"
    );

    // The session is still usable.
    let after = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(after["ok"], json!(true), "{after}");
    assert_eq!(after["result"]["notes"], 1);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn rename_moves_the_file_and_rewrites_the_references_that_pointed_at_it() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    // The file name is not the title, so every reference below really does resolve through it.
    note_file(
        root,
        "k1.md",
        "---\nid: kotlin\ntitle: Kotlin\nstatus: active\ntags: [language]\n---\n\nLenguaje tipado.\n",
    );
    note_file(
        root,
        "cortex.md",
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin]], [[Kotlin|el lenguaje]] y [[Kotlin#Uso]].\n",
    );
    note_file(
        root,
        "profile.md",
        "---\ntitle: Profile\nrelations:\n  - predicate: USES\n    target: \"[[Kotlin]]\"\n  - predicate: DOCUMENTS\n    target: \"[[Kotlin#Uso]]\"\n---\n\nCuerpo.\n",
    );

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Kotlin", "title": "  Kotlin JVM  "
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(response["result"]["title"], "Kotlin JVM");
    assert_eq!(
        response["result"]["id"], "kotlin",
        "the id is not rewritten"
    );
    assert_eq!(
        response["result"]["path"], "Kotlin JVM.md",
        "the file is named after its title, as it was written"
    );
    assert_eq!(response["result"]["previous_path"], "k1.md");
    assert_eq!(response["result"]["kind"], "Note");
    assert_eq!(response["result"]["rewritten"], 2, "{response}");
    assert_eq!(
        response["result"]["rewritten_paths"],
        json!(["cortex.md", "profile.md"])
    );
    assert_eq!(response["result"]["broken_links"], 0, "{response}");

    // The file moved, keeps every byte it did not have to change, and its title followed.
    assert!(!root.join("k1.md").exists(), "the old file is gone");
    let renamed = "---\nid: kotlin\ntitle: Kotlin JVM\nstatus: active\ntags: [language]\n---\n\nLenguaje tipado.\n";
    assert_eq!(
        fs::read_to_string(root.join("Kotlin JVM.md")).unwrap(),
        renamed
    );
    assert_eq!(response["result"]["source"], renamed);

    // Every reference that resolved to the note names the file now, alias and suffix kept.
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin JVM]], [[Kotlin JVM|el lenguaje]] y [[Kotlin JVM#Uso]].\n"
    );
    assert_eq!(
        fs::read_to_string(root.join("profile.md")).unwrap(),
        "---\ntitle: Profile\nrelations:\n  - predicate: USES\n    target: \"[[Kotlin JVM]]\"\n  - predicate: DOCUMENTS\n    target: \"[[Kotlin JVM#Uso]]\"\n---\n\nCuerpo.\n"
    );

    // Nothing is left dangling: the rewritten references resolve to the note under its new name.
    let check = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(check["result"]["warnings"], json!([]), "{check}");
    let backlinks = server.request(json!({"id": 3, "cmd": "backlinks", "note": "Kotlin JVM"}));
    let mut sources = backlinks["result"]["backlinks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|edge| edge["source"]["path"].as_str().unwrap().to_owned())
        .collect::<Vec<_>>();
    sources.sort();
    sources.dedup();
    assert_eq!(sources, vec!["cortex.md", "profile.md"], "{backlinks}");

    // Renaming again moves the file again and rewrites the references the first rename wrote.
    let again = server.request(json!({
        "id": 4, "cmd": "rename", "note": "Kotlin JVM", "title": "Kotlin VM"
    }));
    assert_eq!(again["ok"], json!(true), "{again}");
    assert_eq!(again["result"]["path"], "Kotlin VM.md", "{again}");
    assert_eq!(again["result"]["previous_path"], "Kotlin JVM.md");
    assert_eq!(again["result"]["rewritten"], 2, "{again}");
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin VM]], [[Kotlin VM|el lenguaje]] y [[Kotlin VM#Uso]].\n"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn rename_leaves_a_reference_that_pointed_somewhere_else_alone() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    // `[[Kotlin]]` points at this note, which is not the one being renamed.
    note_file(
        root,
        "kotlin.md",
        "---\nid: kotlin\ntitle: Kotlin\n---\n\nLenguaje.\n",
    );
    note_file(
        root,
        "a1.md",
        "---\nid: alpine\ntitle: Alpine\n---\n\nCuerpo.\n",
    );
    note_file(
        root,
        "cortex.md",
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin]], [[Alpine]] y [[Missing]].\n",
    );

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Alpine", "title": "Kotlin"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["path"], "Kotlin 1.md",
        "a rename never overwrites the file that already has that name"
    );
    assert_eq!(response["result"]["title"], "Kotlin");

    // Only the reference that pointed at this note changed: the same-name one that pointed at
    // another note, and the one that was already dangling, are byte for byte what they were.
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin]], [[Kotlin 1]] y [[Missing]].\n"
    );
    assert_eq!(
        fs::read_to_string(root.join("kotlin.md")).unwrap(),
        "---\nid: kotlin\ntitle: Kotlin\n---\n\nLenguaje.\n"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn rename_preserves_crlf_and_the_frontmatter_keys_it_does_not_touch() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "kotlin.md",
        "---\r\nid: kotlin\r\ntitle: Kotlin\r\nstatus: active\r\n---\r\n\r\nCuerpo.\r\n",
    );
    note_file(
        root,
        "cortex.md",
        "---\r\ntitle: Cortex\r\n---\r\n\r\nUsa [[Kotlin]].\r\n",
    );

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Kotlin", "title": "Kotlin JVM"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        fs::read_to_string(root.join("Kotlin JVM.md")).unwrap(),
        "---\r\nid: kotlin\r\ntitle: Kotlin JVM\r\nstatus: active\r\n---\r\n\r\nCuerpo.\r\n",
        "the line endings of the block are not rewritten"
    );
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\r\ntitle: Cortex\r\n---\r\n\r\nUsa [[Kotlin JVM]].\r\n",
        "the note that links here keeps its own line endings and every other byte"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn a_legacy_uuid_named_note_gains_a_name_when_it_is_renamed() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let legacy = "6c1f8d0e-8f4c-4d2b-9d39-0b6a8f2f1c11.md";
    note_file(
        root,
        legacy,
        "---\nid: 6c1f8d0e-8f4c-4d2b-9d39-0b6a8f2f1c11\ntitle: Alpine\n---\n\nCuerpo.\n",
    );
    note_file(
        root,
        "cortex.md",
        "---\ntitle: Cortex\n---\n\nUsa [[Alpine]].\n",
    );

    let mut server = Server::open(root);
    // The uuid-named note is indexed and reachable exactly as before.
    let listed = server.request(json!({"id": 1, "cmd": "list"}));
    assert_eq!(listed["result"]["notes"][0]["path"], legacy, "{listed}");

    let response = server.request(json!({
        "id": 2, "cmd": "rename", "note": "Alpine", "title": "Alpine Ridge"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(response["result"]["path"], "Alpine Ridge.md", "{response}");
    assert_eq!(
        response["result"]["id"], "6c1f8d0e-8f4c-4d2b-9d39-0b6a8f2f1c11",
        "the id stays the stable reference"
    );
    assert_eq!(
        fs::read_to_string(root.join("Alpine Ridge.md")).unwrap(),
        "---\nid: 6c1f8d0e-8f4c-4d2b-9d39-0b6a8f2f1c11\ntitle: Alpine Ridge\n---\n\nCuerpo.\n"
    );
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Alpine Ridge]].\n"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn rename_rejects_an_empty_title_and_leaves_the_file_alone() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let original = "---\nid: alpine\ntitle: Alpine\n---\n\nCuerpo.\n";
    note_file(root, "alpine.md", original);

    let mut server = Server::open(root);
    let blank = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Alpine", "title": "   "
    }));
    assert_eq!(blank["ok"], json!(false), "{blank}");
    assert!(
        blank["error"].as_str().unwrap().contains("title"),
        "{blank}"
    );

    let missing = server.request(json!({"id": 2, "cmd": "rename", "note": "Alpine"}));
    assert_eq!(missing["ok"], json!(false), "{missing}");
    assert!(
        missing["error"].as_str().unwrap().contains("title"),
        "{missing}"
    );

    // A title nothing can be made of is refused, not turned into `-.md`.
    let punctuation = server.request(json!({
        "id": 3, "cmd": "rename", "note": "Alpine", "title": "!!!"
    }));
    assert_eq!(punctuation["ok"], json!(false), "{punctuation}");
    assert!(
        punctuation["error"]
            .as_str()
            .unwrap()
            .contains("letter or a number"),
        "{punctuation}"
    );

    // Renaming to a hidden name is refused by the same rule `create` uses, and moves nothing.
    let hidden = server.request(json!({
        "id": 6, "cmd": "rename", "note": "Alpine", "title": ".hidden"
    }));
    assert_eq!(hidden["ok"], json!(false), "{hidden}");
    assert!(
        hidden["error"]
            .as_str()
            .unwrap()
            .contains("cannot begin with a dot"),
        "{hidden}"
    );

    let unknown = server.request(json!({
        "id": 4, "cmd": "rename", "note": "Missing", "title": "Otro"
    }));
    assert_eq!(unknown["ok"], json!(false), "{unknown}");
    assert!(
        unknown["error"].as_str().unwrap().contains("not found"),
        "{unknown}"
    );

    assert_eq!(
        fs::read_to_string(root.join("alpine.md")).unwrap(),
        original
    );
    assert_eq!(
        fs::read_dir(root).unwrap().count(),
        1,
        "nothing else was left behind"
    );
    // The session still answers after the refusals.
    let shown = server.request(json!({"id": 5, "cmd": "show", "note": "Alpine"}));
    assert_eq!(shown["ok"], json!(true), "{shown}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn rename_of_a_note_without_a_title_key_only_moves_the_file() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "loose.md", "Sin frontmatter.\n");
    note_file(
        root,
        "bare.md",
        "---\nid: bare\nstatus: draft\n---\n\nCuerpo.\n",
    );

    let mut server = Server::open(root);
    let loose = server.request(json!({
        "id": 1, "cmd": "rename", "note": "loose", "title": "Loose note"
    }));
    assert_eq!(loose["ok"], json!(true), "{loose}");
    assert_eq!(loose["result"]["id"], Value::Null, "no id is invented");
    assert_eq!(loose["result"]["path"], "Loose note.md");
    assert_eq!(
        loose["result"]["title"], "Loose note",
        "a note without a title key is titled by its file name, which is what now names it"
    );
    assert_eq!(
        fs::read_to_string(root.join("Loose note.md")).unwrap(),
        "Sin frontmatter.\n",
        "the file name is the title, so nothing is added to a note that has none"
    );

    let bare = server.request(json!({
        "id": 2, "cmd": "rename", "note": "bare", "title": "Bare note"
    }));
    assert_eq!(bare["ok"], json!(true), "{bare}");
    assert_eq!(
        fs::read_to_string(root.join("Bare note.md")).unwrap(),
        "---\nid: bare\nstatus: draft\n---\n\nCuerpo.\n",
        "a note without a title key keeps the block it had, byte for byte"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn a_title_that_needs_yaml_quoting_is_written_as_yaml() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "note.md", "---\nid: n\ntitle: Note\n---\n\nCuerpo.\n");

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Note", "title": "Estado: activo #1"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(response["result"]["title"], "Estado: activo #1");
    assert_eq!(
        response["result"]["path"], "Estado activo #1.md",
        "{response}"
    );
    assert_eq!(
        response["result"]["frontmatter"]["title"], "Estado: activo #1",
        "the block must still parse as YAML: {response}"
    );
    let check = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(check["result"]["warnings"], json!([]), "{check}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn rename_keeps_every_line_around_the_title_untouched() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(
        root,
        "note.md",
        "---\nid: n\ndescription: |\n  First line.\n  Second line.\ntitle: Alpine\n\n# Why it exists\ntype: Note\n---\n\nCuerpo.\n",
    );

    let mut server = Server::open(root);
    let response = server.request(json!({
        "id": 1, "cmd": "rename", "note": "Alpine", "title": "Alpine ridge"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        fs::read_to_string(root.join("Alpine ridge.md")).unwrap(),
        "---\nid: n\ndescription: |\n  First line.\n  Second line.\ntitle: Alpine ridge\n\n# Why it exists\ntype: Note\n---\n\nCuerpo.\n",
        "only the title line changed: a block value and a comment are other lines, not its value"
    );
    assert_eq!(
        response["result"]["frontmatter"]["description"],
        "First line.\nSecond line.\n"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

/// The snapshot files the store keeps for one note, sorted oldest first.
fn snapshot_names_of(workspace: &Path, note: &str) -> Vec<String> {
    let directory = workspace.join(".onyx").join("snapshots").join(note);
    let Ok(entries) = fs::read_dir(&directory) else {
        return Vec::new();
    };
    let mut names = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        if name.ends_with(".md") {
            names.push(name);
        }
    }
    names.sort();
    names
}

/// The content of one snapshot file of one note.
fn snapshot_content(workspace: &Path, note: &str, name: &str) -> String {
    fs::read_to_string(
        workspace
            .join(".onyx")
            .join("snapshots")
            .join(note)
            .join(name),
    )
    .unwrap()
}

#[test]
fn every_write_takes_a_snapshot_of_the_content_it_replaces_and_none_is_indexed() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "kotlin.md", KOTLIN);
    note_file(root, "cortex.md", CORTEX);
    let mut server = Server::open(root);

    // A body edit snapshots the content it replaces, byte for byte.
    let saved = server.request(json!({
        "id": 1, "cmd": "set-body", "note": "Kotlin", "body": "Lenguaje renovado.\n"
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    let names = snapshot_names_of(root, "kotlin.md");
    assert_eq!(names.len(), 1, "one write, one snapshot: {names:?}");
    assert!(names[0].ends_with("-set-body.md"), "{names:?}");
    assert_eq!(snapshot_content(root, "kotlin.md", &names[0]), KOTLIN);

    // A properties edit snapshots the content it replaces, frontmatter included.
    let saved = server.request(json!({
        "id": 2, "cmd": "set-properties", "note": "Kotlin",
        "ops": [{"set": "status", "value": "done"}],
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    let names = snapshot_names_of(root, "kotlin.md");
    assert_eq!(names.len(), 2, "{names:?}");
    assert!(names[1].ends_with("-set-properties.md"), "{names:?}");
    assert_eq!(
        snapshot_content(root, "kotlin.md", &names[1]),
        "---\nid: kotlin\ntitle: Kotlin\ntype: Technology\ntags: [language]\n---\n\nLenguaje renovado.\n"
    );

    // A single-property write snapshots too, and a no-op write — one that does not
    // touch the file at all — takes none.
    let saved = server.request(json!({
        "id": 3, "cmd": "set-property", "note": "Kotlin", "key": "absent", "remove": true
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    assert_eq!(
        snapshot_names_of(root, "kotlin.md").len(),
        2,
        "a write that changes nothing takes no snapshot"
    );
    let saved = server.request(json!({
        "id": 4, "cmd": "set-property", "note": "Kotlin", "key": "status", "value": "draft"
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    let names = snapshot_names_of(root, "kotlin.md");
    assert_eq!(names.len(), 3, "{names:?}");
    assert!(names[2].ends_with("-set-property.md"), "{names:?}");

    // A new note is snapshotted in the state it was born in: empty.
    let created = server.request(json!({"id": 5, "cmd": "new-note", "path": "ideas/hoy.md"}));
    assert_eq!(created["ok"], true, "{created}");
    let new_note_names = snapshot_names_of(root, "ideas/hoy.md");
    assert_eq!(
        new_note_names.len(),
        1,
        "the empty state is the note's first snapshot: {new_note_names:?}"
    );
    assert!(
        new_note_names[0].ends_with("-new-note.md"),
        "{new_note_names:?}"
    );
    assert_eq!(
        snapshot_content(root, "ideas/hoy.md", &new_note_names[0]),
        ""
    );

    // Every snapshot is also a manifest the store keeps beside its content file.
    let manifest = fs::read_to_string(
        root.join(".onyx")
            .join("snapshots")
            .join("kotlin.md")
            .join(names[2].replace(".md", ".json")),
    )
    .unwrap();
    let manifest: Value = serde_json::from_str(&manifest).unwrap();
    assert_eq!(manifest["path"], "kotlin.md", "{manifest}");
    assert_eq!(manifest["op"], "set-property", "{manifest}");
    assert!(
        manifest["timestamp"].as_str().unwrap().contains("T"),
        "{manifest}"
    );

    // And none of it is indexed: the vault still answers with exactly its notes, the
    // tree never shows the hidden store, and the counts do not move.
    let check = server.request(json!({"id": 6, "cmd": "check"}));
    assert_eq!(check["result"]["notes"], 3, "{check}");
    let tree = server.request(json!({"id": 7, "cmd": "tree"}));
    let paths: Vec<&str> = tree["result"]["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["path"].as_str().unwrap())
        .collect();
    assert_eq!(
        paths,
        vec!["cortex.md", "ideas", "ideas/hoy.md", "kotlin.md"],
        "{tree}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn move_and_rename_snapshot_the_moved_note_and_every_note_they_rewrite() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let kotlin = "---\nid: kotlin\ntitle: Kotlin\n---\n\nLenguaje.\n";
    note_file(root, "langs/kotlin.md", kotlin);
    let reader = "---\ntitle: Lector\n---\n\nLee [[langs/kotlin]].\n";
    note_file(root, "reader.md", reader);
    let mut server = Server::open(root);

    let moved = server.request(json!({
        "id": 1, "cmd": "move", "path": "langs/kotlin.md", "new_path": "languages/kotlin.md"
    }));
    assert_eq!(moved["ok"], true, "{moved}");

    // The moved note is snapshotted at the path it arrived at, with the bytes it had.
    let names = snapshot_names_of(root, "languages/kotlin.md");
    assert_eq!(names.len(), 1, "{names:?}");
    assert!(names[0].ends_with("-move.md"), "{names:?}");
    assert_eq!(
        snapshot_content(root, "languages/kotlin.md", &names[0]),
        kotlin
    );

    // And so is every note whose references were rewritten, before the rewrite.
    let names = snapshot_names_of(root, "reader.md");
    assert_eq!(names.len(), 1, "{names:?}");
    assert_eq!(snapshot_content(root, "reader.md", &names[0]), reader);

    let renamed = server.request(json!({
        "id": 2, "cmd": "rename", "note": "languages/kotlin", "title": "Kotlin JVM"
    }));
    assert_eq!(renamed["ok"], true, "{renamed}");

    // The renamed note is snapshotted under the name it has now, and the notes that
    // followed it under theirs — each with the content the rename replaced.
    let names = snapshot_names_of(root, "languages/Kotlin JVM.md");
    assert_eq!(names.len(), 1, "{names:?}");
    assert!(names[0].ends_with("-rename.md"), "{names:?}");
    assert_eq!(
        snapshot_content(root, "languages/Kotlin JVM.md", &names[0]),
        kotlin
    );
    let names = snapshot_names_of(root, "reader.md");
    assert_eq!(names.len(), 2, "{names:?}");
    assert!(names[1].ends_with("-rename.md"), "{names:?}");
    assert_eq!(
        snapshot_content(root, "reader.md", &names[1]),
        "---\ntitle: Lector\n---\n\nLee [[languages/kotlin]].\n"
    );

    // Snapshots follow the note's path, so the history is where the note is now.
    let listed = server.request(json!({"id": 3, "cmd": "snapshots", "note": "Kotlin JVM"}));
    assert_eq!(listed["ok"], true, "{listed}");
    assert_eq!(
        listed["result"]["path"], "languages/Kotlin JVM.md",
        "{listed}"
    );
    assert_eq!(
        listed["result"]["snapshots"].as_array().unwrap().len(),
        1,
        "{listed}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn trash_and_delete_snapshot_the_content_before_it_leaves_the_vault() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let alpine = "---\nid: alpine\ntitle: Alpine\n---\n\nCuerpo con bytes.\n";
    note_file(root, "alpine.md", alpine);
    note_file(root, "beta.md", "---\ntitle: Beta\n---\n\nCuerpo beta.\n");
    let mut server = Server::open(root);

    // An in-vault delete snapshots the note before its file moves to .trash.
    let deleted = server.request(json!({"id": 1, "cmd": "delete", "note": "Alpine"}));
    assert_eq!(deleted["ok"], true, "{deleted}");
    let names = snapshot_names_of(root, "alpine.md");
    assert_eq!(names.len(), 1, "{names:?}");
    assert!(names[0].ends_with("-delete.md"), "{names:?}");
    assert_eq!(snapshot_content(root, "alpine.md", &names[0]), alpine);
    let check = server.request(json!({"id": 2, "cmd": "check"}));
    assert_eq!(check["result"]["notes"], 1, "{check}");

    // A note the OS trash takes is snapshotted before it leaves; a trash that is
    // refused — no OS trash — snapshots nothing, because nothing left.
    let trashed = server.request(json!({"id": 3, "cmd": "trash", "path": "beta.md"}));
    if cfg!(target_os = "macos") {
        assert_eq!(trashed["ok"], true, "{trashed}");
        let names = snapshot_names_of(root, "beta.md");
        assert_eq!(names.len(), 1, "{names:?}");
        assert!(names[0].ends_with("-trash.md"), "{names:?}");
        assert_eq!(
            snapshot_content(root, "beta.md", &names[0]),
            "---\ntitle: Beta\n---\n\nCuerpo beta.\n"
        );
    } else {
        assert_eq!(trashed["ok"], false, "{trashed}");
        assert!(
            snapshot_names_of(root, "beta.md").is_empty(),
            "a refused trash leaves the note and takes no snapshot"
        );
    }

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn a_folder_the_trash_takes_snapshots_every_note_under_it() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "archive/a.md", "---\ntitle: A\n---\n\nCuerpo A.\n");
    note_file(
        root,
        "archive/deep/b.md",
        "---\ntitle: B\n---\n\nCuerpo B.\n",
    );
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "trash", "path": "archive"}));
    if cfg!(target_os = "macos") {
        assert_eq!(response["ok"], true, "{response}");
        for (note, body) in [
            ("archive/a.md", "---\ntitle: A\n---\n\nCuerpo A.\n"),
            ("archive/deep/b.md", "---\ntitle: B\n---\n\nCuerpo B.\n"),
        ] {
            let names = snapshot_names_of(root, note);
            assert_eq!(names.len(), 1, "{note}: {names:?}");
            assert!(names[0].ends_with("-trash.md"), "{names:?}");
            assert_eq!(snapshot_content(root, note, &names[0]), body);
        }
        let check = server.request(json!({"id": 2, "cmd": "check"}));
        assert_eq!(check["result"]["notes"], 0, "{check}");
    } else {
        assert_eq!(response["ok"], false, "{response}");
        assert!(snapshot_names_of(root, "archive/a.md").is_empty());
        assert!(snapshot_names_of(root, "archive/deep/b.md").is_empty());
    }

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn snapshots_are_bounded_at_fifty_per_note_and_the_oldest_is_pruned() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "kotlin.md", KOTLIN);
    let mut server = Server::open(root);

    for turn in 1..=55 {
        let saved = server.request(json!({
            "id": turn, "cmd": "set-body", "note": "Kotlin", "body": format!("Turn {turn}.\n")
        }));
        assert_eq!(saved["ok"], true, "turn {turn}: {saved}");
    }

    // Fifty snapshots stay; the fifty-five writes left the first five behind.
    let names = snapshot_names_of(root, "kotlin.md");
    assert_eq!(names.len(), 50, "{:?}\n", names.first());
    let listed = server.request(json!({"id": 56, "cmd": "snapshots", "note": "Kotlin"}));
    assert_eq!(listed["ok"], true, "{listed}");
    assert_eq!(listed["result"]["snapshots"].as_array().unwrap().len(), 50);

    // The newest snapshot holds the content the last write replaced, and the oldest
    // one that survived is the sixth write's — the content of the fifth turn: the
    // fifty-five writes pruned their own first five snapshots, oldest first.
    let names = snapshot_names_of(root, "kotlin.md");
    assert_eq!(names.len(), 50, "{names:?}");
    assert_eq!(
        snapshot_content(root, "kotlin.md", &names[0]),
        "---\nid: kotlin\ntitle: Kotlin\ntype: Technology\ntags: [language]\n---\n\nTurn 5.\n"
    );
    assert_eq!(
        snapshot_content(root, "kotlin.md", &names[49]),
        "---\nid: kotlin\ntitle: Kotlin\ntype: Technology\ntags: [language]\n---\n\nTurn 54.\n"
    );

    // Restoring the newest snapshot brings back the last write's previous content.
    let restored =
        server.request(json!({"id": 57, "cmd": "restore-snapshot", "note": "Kotlin", "index": 0}));
    assert_eq!(restored["ok"], true, "{restored}");
    assert!(
        restored["result"]["source"]
            .as_str()
            .unwrap()
            .ends_with("Turn 54.\n"),
        "{restored}"
    );

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn snapshots_list_in_reverse_chronological_order_with_index_timestamp_and_op() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "kotlin.md", KOTLIN);
    note_file(root, "cortex.md", CORTEX);
    let mut server = Server::open(root);

    server.request(json!({"id": 1, "cmd": "set-body", "note": "Kotlin", "body": "Uno.\n"}));
    server.request(json!({
        "id": 2, "cmd": "set-properties", "note": "Kotlin",
        "ops": [{"set": "status", "value": "done"}],
    }));
    server.request(
        json!({"id": 3, "cmd": "set-property", "note": "Kotlin", "key": "weight", "value": 7}),
    );

    let listed = server.request(json!({"id": 4, "cmd": "snapshots", "note": "Kotlin"}));
    assert_eq!(listed["ok"], true, "{listed}");
    assert_eq!(listed["result"]["path"], "kotlin.md", "{listed}");
    let snapshots = listed["result"]["snapshots"].as_array().unwrap();
    assert_eq!(snapshots.len(), 3, "{listed}");
    let ops: Vec<&str> = snapshots
        .iter()
        .map(|s| s["op"].as_str().unwrap())
        .collect();
    assert_eq!(
        ops,
        vec!["set-property", "set-properties", "set-body"],
        "{listed}"
    );
    let stamps: Vec<&str> = snapshots
        .iter()
        .map(|s| s["timestamp"].as_str().unwrap())
        .collect();
    let mut sorted = stamps.clone();
    sorted.sort();
    sorted.reverse();
    assert_eq!(stamps, sorted, "newest first: {listed}");
    for (index, snapshot) in snapshots.iter().enumerate() {
        assert_eq!(snapshot["index"], index, "{snapshot}");
    }

    // A note without snapshots answers an empty list, not an error.
    let empty = server.request(json!({"id": 5, "cmd": "snapshots", "note": "Cortex"}));
    assert_eq!(empty["ok"], true, "{empty}");
    assert_eq!(empty["result"]["snapshots"], json!([]), "{empty}");

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn restore_snapshot_writes_the_snapshot_bytes_exactly_and_takes_its_own_snapshot() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let original = "---\ntitle: A\n---\n\nuno\n";
    note_file(root, "a.md", original);
    let mut server = Server::open(root);

    // Two writes: a property that set-body would preserve, and a body it would replace.
    server.request(json!({
        "id": 1, "cmd": "set-properties", "note": "a.md", "ops": [{"set": "status", "value": "active"}]
    }));
    server.request(json!({"id": 2, "cmd": "set-body", "note": "a.md", "body": "dos\n"}));
    let with_status = "---\ntitle: A\nstatus: active\n---\n\ndos\n";
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), with_status);

    // Restoring the first snapshot rewrites the WHOLE file with the snapshot bytes:
    // unlike set-body, the frontmatter the note has now is not preserved.
    let restored =
        server.request(json!({"id": 3, "cmd": "restore-snapshot", "note": "a.md", "index": 1}));
    assert_eq!(restored["ok"], true, "{restored}");
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), original);

    // The restore is itself a write through the normal path: what it replaced is
    // snapshotted first, exactly like a body edit.
    let listed = server.request(json!({"id": 4, "cmd": "snapshots", "note": "a.md"}));
    let snapshots = listed["result"]["snapshots"].as_array().unwrap();
    assert_eq!(snapshots.len(), 3, "{listed}");
    assert_eq!(snapshots[0]["op"], "restore-snapshot", "{listed}");
    assert_eq!(snapshots[1]["op"], "set-body", "{listed}");
    assert_eq!(snapshots[2]["op"], "set-properties", "{listed}");

    // Restoring that newest snapshot brings the file back to what the restore replaced.
    let restored =
        server.request(json!({"id": 5, "cmd": "restore-snapshot", "note": "a.md", "index": 0}));
    assert_eq!(restored["ok"], true, "{restored}");
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), with_status);

    // An index without a snapshot is refused, and the file stays as it is.
    let missing =
        server.request(json!({"id": 6, "cmd": "restore-snapshot", "note": "a.md", "index": 9}));
    assert_eq!(missing["ok"], false, "{missing}");
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), with_status);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn the_hidden_snapshots_directory_is_refused_like_any_hidden_entry() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "kotlin.md", KOTLIN);
    let mut server = Server::open(root);
    server.request(json!({"id": 1, "cmd": "set-body", "note": "Kotlin", "body": "Uno.\n"}));
    assert!(!snapshot_names_of(root, "kotlin.md").is_empty());

    // A trash of the store is refused by the same rule that refuses every hidden path.
    let trashed = server.request(json!({"id": 2, "cmd": "trash", "path": ".onyx/snapshots"}));
    assert_eq!(trashed["ok"], false, "{trashed}");
    assert!(
        trashed["error"].as_str().unwrap().contains("hidden"),
        "{trashed}"
    );
    // So is a delete: the store is not a note the graph ever indexed.
    let deleted = server.request(json!({"id": 3, "cmd": "delete", "note": ".onyx/snapshots"}));
    assert_eq!(deleted["ok"], false, "{deleted}");
    // And a move would hide it from the indexer, so it is refused too.
    let moved = server.request(json!({
        "id": 4, "cmd": "move", "path": ".onyx/snapshots", "new_path": "snapshots"
    }));
    assert_eq!(moved["ok"], false, "{moved}");

    // Nothing was touched: the store still holds the snapshot it had.
    assert_eq!(snapshot_names_of(root, "kotlin.md").len(), 1);

    let (status, _, _) = server.close();
    assert!(status.success());
}

#[test]
fn templates_config_defaults_when_the_config_file_is_missing() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({"id": 1, "cmd": "templates-config"}));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"],
        json!({
            "folder": "Templates",
            "date_format": "YYYY-MM-DD",
            "time_format": "HH:mm",
        }),
        "{response}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn templates_config_saves_atomically_and_rejects_an_invalid_update() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let mut server = Server::open(root);
    let expected = json!({
        "folder": "Snippets",
        "date_format": "DD/MM/YYYY",
        "time_format": "HH:mm",
    });

    let saved = server.request(json!({
        "id": 1,
        "cmd": "set-templates-config",
        "folder": "Snippets",
        "date_format": "DD/MM/YYYY",
        "time_format": "HH:mm",
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    assert_eq!(saved["result"], expected, "{saved}");

    let config_path = root.join(".onyx/templates.json");
    assert_eq!(
        serde_json::from_str::<Value>(&fs::read_to_string(&config_path).unwrap()).unwrap(),
        expected
    );
    let loaded = server.request(json!({"id": 2, "cmd": "templates-config"}));
    assert_eq!(loaded["result"], expected, "{loaded}");

    let rejected = server.request(json!({
        "id": 3,
        "cmd": "set-templates-config",
        "folder": "../outside",
        "date_format": "YYYY-MM-DD",
        "time_format": "HH:mm",
    }));
    assert_eq!(rejected["ok"], false, "{rejected}");
    assert_eq!(
        serde_json::from_str::<Value>(&fs::read_to_string(config_path).unwrap()).unwrap(),
        expected
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn templates_lists_visible_markdown_paths_recursively_in_order() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "Templates/zeta.md", "Zeta\n");
    note_file(root, "Templates/nested/alpha.MD", "Alpha\n");
    note_file(root, "Templates/nested/readme.txt", "Not a template\n");
    note_file(root, "Templates/.hidden.md", "Hidden\n");
    note_file(root, "Templates/nested/.private.md", "Private\n");
    note_file(root, "outside.md", "Outside the template folder\n");
    #[cfg(unix)]
    {
        std::os::unix::fs::symlink("nested", root.join("Templates/nested-link")).unwrap();
        std::os::unix::fs::symlink("../outside.md", root.join("Templates/outside-link.md"))
            .unwrap();
    }
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "templates"}));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"]["templates"],
        json!(["Templates/nested/alpha.MD", "Templates/zeta.md"]),
        "{response}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn template_reads_preserve_source_and_reject_unsafe_paths() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let source = "---\ntitle: Bonjour\n---\n\n{{title}} — café\n";
    note_file(root, "Templates/nested/bonjour.md", source);
    note_file(root, "Templates/.hidden.md", "Hidden\n");
    note_file(root, "outside.md", "Outside the template folder\n");
    #[cfg(unix)]
    std::os::unix::fs::symlink("../../outside.md", root.join("Templates/nested/linked.md"))
        .unwrap();
    let mut server = Server::open(root);

    let read = server.request(json!({
        "id": 1,
        "cmd": "read-template",
        "path": "Templates/nested/bonjour.md",
    }));
    assert_eq!(read["ok"], true, "{read}");
    assert_eq!(
        read["result"]["path"], "Templates/nested/bonjour.md",
        "{read}"
    );
    assert_eq!(read["result"]["source"], source, "{read}");

    for (id, path) in [
        (2, "Templates/../../outside.md"),
        (3, "Templates/.hidden.md"),
        (4, "outside.md"),
    ] {
        let rejected = server.request(json!({"id": id, "cmd": "read-template", "path": path}));
        assert_eq!(rejected["ok"], false, "{rejected}");
    }
    let absolute_path = root.join("outside.md").to_string_lossy().into_owned();
    let rejected = server.request(json!({
        "id": 5,
        "cmd": "read-template",
        "path": absolute_path,
    }));
    assert_eq!(rejected["ok"], false, "{rejected}");
    #[cfg(unix)]
    {
        let rejected = server.request(json!({
            "id": 6,
            "cmd": "read-template",
            "path": "Templates/nested/linked.md",
        }));
        assert_eq!(rejected["ok"], false, "{rejected}");
    }

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn templates_are_empty_when_the_configured_folder_is_missing() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({"id": 1, "cmd": "templates"}));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(response["result"]["templates"], json!([]), "{response}");

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn templates_config_and_paths_use_the_configured_notes_root() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    note_file(root, "notes/Snippets/daily.md", "Daily\n");
    let mut server = Server::open_with_notes_root(root, "notes");

    let saved = server.request(json!({
        "id": 1,
        "cmd": "set-templates-config",
        "folder": "Snippets",
        "date_format": "YYYY-MM-DD",
        "time_format": "HH:mm",
    }));
    assert_eq!(saved["ok"], true, "{saved}");
    let listed = server.request(json!({"id": 2, "cmd": "templates"}));
    assert_eq!(
        listed["result"]["templates"],
        json!(["Snippets/daily.md"]),
        "{listed}"
    );
    assert!(root.join("notes/.onyx/templates.json").is_file());
    assert!(!root.join(".onyx/templates.json").exists());

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn templates_config_rejects_invalid_persisted_folders() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let config_contents =
        r#"{"folder":"../outside","date_format":"YYYY-MM-DD","time_format":"HH:mm"}"#;
    fs::create_dir(root.join(".onyx")).unwrap();
    let config_path = root.join(".onyx/templates.json");
    fs::write(&config_path, config_contents).unwrap();
    let mut server = Server::open(root);

    let response = server.request(json!({"id": 1, "cmd": "templates-config"}));

    assert_eq!(response["ok"], false, "{response}");
    assert_eq!(fs::read_to_string(config_path).unwrap(), config_contents);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[cfg(unix)]
#[test]
fn templates_config_refuses_symlinked_storage_for_reads_and_writes() {
    let workspace = tempdir().unwrap();
    let external = tempdir().unwrap();
    let root = workspace.path();
    let external_config = external.path().join("templates.json");
    let external_contents =
        r#"{"folder":"Templates","date_format":"YYYY-MM-DD","time_format":"HH:mm"}"#;
    fs::write(&external_config, external_contents).unwrap();
    let mut server = Server::open(root);

    std::os::unix::fs::symlink(external.path(), root.join(".onyx")).unwrap();
    let linked_directory = server.request(json!({"id": 1, "cmd": "templates-config"}));
    assert_eq!(linked_directory["ok"], false, "{linked_directory}");
    fs::remove_file(root.join(".onyx")).unwrap();

    fs::create_dir(root.join(".onyx")).unwrap();
    std::os::unix::fs::symlink(&external_config, root.join(".onyx/templates.json")).unwrap();
    let linked_file = server.request(json!({"id": 2, "cmd": "templates-config"}));
    assert_eq!(linked_file["ok"], false, "{linked_file}");
    let rejected_write = server.request(json!({
        "id": 3,
        "cmd": "set-templates-config",
        "folder": "Templates",
        "date_format": "YYYY-MM-DD",
        "time_format": "HH:mm",
    }));
    assert_eq!(rejected_write["ok"], false, "{rejected_write}");
    assert_eq!(
        fs::read_to_string(external_config).unwrap(),
        external_contents
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn daily_notes_config_defaults_to_vault_root_and_standard_date_format() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({"id": 1, "cmd": "daily-notes-config"}));

    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"],
        json!({
            "folder": "",
            "date_format": "YYYY-MM-DD",
            "template": null,
        }),
        "{response}"
    );

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn daily_note_creates_in_its_configured_folder_and_reopens_without_overwriting() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let configured = server.request(json!({
        "id": 1,
        "cmd": "set-daily-notes-config",
        "folder": "Journal/Daily",
        "date_format": "DD.MM.YYYY",
        "template": null,
    }));
    assert_eq!(configured["ok"], true, "{configured}");

    let created = server.request(json!({
        "id": 2,
        "cmd": "daily-note",
        "title": "11.12.2026",
        "body": "Expanded template body.\n",
    }));
    assert_eq!(created["ok"], true, "{created}");
    assert_eq!(created["result"]["path"], "Journal/Daily/11.12.2026.md");
    assert_eq!(created["result"]["title"], "11.12.2026");
    let path = workspace
        .path()
        .join(created["result"]["path"].as_str().unwrap());
    let original = fs::read_to_string(&path).unwrap();
    assert!(original.contains("Expanded template body."), "{original}");

    let reopened = server.request(json!({
        "id": 3,
        "cmd": "daily-note",
        "title": "11.12.2026",
        "body": "This must not replace the existing note.\n",
    }));
    assert_eq!(reopened["ok"], true, "{reopened}");
    assert_eq!(reopened["result"]["path"], created["result"]["path"]);
    assert_eq!(fs::read_to_string(path).unwrap(), original);

    let listed = server.request(json!({"id": 4, "cmd": "list"}));
    assert_eq!(listed["result"]["notes"].as_array().unwrap().len(), 1);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn daily_note_date_format_can_create_nested_paths_without_changing_the_note_title() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let configured = server.request(json!({
        "id": 1,
        "cmd": "set-daily-notes-config",
        "folder": "Journal",
        "date_format": "YYYY/MM/DD",
        "template": null,
    }));
    assert_eq!(configured["ok"], true, "{configured}");

    let created = server.request(json!({
        "id": 2,
        "cmd": "daily-note",
        "title": "11",
        "date_path": "2026/12/11",
        "body": "Daily body.\n",
    }));
    assert_eq!(created["ok"], true, "{created}");
    assert_eq!(created["result"]["path"], "Journal/2026/12/11.md");
    assert_eq!(created["result"]["title"], "11");
    assert!(workspace.path().join("Journal/2026/12/11.md").is_file());

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn daily_note_rejects_unsafe_date_paths_without_writing() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());
    let configured = server.request(json!({
        "id": 1,
        "cmd": "set-daily-notes-config",
        "folder": "Journal",
        "date_format": "YYYY-MM-DD",
        "template": null,
    }));
    assert_eq!(configured["ok"], true, "{configured}");

    let invalid_paths = [
        "../escape",
        "/absolute",
        "2026/../11",
        "2026/./11",
        "2026/.hidden/11",
        "2026//11",
        "2026\\12\\11",
        "2026/\u{0001}/11",
    ];
    for (index, date_path) in invalid_paths.into_iter().enumerate() {
        let response = server.request(json!({
            "id": index + 2,
            "cmd": "daily-note",
            "title": "11",
            "date_path": date_path,
            "body": "Must not be written.\n",
        }));
        assert_eq!(response["ok"], false, "{date_path:?}: {response}");
    }
    assert!(!workspace.path().join("Journal/11.md").exists());
    assert!(!workspace.path().join("escape.md").exists());

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[cfg(unix)]
#[test]
fn daily_note_refuses_a_symlinked_folder() {
    let workspace = tempdir().unwrap();
    let external = tempdir().unwrap();
    let mut server = Server::open(workspace.path());
    std::os::unix::fs::symlink(external.path(), workspace.path().join("Linked")).unwrap();
    let configured = server.request(json!({
        "id": 1,
        "cmd": "set-daily-notes-config",
        "folder": "Linked",
        "date_format": "YYYY-MM-DD",
        "template": null,
    }));
    assert_eq!(configured["ok"], true, "{configured}");

    let response = server.request(json!({
        "id": 2,
        "cmd": "daily-note",
        "title": "2026-12-11",
        "body": "Must not escape the vault.\n",
    }));

    assert_eq!(response["ok"], false, "{response}");
    assert!(
        response["error"].as_str().unwrap().contains("symlink"),
        "{response}"
    );
    assert_eq!(fs::read_dir(external.path()).unwrap().count(), 0);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn daily_notes_config_rejects_unsafe_paths_without_persisting() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());
    let invalid_configs = [
        ("../outside", "YYYY-MM-DD", None),
        ("", "", None),
        ("", "/YYYY", None),
        ("", "C:/YYYY", None),
        ("", "YYYY/../MM", None),
        ("", "YYYY/./MM", None),
        ("", "YYYY/.hidden/MM", None),
        ("", "YYYY//MM", None),
        ("", "YYYY\\MM", None),
        ("", "YYYY/\u{0001}/MM", None),
        ("", "YYYY-MM-DD", Some("../Templates/daily.md")),
    ];

    for (index, (folder, date_format, template)) in invalid_configs.into_iter().enumerate() {
        let response = server.request(json!({
            "id": index + 1,
            "cmd": "set-daily-notes-config",
            "folder": folder,
            "date_format": date_format,
            "template": template,
        }));
        assert_eq!(response["ok"], false, "{response}");
    }
    assert!(!workspace.path().join(".onyx/daily-notes.json").exists());

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[cfg(unix)]
#[test]
fn daily_notes_config_refuses_a_symlinked_config_file() {
    let workspace = tempdir().unwrap();
    let external = tempdir().unwrap();
    let config_directory = workspace.path().join(".onyx");
    let external_config = external.path().join("daily-notes.json");
    let original = r#"{"folder":"external","date_format":"YYYY-MM-DD","template":null}"#;
    fs::create_dir(&config_directory).unwrap();
    fs::write(&external_config, original).unwrap();
    std::os::unix::fs::symlink(&external_config, config_directory.join("daily-notes.json"))
        .unwrap();
    let mut server = Server::open(workspace.path());

    for (id, request) in [
        (1, json!({"cmd": "daily-notes-config"})),
        (
            2,
            json!({
                "cmd": "set-daily-notes-config",
                "folder": "Journal/Daily",
                "date_format": "YYYY-MM-DD",
                "template": null,
            }),
        ),
    ] {
        let mut request = request;
        request["id"] = json!(id);
        let response = server.request(request);
        assert_eq!(response["ok"], false, "{response}");
        assert!(
            response["error"].as_str().unwrap().contains("symlink"),
            "{response}"
        );
    }
    assert_eq!(fs::read_to_string(external_config).unwrap(), original);

    let (status, stderr, stray) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_ands_note_filters_and_returns_excerpt() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Projects/Release plan.md",
        "---\ntags: [saas]\n---\n\nReview the release plan.\n",
    );
    note_file(
        workspace.path(),
        "Journal/Release plan.md",
        "---\ntags: [personal]\n---\n\nReview the release plan.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "path:\"Projects\" line:\"release plan\"",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([{
            "title": "Release plan",
            "path": "Projects/Release plan.md",
            "type": "note",
            "snippets": [{"line": 5, "text": "Review the release plan."}],
        }]),
        "all query clauses must match and the body excerpt must use a one-based file line"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_bare_terms_match_title_path_and_body() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Projects/Release plan.md",
        "---\ntags: [saas]\n---\n\nReview the release plan.\n",
    );
    note_file(
        workspace.path(),
        "Journal/Weekly.md",
        "Other content.\nReview the release plan.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "release plan",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([
            {
                "title": "Weekly",
                "path": "Journal/Weekly.md",
                "type": "note",
                "snippets": [{"line": 2, "text": "Review the release plan."}],
            },
            {
                "title": "Release plan",
                "path": "Projects/Release plan.md",
                "type": "note",
                "snippets": [{"line": 5, "text": "Review the release plan."}],
            },
        ]),
        "bare terms must be combined and matched case-insensitively across note metadata and body"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_file_operator_matches_filename_only() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Projects/Release plan.md",
        "---\ntitle: Project overview\n---\n\nUnrelated body.\n",
    );
    note_file(
        workspace.path(),
        "Archive/Other.md",
        "---\ntitle: Release plan\n---\n\nRelease plan in the body.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "file:\"release plan\"",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([{
            "title": "Project overview",
            "path": "Projects/Release plan.md",
            "type": "note",
            "snippets": [],
        }]),
        "file: searches the filename, not the note title or body"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_content_operator_matches_only_markdown_body() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Projects/Release plan.md",
        "---\ntitle: Release plan\n---\n\nUnrelated body.\n",
    );
    note_file(
        workspace.path(),
        "Journal/Weekly.md",
        "---\ntitle: Weekly\n---\n\nReview the release plan.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "content:\"release plan\"",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([{
            "title": "Weekly",
            "path": "Journal/Weekly.md",
            "type": "note",
            "snippets": [{"line": 5, "text": "Review the release plan."}],
        }]),
        "content: searches only Markdown body text and returns its matching line"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_tag_operator_matches_frontmatter_and_inline_but_not_code() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Frontmatter.md",
        "---\ntags: [saas]\n---\n\nFrontmatter tag.\n",
    );
    note_file(
        workspace.path(),
        "Inline.md",
        "A note with the #backend tag.\n",
    );
    note_file(workspace.path(), "Code.md", "```text\n#hidden\n```\n");
    let mut server = Server::open(workspace.path());

    let frontmatter = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "tag:#saas",
    }));
    let inline = server.request(json!({
        "id": 2,
        "cmd": "global-search",
        "query": "tag:#backend",
    }));
    let code = server.request(json!({
        "id": 3,
        "cmd": "global-search",
        "query": "tag:#hidden",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(frontmatter["ok"], json!(true), "{frontmatter}");
    assert_eq!(
        frontmatter["result"]["results"][0]["path"],
        "Frontmatter.md"
    );
    assert_eq!(inline["ok"], json!(true), "{inline}");
    assert_eq!(inline["result"]["results"][0]["path"], "Inline.md");
    assert_eq!(code["ok"], json!(true), "{code}");
    assert_eq!(code["result"]["results"], json!([]));
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_unknown_prefix_is_treated_as_literal_text() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Notes/Custom.md",
        "The status:ready value is literal text.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "status:ready",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([{
            "title": "Custom",
            "path": "Notes/Custom.md",
            "type": "note",
            "snippets": [{"line": 1, "text": "The status:ready value is literal text."}],
        }]),
        "unrecognized prefixes remain literal instead of becoming query errors"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_bare_quoted_phrase_matches_as_one_literal() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Journal/Weekly.md",
        "The release plan is current.\nA plan for later is separate.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "\"release plan\"",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["results"],
        json!([{
            "title": "Weekly",
            "path": "Journal/Weekly.md",
            "type": "note",
            "snippets": [{"line": 1, "text": "The release plan is current."}],
        }]),
        "quoted free text must match as a phrase rather than as independent terms"
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_rejects_malformed_queries_with_clear_errors() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "Notes/Release.md",
        "The release plan is current.\n",
    );
    let mut server = Server::open(workspace.path());

    let unclosed_quote = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "content:\"release plan",
    }));
    let empty_operator = server.request(json!({
        "id": 2,
        "cmd": "global-search",
        "query": "path:",
    }));
    let empty_query = server.request(json!({
        "id": 3,
        "cmd": "global-search",
        "query": "   ",
    }));
    let empty_phrase = server.request(json!({
        "id": 4,
        "cmd": "global-search",
        "query": "\"\"",
    }));
    let (status, stderr, stray) = server.close();

    assert_eq!(unclosed_quote["ok"], json!(false));
    assert!(
        unclosed_quote["error"]
            .as_str()
            .unwrap()
            .contains("unclosed quote")
    );
    assert_eq!(empty_operator["ok"], json!(false));
    assert!(
        empty_operator["error"]
            .as_str()
            .unwrap()
            .contains("nonempty value")
    );
    assert_eq!(empty_query["ok"], json!(false));
    assert!(
        empty_query["error"]
            .as_str()
            .unwrap()
            .contains("nonempty search query")
    );
    assert_eq!(empty_phrase["ok"], json!(false));
    assert!(
        empty_phrase["error"]
            .as_str()
            .unwrap()
            .contains("must not be empty")
    );
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}

#[test]
fn global_search_returns_attachment_names_but_never_searches_attachment_content() {
    let workspace = tempdir().unwrap();
    let attachment = workspace.path().join("assets/cover.pdf");
    fs::create_dir_all(attachment.parent().unwrap()).unwrap();
    fs::write(
        &attachment,
        b"%PDF-1.7 fake attachment bytes with secret content",
    )
    .unwrap();
    note_file(
        workspace.path(),
        "Notes/Project.md",
        "A project note with no matching text.\n",
    );
    let mut server = Server::open(workspace.path());

    let by_name = server.request(json!({
        "id": 1,
        "cmd": "global-search",
        "query": "file:\"cover.pdf\"",
    }));
    let by_path = server.request(json!({
        "id": 2,
        "cmd": "global-search",
        "query": "path:assets",
    }));
    let by_text = server.request(json!({
        "id": 3,
        "cmd": "global-search",
        "query": "cover",
    }));
    let by_content = server.request(json!({
        "id": 4,
        "cmd": "global-search",
        "query": "content:secret",
    }));
    let (status, stderr, stray) = server.close();

    for response in [&by_name, &by_path, &by_text, &by_content] {
        assert_eq!(response["ok"], json!(true), "{response}");
    }
    assert_eq!(
        by_name["result"]["results"],
        json!([{
            "title": "cover.pdf",
            "path": "assets/cover.pdf",
            "type": "attachment",
            "snippets": [],
        }]),
    );
    assert_eq!(by_path["result"]["results"], by_name["result"]["results"]);
    assert_eq!(by_text["result"]["results"], by_name["result"]["results"]);
    assert_eq!(by_content["result"]["results"], json!([]));
    assert!(status.success());
    assert_eq!(stderr, "");
    assert_eq!(stray, "");
}
