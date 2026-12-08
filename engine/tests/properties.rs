//! `set-property`: one frontmatter key set or removed through the real protocol.
//!
//! The frontmatter is edited as text over the span of the affected entry, never by rebuilding the
//! document from the model, so every assertion here reads the file back from disk and compares it
//! byte for byte with the text the note had.

use serde_json::{Value, json};
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::path::Path;
use std::process::{Child, ChildStdin, ChildStdout, Command, ExitStatus, Stdio};
use tempfile::tempdir;

/// A long-lived `onyx serve` child, answered line by line.
struct Server {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
}

impl Server {
    fn open(workspace: &Path) -> Self {
        let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
            .arg("--workspace")
            .arg(workspace)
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

    fn request(&mut self, request: Value) -> Value {
        writeln!(self.stdin, "{}", serde_json::to_string(&request).unwrap()).expect("a request");
        self.stdin.flush().expect("flushing the request");
        let mut line = String::new();
        let read = self.stdout.read_line(&mut line).expect("one response line");
        assert!(read > 0, "serve closed stdout before answering");
        serde_json::from_str(&line).unwrap_or_else(|error| {
            panic!("every stdout line must be one JSON response, got {line:?} ({error})")
        })
    }

    fn close(mut self) -> (ExitStatus, String) {
        drop(self.stdin);
        let mut stderr = String::new();
        use std::io::Read;
        self.child
            .stderr
            .take()
            .unwrap()
            .read_to_string(&mut stderr)
            .unwrap();
        (self.child.wait().unwrap(), stderr)
    }
}

fn note_file(root: &Path, name: &str, contents: &str) {
    let path = root.join(name);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, contents).unwrap();
}

fn read(root: &Path, name: &str) -> String {
    fs::read_to_string(root.join(name)).unwrap()
}

/// A block with a comment, unknown keys, several quoting styles and a nested list.
const RICH: &str = "---
# The keys the engine models come first, then the ones it does not.
id: alpine
title: \"Alpine: a note\"
type: Note
status: 'active'
tags: [draft]
custom:
  nested: true
relations:
  - predicate: USES
    target: \"[[Kotlin]]\"
---

Body with [[Kotlin]].
";

#[test]
fn set_property_changes_one_existing_value_and_leaves_every_other_byte() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", RICH);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine: a note", "key": "status", "value": "done"
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    let expected = RICH.replace("status: 'active'", "status: done");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        expected,
        "only the entry of the changed key may differ"
    );
    // The answer is the note as it now reads, in the same shape `show` publishes.
    assert_eq!(response["result"]["source"], json!(expected), "{response}");
    assert_eq!(response["result"]["frontmatter"]["status"], json!("done"));
    // The keys the engine does not model survive, with their order and their spelling.
    assert_eq!(
        response["result"]["frontmatter"],
        json!({
            "custom": {"nested": true},
            "id": "alpine",
            "relations": [{"predicate": "USES", "target": "[[Kotlin]]"}],
            "status": "done",
            "tags": ["draft"],
            "title": "Alpine: a note",
            "type": "Note",
        }),
        "{response}"
    );
    assert_eq!(response["result"]["title"], json!("Alpine: a note"));
    assert_eq!(response["result"]["links"], json!(["Kotlin"]));

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn set_property_appends_a_key_the_note_does_not_have() {
    let workspace = tempdir().unwrap();
    let before = "---\nid: alpine\ntitle: Alpine\n---\n\nBody.\n";
    note_file(workspace.path(), "alpine.md", before);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "author", "value": "Alguien"
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\nid: alpine\ntitle: Alpine\nauthor: Alguien\n---\n\nBody.\n"
    );
    assert_eq!(
        response["result"]["frontmatter"]["author"],
        json!("Alguien")
    );

    // The same key twice is the same entry, not a second one: a block cannot hold both.
    let again = server.request(json!({
        "id": 2, "cmd": "set-property", "note": "Alpine", "key": "author", "value": "Otra"
    }));
    assert_eq!(again["ok"], json!(true), "{again}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\nid: alpine\ntitle: Alpine\nauthor: Otra\n---\n\nBody.\n"
    );
    server.close();
}

#[test]
fn set_property_removes_a_key_and_nothing_else() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", RICH);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine: a note", "key": "status", "remove": true
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        RICH.replace("status: 'active'\n", ""),
        "removing a key removes its entry and nothing else"
    );
    assert!(
        response["result"]["frontmatter"].get("status").is_none(),
        "{response}"
    );
    assert_eq!(response["result"]["frontmatter"]["tags"], json!(["draft"]));
    server.close();
}

#[test]
fn removing_a_key_that_owns_a_list_takes_the_whole_entry() {
    // A block sequence may sit at the key's own indentation; it belongs to the key above it, so a
    // removal that stops at the key's line would leave an orphan list behind.
    let workspace = tempdir().unwrap();
    let before = "---\ntitle: Alpine\ntags:\n- draft\n- private\nauthor: Alguien\n---\n\nBody.\n";
    note_file(workspace.path(), "alpine.md", before);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "tags", "remove": true
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\ntitle: Alpine\nauthor: Alguien\n---\n\nBody.\n"
    );
    assert_eq!(
        response["result"]["frontmatter"]["author"],
        json!("Alguien")
    );
    server.close();
}

