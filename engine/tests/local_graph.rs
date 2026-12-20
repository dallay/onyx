use onyx_cli::Session;
use serde_json::{Value, json};
use std::fs;
use std::path::Path;
use tempfile::tempdir;

fn note(root: &Path, path: &str, source: &str) {
    let path = root.join(path);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, source).unwrap();
}

fn exchange(session: &mut Session, request: Value) -> Value {
    serde_json::from_str(&session.exchange(&request.to_string())).unwrap()
}

#[test]
fn local_graph_defaults_to_depth_one_and_expands_both_directions() {
    let dir = tempdir().unwrap();
    note(
        dir.path(),
        "a.md",
        "---\nid: a\ntitle: A\nrelations:\n  - predicate: LINKS\n    target: B\n  - predicate: LINKS\n    target: C\n---\n",
    );
    note(
        dir.path(),
        "b.md",
        "---\nid: b\ntitle: B\nrelations:\n  - predicate: LINKS\n    target: D\n  - predicate: LINKS\n    target: C\n---\n",
    );
    note(
        dir.path(),
        "c.md",
        "---\nid: c\ntitle: C\nrelations:\n  - predicate: LINKS\n    target: A\n---\n",
    );
    note(dir.path(), "d.md", "---\nid: d\ntitle: D\n---\n");
    note(
        dir.path(),
        "x.md",
        "---\nid: x\ntitle: X\nrelations:\n  - predicate: LINKS\n    target: A\n---\n",
    );
    let mut session = Session::open(dir.path(), Path::new(".")).unwrap();

    let response = exchange(
        &mut session,
        json!({"id": 1, "cmd": "local-graph", "note": "A"}),
    );

    assert_eq!(response["ok"], true, "{response}");
    let nodes = response["result"]["nodes"].as_array().unwrap();
    assert_eq!(nodes.len(), 4);
    assert_eq!(nodes[0]["node_type"], "note");
    assert_eq!(nodes[0]["title"], "A");
    assert_eq!(nodes[0]["hop"], 0);
    assert_eq!(nodes[0]["weight"], 30.0);
    assert_eq!(nodes[1]["title"], "B");
    assert_eq!(nodes[1]["hop"], 1);
    assert_eq!(nodes[1]["weight"], 0.0);
    assert_eq!(nodes[2]["title"], "C");
    assert_eq!(nodes[2]["hop"], 1);
    assert_eq!(nodes[2]["weight"], 0.0);
    assert_eq!(nodes[3]["title"], "X");
    assert_eq!(nodes[3]["hop"], 1);
    assert_eq!(response["result"]["edges"].as_array().unwrap().len(), 3);
    assert!(
        response["result"]["edges"]
            .as_array()
            .unwrap()
            .iter()
            .all(|edge| {
                edge["source"]
                    .as_u64()
                    .is_some_and(|source| source < nodes.len() as u64)
                    && edge["target"]
                        .as_u64()
                        .is_some_and(|target| target < nodes.len() as u64)
            })
    );
}

