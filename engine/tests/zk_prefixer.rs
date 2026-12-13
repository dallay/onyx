use serde_json::{Value, json};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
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
        self.child
            .stderr
            .take()
            .unwrap()
            .read_to_string(&mut stderr)
            .unwrap();
        (self.child.wait().unwrap(), stderr)
    }
}

#[test]
fn zk_prefixer_config_has_a_timestamp_default_and_persists_template_settings() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let default = server.request(json!({"id": 1, "cmd": "zk-prefixer-config"}));
    assert_eq!(default["ok"], json!(true), "{default}");
    assert_eq!(default["result"]["format"], json!("YYYYMMDDHHmm"));
    assert_eq!(default["result"]["template"], Value::Null);

    let configured = server.request(json!({
        "id": 2,
        "cmd": "set-zk-prefixer-config",
        "format": "YYYYMMDD-HHmmss",
        "template": "Templates/Zettel.md"
    }));
    assert_eq!(configured["ok"], json!(true), "{configured}");
    assert_eq!(configured["result"]["format"], json!("YYYYMMDD-HHmmss"));
    assert_eq!(
        configured["result"]["template"],
        json!("Templates/Zettel.md")
    );

    let loaded = server.request(json!({"id": 3, "cmd": "zk-prefixer-config"}));
    assert_eq!(loaded["ok"], json!(true), "{loaded}");
    assert_eq!(loaded["result"], configured["result"]);

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn zk_prefixer_config_rejects_empty_formats_and_unsafe_template_paths() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let empty_format = server.request(json!({
        "id": 1,
        "cmd": "set-zk-prefixer-config",
        "format": "",
        "template": null
    }));
    assert_eq!(empty_format["ok"], json!(false), "{empty_format}");

    let unsafe_template = server.request(json!({
        "id": 2,
        "cmd": "set-zk-prefixer-config",
        "format": "YYYYMMDDHHmm",
        "template": "../outside.md"
    }));
    assert_eq!(unsafe_template["ok"], json!(false), "{unsafe_template}");
    assert!(!workspace.path().join(".onyx/zk-prefixer.json").exists());

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}

#[test]
fn create_zettel_numbers_titles_and_paths_atomically_without_overwriting() {
    let workspace = tempdir().unwrap();
    let mut server = Server::open(workspace.path());

    let first = server.request(json!({
        "id": 1,
        "cmd": "create-zettel",
        "prefix": "202601011200",
        "body": "First.\n"
    }));
    assert_eq!(first["ok"], json!(true), "{first}");
    assert_eq!(first["result"]["title"], json!("202601011200"));
    assert_eq!(first["result"]["path"], json!("202601011200.md"));

    let second = server.request(json!({
        "id": 2,
        "cmd": "create-zettel",
        "prefix": "202601011200",
        "body": "Second.\n"
    }));
    assert_eq!(second["ok"], json!(true), "{second}");
    assert_eq!(second["result"]["title"], json!("202601011200-1"));
    assert_eq!(second["result"]["path"], json!("202601011200-1.md"));
    let first_source = fs::read_to_string(workspace.path().join("202601011200.md")).unwrap();
    assert!(first_source.starts_with("---\nid: "), "{first_source}");
    assert!(
        first_source.contains("title: \"202601011200\"\n"),
        "{first_source}"
    );
    assert!(first_source.ends_with("---\n\nFirst.\n"), "{first_source}");
    assert_eq!(
        fs::read_to_string(workspace.path().join("202601011200-1.md")).unwrap(),
        second["result"]["source"].as_str().unwrap()
    );

    let (status, stderr) = server.close();
    assert!(status.success());
    assert_eq!(stderr, "");
}