#[test]
fn a_note_without_frontmatter_gains_a_block() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "loose.md", "Just a body.\n");
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "loose", "key": "status", "value": "active"
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        read(workspace.path(), "loose.md"),
        "---\nstatus: active\n---\n\nJust a body.\n"
    );
    assert_eq!(response["result"]["frontmatter"]["status"], json!("active"));
    assert_eq!(response["result"]["title"], json!("loose"));

    // A block the note never had holds nothing to remove: the file is left exactly as it was.
    let untouched = server.request(json!({
        "id": 2, "cmd": "set-property", "note": "loose", "key": "author", "remove": true
    }));
    assert_eq!(untouched["ok"], json!(true), "{untouched}");
    assert_eq!(
        read(workspace.path(), "loose.md"),
        "---\nstatus: active\n---\n\nJust a body.\n"
    );
    server.close();
}

#[test]
fn set_property_keeps_crlf_line_endings() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "alpine.md",
        "---\r\ntitle: Alpine\r\nstatus: active\r\n---\r\n\r\nBody.\r\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "status", "value": "done"
    }));
    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\r\ntitle: Alpine\r\nstatus: done\r\n---\r\n\r\nBody.\r\n"
    );

    // An added key is written with the line ending the block already uses.
    let added = server.request(json!({
        "id": 2, "cmd": "set-property", "note": "Alpine", "key": "author", "value": "Alguien"
    }));
    assert_eq!(added["ok"], json!(true), "{added}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\r\ntitle: Alpine\r\nstatus: done\r\nauthor: Alguien\r\n---\r\n\r\nBody.\r\n"
    );
    server.close();
}

#[test]
fn a_value_with_a_colon_and_a_quote_is_written_as_yaml() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "alpine.md",
        "---\ntitle: Alpine\n---\n\nBody.\n",
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1,
        "cmd": "set-property",
        "note": "Alpine",
        "key": "quote",
        "value": "He said: \"hi\" # and nothing else"
    }));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["frontmatter"]["quote"],
        json!("He said: \"hi\" # and nothing else"),
        "the value must read back exactly as it was sent: {response}"
    );
    let written = read(workspace.path(), "alpine.md");
    let line = written
        .lines()
        .find(|line| line.starts_with("quote:"))
        .unwrap_or_else(|| panic!("no quote entry in {written:?}"));
    assert_eq!(
        line, "quote: \"He said: \\\"hi\\\" # and nothing else\"",
        "a value that would not survive as a plain scalar is quoted"
    );
    // Everything else is where it was.
    assert_eq!(
        written,
        "---\ntitle: Alpine\nquote: \"He said: \\\"hi\\\" # and nothing else\"\n---\n\nBody.\n"
    );
    server.close();
}

#[test]
fn the_type_sent_is_the_type_stored() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "alpine.md",
        "---\ntitle: Alpine\nweight: 3\ncode: abc\ndraft: false\n---\n\nBody.\n",
    );
    let mut server = Server::open(workspace.path());

    // A JSON number stays a number, a JSON string that looks like one stays a string.
    let number = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "weight", "value": 7
    }));
    assert_eq!(number["ok"], json!(true), "{number}");
    assert_eq!(number["result"]["frontmatter"]["weight"], json!(7));
    assert!(
        number["result"]["frontmatter"]["weight"].is_i64(),
        "{number}"
    );

    let text = server.request(json!({
        "id": 2, "cmd": "set-property", "note": "Alpine", "key": "code", "value": "7"
    }));
    assert_eq!(text["ok"], json!(true), "{text}");
    assert_eq!(text["result"]["frontmatter"]["code"], json!("7"));
    assert!(text["result"]["frontmatter"]["code"].is_string(), "{text}");

    let flag = server.request(json!({
        "id": 3, "cmd": "set-property", "note": "Alpine", "key": "draft", "value": true
    }));
    assert_eq!(
        flag["result"]["frontmatter"]["draft"],
        json!(true),
        "{flag}"
    );

    let list = server.request(json!({
        "id": 4, "cmd": "set-property", "note": "Alpine", "key": "tags", "value": ["a", "b c", 7]
    }));
    assert_eq!(list["ok"], json!(true), "{list}");
    assert_eq!(
        list["result"]["frontmatter"]["tags"],
        json!(["a", "b c", 7])
    );

    // A date-looking string is quoted, so the file holds a string and not a timestamp.
    let date = server.request(json!({
        "id": 5, "cmd": "set-property", "note": "Alpine", "key": "since", "value": "2024-01-02"
    }));
    assert_eq!(date["ok"], json!(true), "{date}");
    assert_eq!(date["result"]["frontmatter"]["since"], json!("2024-01-02"));
    assert!(date["result"]["frontmatter"]["since"].is_string(), "{date}");

    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\ntitle: Alpine\nweight: 7\ncode: \"7\"\ndraft: true\ntags: [a, b c, 7]\nsince: \"2024-01-02\"\n---\n\nBody.\n"
    );
    server.close();
}