#[test]
fn local_graph_walks_only_enabled_direction_and_visits_cycles_once() {
    let dir = tempdir().unwrap();
    note(
        dir.path(),
        "a.md",
        "---\nid: a\ntitle: A\nrelations:\n  - predicate: LINKS\n    target: B\n---\n",
    );
    note(
        dir.path(),
        "b.md",
        "---\nid: b\ntitle: B\nrelations:\n  - predicate: LINKS\n    target: C\n---\n",
    );
    note(
        dir.path(),
        "c.md",
        "---\nid: c\ntitle: C\nrelations:\n  - predicate: LINKS\n    target: A\n---\n",
    );
    note(
        dir.path(),
        "x.md",
        "---\nid: x\ntitle: X\nrelations:\n  - predicate: LINKS\n    target: A\n---\n",
    );
    let mut session = Session::open(dir.path(), Path::new(".")).unwrap();

    let outgoing = exchange(
        &mut session,
        json!({
            "id": 1,
            "cmd": "local-graph",
            "note": "A",
            "depth": 2,
            "outgoing": true,
            "backlinks": false,
        }),
    );
    assert_eq!(outgoing["ok"], true, "{outgoing}");
    let outgoing_nodes = outgoing["result"]["nodes"].as_array().unwrap();
    assert_eq!(outgoing_nodes.len(), 3);
    assert_eq!(outgoing_nodes[0]["title"], "A");
    assert_eq!(outgoing_nodes[1]["title"], "B");
    assert_eq!(outgoing_nodes[1]["hop"], 1);
    assert_eq!(outgoing_nodes[1]["weight"], 15.0);
    assert_eq!(outgoing_nodes[2]["title"], "C");
    assert_eq!(outgoing_nodes[2]["hop"], 2);
    assert_eq!(outgoing_nodes[2]["weight"], 0.0);
    assert_eq!(outgoing["result"]["edges"].as_array().unwrap().len(), 2);

    let incoming = exchange(
        &mut session,
        json!({
            "id": 2,
            "cmd": "local-graph",
            "note": "A",
            "depth": 2,
            "outgoing": false,
            "backlinks": true,
        }),
    );
    assert_eq!(incoming["ok"], true, "{incoming}");
    let incoming_nodes = incoming["result"]["nodes"].as_array().unwrap();
    assert_eq!(incoming_nodes.len(), 4);
    assert_eq!(incoming_nodes[1]["title"], "C");
    assert_eq!(incoming_nodes[1]["hop"], 1);
    assert_eq!(incoming_nodes[2]["title"], "X");
    assert_eq!(incoming_nodes[2]["hop"], 1);
    assert_eq!(incoming_nodes[3]["title"], "B");
    assert_eq!(incoming_nodes[3]["hop"], 2);
}

#[test]
fn local_graph_hides_edges_between_included_nodes_unless_enabled() {
    let dir = tempdir().unwrap();
    note(
        dir.path(),
        "a.md",
        "---\nid: a\ntitle: A\nrelations:\n  - predicate: LINKS\n    target: B\n  - predicate: LINKS\n    target: C\n---\n",
    );
    note(
        dir.path(),
        "b.md",
        "---\nid: b\ntitle: B\nrelations:\n  - predicate: LINKS\n    target: C\n---\n",
    );
    note(dir.path(), "c.md", "---\nid: c\ntitle: C\n---\n");
    let mut session = Session::open(dir.path(), Path::new(".")).unwrap();

    let hidden = exchange(
        &mut session,
        json!({
            "id": 1,
            "cmd": "local-graph",
            "note": "A",
            "depth": 1,
            "outgoing": true,
            "backlinks": false,
        }),
    );
    assert_eq!(hidden["ok"], true, "{hidden}");
    assert_eq!(hidden["result"]["edges"].as_array().unwrap().len(), 2);

    let shown = exchange(
        &mut session,
        json!({
            "id": 2,
            "cmd": "local-graph",
            "note": "A",
            "depth": 1,
            "outgoing": true,
            "backlinks": false,
            "internal_links": true,
        }),
    );
    assert_eq!(shown["ok"], true, "{shown}");
    assert_eq!(shown["result"]["edges"].as_array().unwrap().len(), 3);
}

#[test]
fn local_graph_does_not_expand_shared_tags_and_rejects_invalid_depth() {
    let dir = tempdir().unwrap();
    note(
        dir.path(),
        "a.md",
        "---\nid: a\ntitle: A\ntags: [shared]\n---\n",
    );
    note(
        dir.path(),
        "b.md",
        "---\nid: b\ntitle: B\ntags: [shared]\n---\n",
    );
    let mut session = Session::open(dir.path(), Path::new(".")).unwrap();

    let response = exchange(
        &mut session,
        json!({
            "id": 1,
            "cmd": "local-graph",
            "note": "A",
            "depth": 5,
        }),
    );
    assert_eq!(response["ok"], true, "{response}");
    let nodes = response["result"]["nodes"].as_array().unwrap();
    assert_eq!(nodes.len(), 2);
    assert!(nodes.iter().any(|node| node["node_type"] == "tag"));
    assert!(!nodes.iter().any(|node| node["path"] == "b.md"));

    for depth in [0, 6] {
        let invalid = exchange(
            &mut session,
            json!({"id": depth, "cmd": "local-graph", "note": "A", "depth": depth}),
        );
        assert_eq!(invalid["ok"], false, "depth {depth}: {invalid}");
    }
}
