//! The whole vault as one picture: the compact payload and the force layout behind it.
//!
//! Two things are asserted here that a screenshot cannot: that the payload a client reads carries
//! every graph node once and every relationship as three numbers, which is what makes a whole vault
//! readable at all; and that the layout is a function of its seed and its vault, stops by itself,
//! and says whether it settled or used its budget.

use onyx_cli::{Graph, LayoutOptions, layout, layout_payload};
use serde_json::Value;
use std::fs;
use std::path::Path;
use std::process::{Command, Output};
use tempfile::tempdir;

/// A whole vault written straight to disk: a tree of relationships so the picture is connected,
/// then the rest drawn at random, at roughly 1.4 relationships per note.
///
/// Titles and kinds are vault-shaped rather than `Note 42`, because the compact payload's size is
/// one of the things measured below and a payload of one-word notes would flatter it.
fn synthetic_vault(notes: usize) -> tempfile::TempDir {
    let dir = tempdir().unwrap();
    write_notes(dir.path(), notes);
    dir
}

fn write_notes(root: &Path, notes: usize) {
    const TOPICS: [&str; 6] = [
        "Knowledge graph",
        "Release checklist",
        "Incident report",
        "Graph rendering",
        "Engine protocol",
        "Test strategy",
    ];
    const KINDS: [&str; 5] = ["Note", "Index", "Daily", "Source", "Project"];
    const PREDICATES: [&str; 7] = [
        "LINKSTO",
        "CITES",
        "SUPPORTS",
        "CONTRADICTS",
        "EXPANDS",
        "FOLLOWS",
        "REPLACES",
    ];
    let mut state = 20_270_107u64;
    let mut random = |bound: usize| {
        state = state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        ((state >> 33) as usize) % bound
    };
    let mut titles = Vec::with_capacity(notes);
    for index in 0..notes {
        titles.push(format!(
            "{} {}",
            TOPICS[index % TOPICS.len()],
            index / TOPICS.len() + 1
        ));
    }
    let mut relations: Vec<Vec<(String, usize)>> = vec![Vec::new(); notes];
    for index in 1..notes {
        let predicate = PREDICATES[random(PREDICATES.len())];
        relations[(index - 1) / 2].push((predicate.to_owned(), index));
    }
    for _ in 0..(notes as f64 * 0.3) as usize {
        let source = random(notes);
        let target = random(notes);
        let predicate = PREDICATES[random(PREDICATES.len())];
        relations[source].push((predicate.to_owned(), target));
    }
    for index in 0..notes {
        let mut source = String::from("---\n");
        source.push_str(&format!("id: note-{index}\n"));
        source.push_str(&format!("title: {}\n", titles[index]));
        source.push_str(&format!("type: {}\n", KINDS[index % KINDS.len()]));
        if !relations[index].is_empty() {
            source.push_str("relations:\n");
            for (predicate, target) in &relations[index] {
                source.push_str(&format!("  - predicate: {predicate}\n"));
                source.push_str(&format!("    target: \"note-{target}\"\n"));
            }
        }
        source.push_str("---\n\nA note, with a sentence of its own so the file is not empty.\n");
        let name = titles[index].replace('/', "-");
        fs::write(root.join(format!("{name}.md")), source).unwrap();
    }
}

fn run(workspace: &Path, args: &[&str]) -> Output {
    Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(workspace)
        .args(args)
        .output()
        .unwrap()
}

