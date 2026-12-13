use serde_json::{Value, json};
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::path::Path;
use std::process::{Child, ChildStdin, ChildStdout, Command, ExitStatus, Stdio};
use tempfile::tempdir;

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
        Self {
            stdin: child.stdin.take().unwrap(),
            stdout: BufReader::new(child.stdout.take().unwrap()),
            child,
        }
    }

    fn request(&mut self, request: Value) -> Value {
        writeln!(self.stdin, "{}", serde_json::to_string(&request).unwrap()).unwrap();
        self.stdin.flush().unwrap();
        let mut line = String::new();
        assert!(self.stdout.read_line(&mut line).unwrap() > 0);
        serde_json::from_str(&line).unwrap()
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

fn note_file(root: &Path, path: &str, source: &str) {
    let path = root.join(path);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, source).unwrap();
}

fn listed_note<'a>(response: &'a Value, title: &str) -> &'a Value {
    response["result"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|note| note["title"] == title)
        .unwrap_or_else(|| panic!("{title} is missing from {response}"))
}

#[test]
fn starred_state_is_stored_outside_notes_and_tracks_note_paths() {
    let workspace = tempdir().unwrap();
    let original = "---\ntitle: Plain\n---\n\nBody stays.\n";
    note_file(workspace.path(), "Plain.md", original);
    note_file(
        workspace.path(),
        "Archive/Other.md",
        "---\ntitle: Other\n---\n\nOther body.\n",
    );
    let mut server = Server::open(workspace.path());

    let initial = server.request(json!({"id": 1, "cmd": "list"}));
    assert_eq!(initial["ok"], json!(true), "{initial}");
    assert_eq!(listed_note(&initial, "Plain")["starred"], json!(false));

    let starred = server.request(json!({
        "id": 2,
        "cmd": "set-starred",
        "note": "Plain",
        "starred": true
    }));
    assert_eq!(starred["ok"], json!(true), "{starred}");
    assert_eq!(starred["result"]["starred"], json!(true));
    assert_eq!(starred["result"]["frontmatter"].get("starred"), None);
    assert_eq!(
        fs::read_to_string(workspace.path().join("Plain.md")).unwrap(),
        original
    );
    let manifest = workspace.path().join(".onyx/starred.json");
    let read_manifest =
        || -> Vec<String> { serde_json::from_slice(&fs::read(&manifest).unwrap()).unwrap() };
    assert_eq!(read_manifest(), vec!["Plain.md"]);
    let other_starred = server.request(json!({
        "id": 3,
        "cmd": "set-starred",
        "note": "Other",
        "starred": true
    }));
    assert_eq!(other_starred["ok"], json!(true), "{other_starred}");
    assert_eq!(read_manifest(), vec!["Archive/Other.md", "Plain.md"]);
    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
    let mut server = Server::open(workspace.path());
    let persisted = server.request(json!({"id": 4, "cmd": "list"}));
    assert_eq!(persisted["ok"], json!(true), "{persisted}");
    assert_eq!(listed_note(&persisted, "Plain")["starred"], json!(true));
    assert_eq!(listed_note(&persisted, "Other")["starred"], json!(true));

    let renamed = server.request(json!({
        "id": 5,
        "cmd": "rename",
        "note": "Plain",
        "title": "Renamed"
    }));
    assert_eq!(renamed["ok"], json!(true), "{renamed}");
    assert_eq!(renamed["result"]["starred"], json!(true));
    assert_eq!(read_manifest(), vec!["Archive/Other.md", "Renamed.md"]);

    let moved = server.request(json!({
        "id": 6,
        "cmd": "move",
        "path": "Renamed.md",
        "new_path": "Archive/Renamed.md"
    }));
    assert_eq!(moved["ok"], json!(true), "{moved}");
    assert_eq!(
        read_manifest(),
        vec!["Archive/Other.md", "Archive/Renamed.md"]
    );
    assert_eq!(
        fs::read_to_string(workspace.path().join("Archive/Renamed.md")).unwrap(),
        original.replace("Plain", "Renamed")
    );
    let moved_folder = server.request(json!({
        "id": 7,
        "cmd": "move",
        "path": "Archive",
        "new_path": "Collection"
    }));
    assert_eq!(moved_folder["ok"], json!(true), "{moved_folder}");
    assert_eq!(
        read_manifest(),
        vec!["Collection/Other.md", "Collection/Renamed.md"]
    );

    let unstarred = server.request(json!({
        "id": 8,
        "cmd": "set-starred",
        "note": "Renamed",
        "starred": false
    }));
    assert_eq!(unstarred["ok"], json!(true), "{unstarred}");
    assert_eq!(unstarred["result"]["starred"], json!(false));
    assert_eq!(read_manifest(), vec!["Collection/Other.md"]);
    assert_eq!(
        fs::read_to_string(workspace.path().join("Collection/Renamed.md")).unwrap(),
        original.replace("Plain", "Renamed")
    );

    let starred_again = server.request(json!({
        "id": 9,
        "cmd": "set-starred",
        "note": "Renamed",
        "starred": true
    }));
    assert_eq!(starred_again["ok"], json!(true), "{starred_again}");
    let trashed = server.request(json!({"id": 10, "cmd": "delete", "note": "Renamed"}));
    assert_eq!(trashed["ok"], json!(true), "{trashed}");
    assert_eq!(read_manifest(), vec!["Collection/Other.md"]);

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[cfg(unix)]
#[test]
fn starred_manifest_refuses_symlinks_without_touching_external_data() {
    let workspace = tempdir().unwrap();
    let external = tempdir().unwrap();
    let original = "---\ntitle: Plain\n---\n\nBody stays.\n";
    note_file(workspace.path(), "Plain.md", original);
    let external_manifest = external.path().join("starred.json");
    let external_contents = "[\"Plain.md\"]\n";
    fs::write(&external_manifest, external_contents).unwrap();
    fs::create_dir(workspace.path().join(".onyx")).unwrap();
    std::os::unix::fs::symlink(
        &external_manifest,
        workspace.path().join(".onyx/starred.json"),
    )
    .unwrap();
    let mut server = Server::open(workspace.path());

    let listed = server.request(json!({"id": 1, "cmd": "list"}));
    assert_eq!(listed["ok"], json!(true), "{listed}");
    assert_eq!(listed_note(&listed, "Plain")["starred"], json!(false));
    let response = server.request(json!({
        "id": 2,
        "cmd": "set-starred",
        "note": "Plain",
        "starred": true
    }));
    assert_eq!(response["ok"], json!(false), "{response}");
    assert_eq!(
        fs::read_to_string(external_manifest).unwrap(),
        external_contents
    );
    assert_eq!(
        fs::read_to_string(workspace.path().join("Plain.md")).unwrap(),
        original
    );

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn starred_state_resolves_duplicate_titles_by_vault_relative_path() {
    let workspace = tempdir().unwrap();
    note_file(
        workspace.path(),
        "a/Shared.md",
        "---\ntitle: Shared\n---\n\nFirst.\n",
    );
    note_file(
        workspace.path(),
        "b/Shared.md",
        "---\ntitle: Shared\n---\n\nSecond.\n",
    );
    let mut server = Server::open(workspace.path());

    let starred = server.request(json!({
        "id": 1,
        "cmd": "set-starred",
        "note": "a/Shared.md",
        "starred": true
    }));
    assert_eq!(starred["ok"], json!(true), "{starred}");
    assert_eq!(starred["result"]["path"], json!("a/Shared.md"));
    assert_eq!(starred["result"]["starred"], json!(true));

    let listed = server.request(json!({"id": 2, "cmd": "list"}));
    assert_eq!(listed["ok"], json!(true), "{listed}");
    let notes = listed["result"]["notes"].as_array().unwrap();
    let first = notes
        .iter()
        .find(|note| note["path"] == "a/Shared.md")
        .unwrap();
    let second = notes
        .iter()
        .find(|note| note["path"] == "b/Shared.md")
        .unwrap();
    assert_eq!(first["starred"], json!(true));
    assert_eq!(second["starred"], json!(false));

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}
