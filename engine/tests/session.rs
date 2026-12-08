//! The library session and the `serve` process answer with the same line.
//!
//! Every assertion compares the line `Session::exchange` builds with the line the real
//! binary writes to its stdout for the same request on the same vault, so the in-process
//! dispatcher a mobile host uses cannot drift from the protocol a desktop client reads.

use onyx_cli::Session;
use serde_json::Value;
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::path::Path;
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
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

/// A `serve` process, so the library answer can be compared with the shipped one.
struct Server {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
}

impl Server {
    fn open(workspace: &Path, notes_root: &str) -> Self {
        let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
            .arg("--workspace")
            .arg(workspace)
            .arg("--notes-root")
            .arg(notes_root)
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

    /// One request line in, exactly one response line out, without its newline.
    fn exchange(&mut self, line: &str) -> String {
        writeln!(self.stdin, "{line}").expect("writing a request line");
        self.stdin.flush().expect("flushing a request line");
        let mut response = String::new();
        let read = self
            .stdout
            .read_line(&mut response)
            .expect("reading one response line");
        assert!(read > 0, "serve closed stdout before answering {line:?}");
        response.trim_end_matches('\n').to_owned()
    }

    fn close(mut self) -> std::process::ExitStatus {
        drop(self.stdin);
        self.child.wait().unwrap()
    }
}

fn note_file(root: &Path, name: &str, contents: &str) {
    let path = root.join(name);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, contents).unwrap();
}

/// One response line with its measured `millis` taken out, for comparing two runs of one request.
fn without_millis(line: &str) -> Value {
    let mut answer: Value = serde_json::from_str(line).expect("a response line is JSON");
    if let Some(result) = answer.get_mut("result").and_then(Value::as_object_mut) {
        result.remove("millis");
    }
    answer
}

/// Three notes, three edges, and two unresolved body links.
fn broken_vault() -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "cortex.md", CORTEX);
    note_file(dir.path(), "projects/profile-tailors.md", PROFILE);
    dir
}

#[test]
fn the_session_answers_the_same_line_the_serve_process_answers() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root, ".");
    let mut session = Session::open(root, Path::new(".")).expect("the vault opens");

    let requests = [
        r#"{"id":1,"cmd":"check"}"#,
        r#"{"id":"dos","cmd":"list","type":"Technology"}"#,
        r#"{"id":[3],"cmd":"search","query":"lenguaje","type":"Technology"}"#,
        r#"{"id":4,"cmd":"graph"}"#,
        r#"{"id":5,"cmd":"graph","note":"Kotlin","direction":"incoming","predicate":"links","type":"Project"}"#,
        r#"{"id":6,"cmd":"shared","left":"Cortex","right":"Profile Tailors","predicate":"USES"}"#,
        r#"{"id":null,"cmd":"show","note":"Profile Tailors"}"#,
        r#"{"id":7,"cmd":"backlinks","note":"Kotlin"}"#,
        r#"{"id":8,"cmd":"show","note":"Missing"}"#,
        r#"{"id":9,"cmd":"search","query":"   "}"#,
        r#"{"id":10,"cmd":"graph","direction":"sideways"}"#,
        r#"{"id":11,"cmd":"nope"}"#,
        "{not json",
    ];

    for request in requests {
        assert_eq!(
            session.exchange(request),
            server.exchange(request),
            "the session and serve must answer the same line for {request}"
        );
    }

    assert!(
        server.close().success(),
        "serve must exit 0 when stdin closes"
    );
}

#[test]
fn both_surfaces_answer_the_whole_graph_and_the_layout_with_the_same_lines() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root, ".");
    let mut session = Session::open(root, Path::new(".")).expect("the vault opens");

    for request in [
        r#"{"id":1,"cmd":"graph-all"}"#,
        r#"{"id":2,"cmd":"layout"}"#,
        r#"{"id":3,"cmd":"layout","seed":4,"iterations":3,"budget":3,"tolerance":0}"#,
    ] {
        // The one field that may differ is the time the simulation took, which is measured around
        // this call and is not the same twice; everything the picture is made of must be.
        assert_eq!(
            without_millis(&session.exchange(request)),
            without_millis(&server.exchange(request)),
            "the session and serve must answer the same line for {request}"
        );
    }

    assert!(
        server.close().success(),
        "serve must exit 0 when stdin closes"
    );
}