#[test]
fn set_property_refuses_an_empty_key_and_the_id() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", RICH);
    let mut server = Server::open(workspace.path());

    for (key, value, message) in [
        ("", json!("x"), "A property needs a key"),
        ("   ", json!("x"), "A property needs a key"),
        (
            "id",
            json!("otra"),
            "The id of a note cannot be changed from its properties: its vault refers to the note by it",
        ),
    ] {
        let response = server.request(json!({
            "id": key, "cmd": "set-property", "note": "Alpine: a note", "key": key, "value": value
        }));
        assert_eq!(
            response["ok"],
            json!(false),
            "{key:?} must be refused: {response}"
        );
        assert_eq!(response["error"], json!(message), "{key:?}");
    }

    // The identity cannot be removed either.
    let removed = server.request(json!({
        "id": 4, "cmd": "set-property", "note": "Alpine: a note", "key": "id", "remove": true
    }));
    assert_eq!(removed["ok"], json!(false), "{removed}");

    // Nothing was written by any of them.
    assert_eq!(read(workspace.path(), "alpine.md"), RICH);
    server.close();
}

#[test]
fn a_request_without_a_usable_value_is_refused_without_writing() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", RICH);
    let mut server = Server::open(workspace.path());

    let cases = [
        json!({"id": 1, "cmd": "set-property", "note": "Alpine: a note", "key": "status"}),
        json!({"id": 2, "cmd": "set-property", "note": "Alpine: a note", "key": "status",
               "value": {"nested": 1}}),
        json!({"id": 3, "cmd": "set-property", "note": "Alpine: a note", "key": "status",
               "value": "x", "remove": true}),
        json!({"id": 4, "cmd": "set-property", "note": "Alpine: a note", "key": "status",
               "value": ["a", ["b"]]}),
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

    assert_eq!(read(workspace.path(), "alpine.md"), RICH);
    server.close();
}

#[test]
fn a_key_that_needs_quoting_is_found_again_on_the_next_edit() {
    // A key ending in a colon has to be written quoted, and a second edit must replace that entry
    // rather than append a duplicate the block could not hold.
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "alpine.md",
        "---\ntitle: Alpine\n---\n\nBody.\n",
    );
    let mut server = Server::open(workspace.path());

    let first = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "period:", "value": "daily"
    }));
    assert_eq!(first["ok"], json!(true), "{first}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\ntitle: Alpine\n\"period:\": daily\n---\n\nBody.\n"
    );

    let second = server.request(json!({
        "id": 2, "cmd": "set-property", "note": "Alpine", "key": "period:", "value": "weekly"
    }));
    assert_eq!(second["ok"], json!(true), "{second}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\ntitle: Alpine\n\"period:\": weekly\n---\n\nBody.\n"
    );
    assert_eq!(second["result"]["frontmatter"]["period:"], json!("weekly"));

    let removed = server.request(json!({
        "id": 3, "cmd": "set-property", "note": "Alpine", "key": "period:", "remove": true
    }));
    assert_eq!(removed["ok"], json!(true), "{removed}");
    assert_eq!(
        read(workspace.path(), "alpine.md"),
        "---\ntitle: Alpine\n---\n\nBody.\n"
    );
    server.close();
}

#[test]
fn a_block_that_cannot_hold_the_edit_is_refused_before_the_write() {
    // A flow mapping has no entry line to replace, so appending to it would leave a document that
    // no longer parses. The engine refuses instead of writing a note it could not read back.
    let workspace = tempdir().unwrap();
    let before = "---\n{id: alpine, title: Alpine}\n---\n\nBody.\n";
    note_file(workspace.path(), "alpine.md", before);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Alpine", "key": "status", "value": "active"
    }));

    assert_eq!(response["ok"], json!(false), "{response}");
    assert_eq!(read(workspace.path(), "alpine.md"), before);
    // The session is still usable for the notes it can edit.
    let shown = server.request(json!({"id": 2, "cmd": "show", "note": "Alpine"}));
    assert_eq!(shown["ok"], json!(true), "{shown}");
    server.close();
}

#[test]
fn an_unknown_note_is_refused() {
    let workspace = tempdir().unwrap();
    note_file(workspace.path(), "alpine.md", RICH);
    let mut server = Server::open(workspace.path());

    let response = server.request(json!({
        "id": 1, "cmd": "set-property", "note": "Missing", "key": "status", "value": "x"
    }));

    assert_eq!(response["ok"], json!(false), "{response}");
    assert!(
        response["error"].as_str().unwrap().contains("not found"),
        "{response}"
    );
    assert_eq!(read(workspace.path(), "alpine.md"), RICH);
    server.close();
}
