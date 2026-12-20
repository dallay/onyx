use onyx_cli::Session;
use serde_json::Value;
use std::fs;
use std::path::Path;
use tempfile::tempdir;

fn write_vault_file(root: &Path, path: &str, source: &str) {
    let path = root.join(path);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, source).unwrap();
}

#[test]
fn local_graph_includes_typed_nodes_without_expanding_synthetic_nodes() {
    let dir = tempdir().unwrap();
    write_vault_file(
        dir.path(),
        "Start.md",
        "---\ntitle: Start\ntags: [shared]\n---\n\n[[Branch]] ![[assets/map.png]] [[Missing]]\n",
    );
    write_vault_file(
        dir.path(),
        "Branch.md",
        "---\ntitle: Branch\n---\n\n[[BeyondDepth]]\n",
    );
    write_vault_file(
        dir.path(),
        "BeyondDepth.md",
        "---\ntitle: BeyondDepth\n---\n\nEnd.\n",
    );
    write_vault_file(
        dir.path(),
        "Sibling.md",
        "---\ntitle: Sibling\ntags: [shared]\n---\n\nUnlinked.\n",
    );
    write_vault_file(dir.path(), "assets/map.png", "image fixture");
    let mut session = Session::open(dir.path(), Path::new(".")).unwrap();
    let response: Value = serde_json::from_str(&session.exchange(
        r#"{"id":1,"cmd":"local-graph","note":"Start","depth":1,"outgoing":true,"backlinks":true,"internal_links":false}"#,
    ))
    .unwrap();

    assert!(response["ok"].as_bool().unwrap());
    let nodes = response["result"]["nodes"].as_array().unwrap();
    assert!(
        nodes
            .iter()
            .any(|node| node["node_type"] == "note" && node["path"] == "Start.md")
    );
    assert!(
        nodes
            .iter()
            .any(|node| node["node_type"] == "note" && node["path"] == "Branch.md")
    );
    assert!(
        nodes
            .iter()
            .any(|node| node["node_type"] == "attachment" && node["path"] == "assets/map.png")
    );
    assert!(nodes.iter().any(|node| node["node_type"] == "tag"));
    assert!(nodes.iter().any(|node| node["node_type"] == "unresolved"));
    assert!(!nodes.iter().any(|node| node["path"] == "BeyondDepth.md"));
    assert!(!nodes.iter().any(|node| node["path"] == "Sibling.md"));

    let edges = response["result"]["edges"].as_array().unwrap();
    assert!(!edges.is_empty());
    assert!(
        edges
            .iter()
            .all(|edge| { edge["source"].as_u64().is_some() && edge["target"].as_u64().is_some() })
    );
}