fn json(output: Output) -> Value {
    assert!(
        output.status.success(),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    serde_json::from_slice(&output.stdout).unwrap()
}

#[test]
fn the_compact_payload_names_every_note_once_and_every_relationship_as_three_numbers() {
    let dir = synthetic_vault(40);
    let answer = json(run(dir.path(), &["--json", "graph-all"]));
    let graph = Graph::load(dir.path()).unwrap();

    let nodes = answer["nodes"].as_array().unwrap();
    let edges = answer["edges"].as_array().unwrap();
    let predicates = answer["predicates"].as_array().unwrap();
    assert_eq!(nodes.len(), graph.notes.len());
    assert_eq!(edges.len(), graph.edges.len());
    assert_eq!(answer["warnings"].as_array().unwrap().len(), 0);

    // Every note carries picture fields, filesystem timestamps and nonempty tags only.
    for (index, node) in nodes.iter().enumerate() {
        assert_eq!(node["index"].as_u64().unwrap() as usize, index);
        let note = &graph.notes[index];
        assert_eq!(
            node["id"]
                .as_str()
                .unwrap_or(node["path"].as_str().unwrap()),
            note.relative_path
        );
        assert_eq!(node["path"].as_str().unwrap(), note.relative_path);
        assert_eq!(node["title"].as_str().unwrap(), note.title);
        assert_eq!(node["kind"].as_str().unwrap(), note.kind);
        assert_eq!(node["node_type"].as_str().unwrap_or("note"), "note");
        assert_eq!(
            node.get("tags")
                .and_then(Value::as_array)
                .map_or(0, Vec::len),
            note.metadata.tags.len()
        );
        assert_eq!(
            node.as_object().unwrap().len(),
            if note.metadata.tags.is_empty() { 6 } else { 7 },
            "a note carries only its required fields, timestamps and nonempty tags: {node}"
        );
    }

    // A relationship is three integers, and the integers mean what they say.
    for (edge, expected) in edges.iter().zip(graph.edges.iter()) {
        let triple = edge.as_array().unwrap();
        assert_eq!(triple.len(), 3, "an edge is a triple: {edge}");
        let source = triple[0].as_u64().unwrap() as usize;
        let target = triple[1].as_u64().unwrap() as usize;
        let predicate = triple[2].as_u64().unwrap() as usize;
        assert_eq!(source, expected.source);
        assert_eq!(target, expected.target);
        assert_eq!(predicates[predicate].as_str().unwrap(), expected.predicate);
    }
}

#[test]
fn the_compact_payload_publishes_attachments_tags_and_unresolved_links_as_graph_nodes() {
    let dir = tempdir().unwrap();
    fs::write(
        dir.path().join("alpha.md"),
        "---\ntags:\n  - research\n---\n\n[[Beta]] ![[assets/photo]] [[Missing]]\n",
    )
    .unwrap();
    fs::write(dir.path().join("Beta.md"), "A linked note.\n").unwrap();
    fs::create_dir(dir.path().join("assets")).unwrap();
    fs::write(
        dir.path().join("assets/photo.png"),
        b"not an image, only a fixture",
    )
    .unwrap();
    fs::write(
        dir.path().join("tag:research"),
        b"an attachment with a tag-like path",
    )
    .unwrap();

    let answer = json(run(dir.path(), &["--json", "graph-all"]));
    let nodes = answer["nodes"].as_array().unwrap();
    let edges = answer["edges"].as_array().unwrap();
    let node_of_type = |node_type: &str| {
        nodes
            .iter()
            .find(|node| node["node_type"] == node_type)
            .unwrap_or_else(|| panic!("the graph has no {node_type} node: {nodes:?}"))
    };

    assert_eq!(6, nodes.len());
    assert_eq!("assets/photo.png", node_of_type("attachment")["path"]);
    assert_eq!("research", node_of_type("tag")["title"]);
    assert_eq!("Missing", node_of_type("unresolved")["title"]);
    assert_eq!("tag:research", node_of_type("tag")["id"]);
    let colliding_attachment = nodes
        .iter()
        .find(|node| node["node_type"] == "attachment" && node["path"] == "tag:research")
        .unwrap();
    assert_ne!(node_of_type("tag")["id"], colliding_attachment["id"]);
    let ids: std::collections::BTreeSet<_> = nodes
        .iter()
        .map(|node| {
            node["id"]
                .as_str()
                .unwrap_or(node["path"].as_str().unwrap())
        })
        .collect();
    assert_eq!(nodes.len(), ids.len());
    assert_eq!(4, edges.len());
    assert!(
        edges
            .iter()
            .all(|edge| edge.as_array().is_some_and(|triple| triple.len() == 3))
    );
}

#[test]
fn the_compact_payload_is_a_fraction_of_the_graph_it_describes() {
    let dir = synthetic_vault(1_000);
    let old = run(dir.path(), &["--json", "graph"]);
    let new = run(dir.path(), &["--json", "graph-all"]);
    let old_size = old.stdout.len();
    let new_size = new.stdout.len();

    // The old payload repeats two whole notes on every edge; the new one repeats nothing, so its
    // size is notes + edges where the old one's is (edges × notes). At the ~1.4 relationships per
    // note of this vault that is already a third, and the gap only widens with the metadata a note
    // carries and with its degree — which is what a real vault has more of than a fixture does.
    assert!(
        new_size * 2 < old_size,
        "the compact payload ({new_size} bytes) must be well under half the old one ({old_size} bytes)"
    );
}

#[test]
fn the_text_output_of_graph_all_is_a_count_and_not_a_megabyte_of_json() {
    let dir = synthetic_vault(5);
    let output = run(dir.path(), &["graph-all"]);
    assert!(output.status.success());
    let text = String::from_utf8(output.stdout).unwrap();
    let graph = Graph::load(dir.path()).unwrap();
    assert_eq!(
        text,
        format!(
            "{} notes, {} relationships.\n",
            graph.notes.len(),
            graph.edges.len()
        )
    );
}

#[test]
fn the_same_seed_and_vault_lay_out_the_very_same_picture() {
    let dir = synthetic_vault(120);
    let graph = Graph::load(dir.path()).unwrap();
    let options = LayoutOptions {
        seed: 7,
        iterations: 60,
        budget: 60,
        offset: 0,
        tolerance: 0.0,
    };

    let left = layout(&graph, &[], options);
    let right = layout(&graph, &[], options);

    assert_eq!(left.points, right.points);
    assert_eq!(left.offset, right.offset);
    assert_eq!(left.points.len(), graph.notes.len() * 2);
    assert!(left.points.iter().all(|value| value.is_finite()));
}

#[test]
fn two_seeds_lay_out_two_different_pictures() {
    let dir = synthetic_vault(120);
    let graph = Graph::load(dir.path()).unwrap();
    let options = LayoutOptions {
        seed: 1,
        iterations: 20,
        budget: 20,
        offset: 0,
        tolerance: 0.0,
    };

    let left = layout(&graph, &[], options);
    let right = layout(&graph, &[], LayoutOptions { seed: 2, ..options });

    assert_ne!(left.points, right.points);
}

#[test]
fn running_the_layout_in_chunks_gives_the_very_same_picture_as_one_run() {
    let dir = synthetic_vault(80);
    let graph = Graph::load(dir.path()).unwrap();
    let one = LayoutOptions {
        seed: 11,
        iterations: 200,
        budget: 200,
        offset: 0,
        tolerance: 0.0,
    };
    let whole = layout(&graph, &[], one);

    let mut points: Vec<f32> = Vec::new();
    let mut offset = 0;
    while offset < 200 {
        let chunk = layout(
            &graph,
            &points,
            LayoutOptions {
                iterations: 50,
                budget: 200,
                offset,
                ..one
            },
        );
        points = chunk.points;
        offset = chunk.offset;
    }

    assert_eq!(points, whole.points);
    assert_eq!(offset, whole.offset);
}

#[test]
fn a_picture_that_settles_stops_before_its_budget_and_says_that_it_did() {
    let dir = synthetic_vault(40);
    let graph = Graph::load(dir.path()).unwrap();

    // A tolerance wider than any step this schedule can take: the very first iteration already
    // counts as settled, so the loop must stop there instead of running its two hundred.
    let report = layout(
        &graph,
        &[],
        LayoutOptions {
            seed: 3,
            iterations: 200,
            budget: 200,
            offset: 0,
            tolerance: 1.0,
        },
    );

    assert!(report.converged);
    assert_eq!(report.offset, 1);
    assert!(report.movement <= report.tolerance);
}

#[test]
fn a_picture_that_cannot_settle_uses_its_budget_and_reports_that_instead() {
    let dir = synthetic_vault(40);
    let graph = Graph::load(dir.path()).unwrap();

    let report = layout(
        &graph,
        &[],
        LayoutOptions {
            seed: 3,
            iterations: 5,
            budget: 5,
            offset: 0,
            tolerance: 0.0,
        },
    );

    assert!(!report.converged);
    assert_eq!(report.offset, 5, "the budget is the hard cap");
    assert!(report.points.iter().all(|value| value.is_finite()));
}

#[test]
fn a_layout_keeps_every_note_inside_the_world_it_simulates_in() {
    let dir = synthetic_vault(60);
    let graph = Graph::load(dir.path()).unwrap();
    let report = layout(
        &graph,
        &[],
        LayoutOptions {
            iterations: 40,
            budget: 40,
            tolerance: 0.0,
            ..LayoutOptions::default()
        },
    );

    for point in &report.points {
        assert!(
            (-0.5..=1.5).contains(point),
            "{point} is outside the world the layout simulates in"
        );
    }
    // And it is a picture, not a point: the notes are spread over the world they were given.
    let xs: Vec<f32> = report.points.chunks(2).map(|pair| pair[0]).collect();
    let ys: Vec<f32> = report.points.chunks(2).map(|pair| pair[1]).collect();
    let width =
        xs.iter().cloned().fold(f32::MIN, f32::max) - xs.iter().cloned().fold(f32::MAX, f32::min);
    let height =
        ys.iter().cloned().fold(f32::MIN, f32::max) - ys.iter().cloned().fold(f32::MAX, f32::min);
    assert!(
        width > 0.1 && height > 0.1,
        "the layout collapsed: {width} by {height}"
    );
}

#[test]
fn an_empty_vault_lays_out_no_points_and_is_settled() {
    let dir = tempdir().unwrap();
    let graph = Graph::load(dir.path()).unwrap();

    let report = layout(&graph, &[], LayoutOptions::default());

    assert!(report.points.is_empty());
    assert!(report.converged);
    assert_eq!(report.offset, 0);
}

#[test]
fn the_layout_payload_reports_the_iterations_the_seed_and_the_cost() {
    let dir = synthetic_vault(30);
    let graph = Graph::load(dir.path()).unwrap();
    let answer = layout_payload(
        &graph,
        &[],
        LayoutOptions {
            seed: 9,
            iterations: 12,
            budget: 12,
            offset: 0,
            tolerance: 0.0,
        },
    );
    let value = serde_json::to_value(&answer).unwrap();

    assert_eq!(value["nodes"].as_u64().unwrap() as usize, graph.notes.len());
    assert_eq!(value["offset"].as_u64().unwrap(), 12);
    assert_eq!(value["converged"].as_bool().unwrap(), false);
    assert_eq!(value["seed"].as_u64().unwrap(), 9);
    assert_eq!(
        value["points"].as_array().unwrap().len(),
        graph.notes.len() * 2
    );
    assert!(value["millis"].as_u64().is_some());
    assert!(value["tolerance"].as_f64().is_some());
    assert!(value["movement"].as_f64().is_some());
}

#[test]
fn a_layout_request_is_refused_when_its_points_are_not_pairs() {
    let dir = synthetic_vault(4);
    let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(dir.path())
        .arg("serve")
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    {
        use std::io::Write;
        let stdin = child.stdin.as_mut().unwrap();
        writeln!(stdin, r#"{{"id":1,"cmd":"layout","points":[0.5,0.5,0.5]}}"#).unwrap();
    }
    let output = child.wait_with_output().unwrap();
    let line: Value = serde_json::from_slice(&output.stdout).unwrap();

    assert_eq!(line["ok"].as_bool(), Some(false));
    assert_eq!(
        line["error"].as_str().unwrap(),
        "\"points\" must hold two numbers per note"
    );
}

#[test]
fn the_layout_command_prints_the_picture_as_json_and_a_sentence_as_text() {
    let dir = synthetic_vault(6);
    let report = json(run(dir.path(), &["--json", "layout", "--iterations", "10"]));
    assert_eq!(report["offset"].as_u64().unwrap(), 10);
    assert_eq!(report["points"].as_array().unwrap().len(), 12);

    let output = run(dir.path(), &["layout", "--iterations", "10"]);
    assert!(output.status.success());
    let text = String::from_utf8(output.stdout).unwrap();
    assert!(
        text.starts_with("6 notes, 10 iterations, iteration budget used — "),
        "{text}"
    );
    assert!(text.trim_end().ends_with(" ms."), "{text}");
}
