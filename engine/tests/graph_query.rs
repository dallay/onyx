use onyx_cli::Session;
use serde_json::{Value, json};
use std::fs;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};
use tempfile::tempdir;

fn vault() -> (tempfile::TempDir, Session) {
    let workspace = tempdir().unwrap();
    let notes = workspace.path().join("notes");
    fs::create_dir_all(notes.join("project")).unwrap();
    fs::write(
        notes.join("project/Atlas.md"),
        "---\ntitle: North Star\ntags:\n  - Research\n  - Graph\n---\n\nblue river crosses west.\nSecond body line.\n",
    )
    .unwrap();
    fs::write(notes.join("Plain.md"), "A second RIVER view.\n").unwrap();
    let session = Session::open(workspace.path(), Path::new("notes")).unwrap();
    (workspace, session)
}

fn graph_query(session: &mut Session, queries: &[&str]) -> Value {
    let response: Value = serde_json::from_str(
        &session.exchange(&json!({"id": 1, "cmd": "graph-query", "queries": queries}).to_string()),
    )
    .unwrap();
    assert_eq!(response["ok"], true, "{response}");
    response
}

fn matches(result: &Value, query_index: usize) -> Vec<String> {
    result["result"]["results"][query_index]["matches"]
        .as_array()
        .unwrap()
        .iter()
        .map(|path| path.as_str().unwrap().to_owned())
        .collect()
}

#[test]
fn graph_query_supports_each_filter_mode_and_returns_stable_relative_paths() {
    let (_workspace, mut session) = vault();
    let response = graph_query(
        &mut session,
        &[
            "path:north star",
            "path:PROJECT/ATLAS",
            "tag:rEsEaRcH",
            "line:RIVER",
            "ATLAS",
            "/^North/",
            "line:/^blue/",
            "CROSSES WEST",
            "/crosses west/",
        ],
    );
    let results = response["result"]["results"].as_array().unwrap();

    assert_eq!(results.len(), 9);
    assert_eq!(matches(&response, 0), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 1), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 2), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 3), ["Plain.md", "project/Atlas.md"]);
    assert_eq!(matches(&response, 4), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 5), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 6), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 7), ["project/Atlas.md"]);
    assert_eq!(matches(&response, 8), ["project/Atlas.md"]);
    assert!(results.iter().all(|result| result["error"].is_null()));
    assert!(
        !response["result"]
            .to_string()
            .contains("blue river crosses west")
    );
}

#[test]
fn invalid_regex_is_reported_for_only_its_query_in_a_batch() {
    let (_workspace, mut session) = vault();
    let response = graph_query(&mut session, &["tag:graph", "/[/", "line:/^Second/"]);
    let results = response["result"]["results"].as_array().unwrap();

    assert_eq!(results.len(), 3);
    assert_eq!(matches(&response, 0), ["project/Atlas.md"]);
    assert!(results[0]["error"].is_null());
    assert!(results[1]["matches"].as_array().unwrap().is_empty());
    assert!(
        results[1]["error"]
            .as_str()
            .is_some_and(|error| !error.is_empty())
    );
    assert_eq!(matches(&response, 2), ["project/Atlas.md"]);
    assert!(results[2]["error"].is_null());
}

#[test]
fn graph_all_includes_optional_filesystem_timestamps_without_note_text() {
    let (workspace, mut session) = vault();
    let response: Value =
        serde_json::from_str(&session.exchange(r#"{"id":1,"cmd":"graph-all"}"#)).unwrap();
    assert_eq!(response["ok"], true, "{response}");
    let node = response["result"]["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|node| node["path"] == "project/Atlas.md")
        .unwrap();
    let metadata = fs::metadata(workspace.path().join("notes/project/Atlas.md")).unwrap();
    let expected_created = metadata.created().ok().and_then(epoch_millis);
    let expected_modified = metadata.modified().ok().and_then(epoch_millis);

    assert_eq!(node["createdAt"].as_i64(), expected_created);
    assert_eq!(node["modifiedAt"].as_i64(), expected_modified);
    assert!(node.get("source").is_none());
    assert!(
        !response["result"]
            .to_string()
            .contains("blue river crosses west")
    );
}

fn epoch_millis(time: SystemTime) -> Option<i64> {
    match time.duration_since(UNIX_EPOCH) {
        Ok(duration) => i64::try_from(duration.as_millis()).ok(),
        Err(error) => i64::try_from(error.duration().as_millis())
            .ok()
            .and_then(i64::checked_neg),
    }
}
