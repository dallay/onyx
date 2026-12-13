use serde_json::{Value, json};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::Path;
use std::process::{Child, ChildStdin, ChildStdout, Command, ExitStatus, Stdio};
use tempfile::tempdir;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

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
        self.child
            .stderr
            .take()
            .unwrap()
            .read_to_string(&mut stderr)
            .unwrap();
        (self.child.wait().unwrap(), stderr)
    }
}

fn write_zip(path: &Path, entries: &[(&str, &str)]) {
    let file = fs::File::create(path).unwrap();
    let mut archive = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
    for (name, contents) in entries {
        archive.start_file(name, options).unwrap();
        archive.write_all(contents.as_bytes()).unwrap();
    }
    archive.finish().unwrap();
}

fn import_request(id: u32, source: &Path, destination: &str) -> Value {
    json!({
        "id": id,
        "cmd": "import-markdown",
        "source": source.to_str().unwrap(),
        "destination": destination
    })
}

#[test]
fn markdown_import_copies_nested_markdown_bytes_and_skips_hidden_or_non_markdown_files() {
    let workspace = tempdir().unwrap();
    let source = tempdir().unwrap();
    fs::create_dir_all(source.path().join("folder")).unwrap();
    fs::create_dir_all(source.path().join(".private")).unwrap();
    let note = "---\ntitle: Imported\ncustom: [kept, byte-for-byte]\n---\n\nBody.\n";
    fs::write(source.path().join("folder/note.md"), note).unwrap();
    fs::write(source.path().join("skip.txt"), "not markdown").unwrap();
    fs::write(source.path().join(".private/hidden.md"), "hidden").unwrap();
    let mut server = Server::open(workspace.path());

    let response = server.request(import_request(1, source.path(), "Imported"));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(response["result"]["count"], json!(1));
    assert_eq!(
        response["result"]["imported"],
        json!(["Imported/folder/note.md"])
    );
    assert_eq!(
        fs::read_to_string(workspace.path().join("Imported/folder/note.md")).unwrap(),
        note
    );
    assert!(
        !workspace
            .path()
            .join("Imported/.private/hidden.md")
            .exists()
    );

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn markdown_import_reads_zip_files_and_preserves_archive_paths() {
    let workspace = tempdir().unwrap();
    let source = tempdir().unwrap();
    let archive_path = source.path().join("notes.zip");
    write_zip(
        &archive_path,
        &[
            ("bundle/note.md", "# Imported from ZIP\n"),
            ("bundle/image.png", "not markdown"),
        ],
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(import_request(1, &archive_path, "Zipped"));

    assert_eq!(response["ok"], json!(true), "{response}");
    assert_eq!(
        response["result"]["imported"],
        json!(["Zipped/bundle/note.md"])
    );
    assert_eq!(
        fs::read_to_string(workspace.path().join("Zipped/bundle/note.md")).unwrap(),
        "# Imported from ZIP\n"
    );

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn markdown_import_conflicts_abort_the_batch_without_overwriting_or_partial_writes() {
    let workspace = tempdir().unwrap();
    let source = tempdir().unwrap();
    fs::create_dir_all(workspace.path().join("Imported")).unwrap();
    fs::write(
        workspace.path().join("Imported/existing.md"),
        "Keep this version.\n",
    )
    .unwrap();
    fs::write(source.path().join("existing.md"), "Replace attempt.\n").unwrap();
    fs::write(
        source.path().join("new.md"),
        "Must not be partially imported.\n",
    )
    .unwrap();
    let mut server = Server::open(workspace.path());

    let response = server.request(import_request(1, source.path(), "Imported"));

    assert_eq!(response["ok"], json!(false), "{response}");
    assert!(
        response["error"]
            .as_str()
            .unwrap()
            .contains("Imported/existing.md")
    );
    assert_eq!(
        fs::read_to_string(workspace.path().join("Imported/existing.md")).unwrap(),
        "Keep this version.\n"
    );
    assert!(!workspace.path().join("Imported/new.md").exists());

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn markdown_import_rejects_unsafe_zip_paths_without_writing_any_note() {
    let workspace = tempdir().unwrap();
    let source = tempdir().unwrap();
    let archive_path = source.path().join("unsafe.zip");
    write_zip(
        &archive_path,
        &[
            ("safe.md", "Should not be written.\n"),
            ("../outside.md", "Must stay outside.\n"),
        ],
    );
    let mut server = Server::open(workspace.path());

    let response = server.request(import_request(1, &archive_path, "Imported"));

    assert_eq!(response["ok"], json!(false), "{response}");
    assert!(
        response["error"]
            .as_str()
            .unwrap()
            .contains("unsafe archive path")
    );
    assert!(!workspace.path().join("Imported/safe.md").exists());
    assert!(!workspace.path().join("outside.md").exists());

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}