#[test]
fn a_resumed_layout_continues_the_picture_the_previous_answer_described() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root, ".");

    let first = server
        .exchange(r#"{"id":1,"cmd":"layout","seed":5,"iterations":2,"budget":4,"tolerance":0}"#);
    let first: Value = serde_json::from_str(&first).unwrap();
    let points = serde_json::to_string(&first["result"]["points"]).unwrap();
    let second = server.exchange(&format!(
        r#"{{"id":2,"cmd":"layout","seed":5,"iterations":2,"budget":4,"offset":2,"tolerance":0,"points":{points}}}"#
    ));
    let second: Value = serde_json::from_str(&second).unwrap();

    assert_eq!(first["result"]["offset"].as_u64(), Some(2));
    assert_eq!(
        second["result"]["offset"].as_u64(),
        Some(4),
        "the second call must continue the schedule, not restart it"
    );
    assert_eq!(second["result"]["converged"].as_bool(), Some(false));
    assert!(server.close().success());
}

#[test]
fn both_surfaces_write_the_body_and_answer_the_saved_note() {
    let dir = broken_vault();
    let root = dir.path();
    let mut server = Server::open(root, ".");
    let mut session = Session::open(root, Path::new(".")).expect("the vault opens");

    for request in [
        r#"{"id":1,"cmd":"set-body","note":"Kotlin","body":"Lenguaje tipado y estatico.\n"}"#,
        r#"{"id":2,"cmd":"show","note":"Kotlin"}"#,
        r#"{"id":3,"cmd":"check"}"#,
    ] {
        assert_eq!(
            session.exchange(request),
            server.exchange(request),
            "saving and re-reading must agree for {request}"
        );
    }

    assert!(
        fs::read_to_string(root.join("kotlin.md"))
            .unwrap()
            .contains("tipado y estatico"),
        "the body was written"
    );
    assert!(server.close().success());
}

#[test]
fn an_open_rejects_the_notes_roots_serve_refuses_to_start_on() {
    let parent = tempdir().unwrap();
    let missing = parent.path().join("not-a-vault");
    let error = Session::open(&missing, Path::new("."))
        .err()
        .expect("a missing notes root fails the open")
        .to_string();
    assert_eq!(
        error,
        format!("Notes root does not exist: {}", missing.display())
    );
    // The same message the process prints, so a host reports one wording.
    let output = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(&missing)
        .arg("serve")
        .output()
        .unwrap();
    assert!(!output.status.success());
    assert!(output.stdout.is_empty());
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        format!("Error: {error}\n")
    );

    let dir = tempdir().unwrap();
    let file = dir.path().join("notes.md");
    fs::write(&file, "No es un directorio.\n").unwrap();
    let error = Session::open(dir.path(), Path::new("notes.md"))
        .err()
        .expect("a notes root that is a file fails the open")
        .to_string();
    assert_eq!(
        error,
        format!("Notes root is not a directory: {}", file.display())
    );
}

#[test]
fn an_empty_directory_is_a_valid_session_and_a_subdirectory_narrows_it() {
    // An existing directory without Markdown is a valid, empty vault.
    let empty = tempdir().unwrap();
    let mut session = Session::open(empty.path(), Path::new(".")).expect("an empty vault opens");
    assert_eq!(
        session.exchange(r#"{"id":1,"cmd":"check"}"#),
        r#"{"id":1,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}"#
    );

    // A notes root narrows indexing to the subdirectory it names.
    let dir = broken_vault();
    let notes = dir.path().join("projects");
    let mut narrowed =
        Session::open(dir.path(), Path::new("projects")).expect("a subdirectory notes root opens");
    assert_eq!(narrowed.root(), notes);
    let served: serde_json::Value = serde_json::from_slice(
        &Command::new(env!("CARGO_BIN_EXE_onyx"))
            .arg("--workspace")
            .arg(dir.path())
            .arg("--notes-root")
            .arg("projects")
            .args(["--json", "check"])
            .output()
            .unwrap()
            .stdout,
    )
    .unwrap();
    let response: serde_json::Value =
        serde_json::from_str(&narrowed.exchange(r#"{"id":1,"cmd":"check"}"#)).unwrap();
    assert_eq!(response["ok"], true, "{response}");
    assert_eq!(
        response["result"], served,
        "a narrowed session must index what the --json check indexes"
    );
    assert_eq!(response["result"]["notes"], 1);
}
