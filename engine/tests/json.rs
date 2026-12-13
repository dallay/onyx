use serde_json::Value;
use std::fs;
use std::path::Path;
use std::process::{Command, Output};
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

fn run(workspace: &Path, args: &[&str]) -> Output {
    Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(workspace)
        .args(args)
        .output()
        .unwrap()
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

fn parse(output: &Output) -> Value {
    serde_json::from_slice(&output.stdout).unwrap_or_else(|error| {
        panic!(
            "stdout must be valid JSON, got {:?} ({error})",
            String::from_utf8_lossy(&output.stdout)
        )
    })
}

fn stderr(output: &Output) -> String {
    String::from_utf8_lossy(&output.stderr).into_owned()
}

fn note_ids(value: &Value) -> Vec<String> {
    value["notes"]
        .as_array()
        .expect("notes must be an array")
        .iter()
        .map(|note| note["title"].as_str().expect("title").to_owned())
        .collect()
}

fn note_by_title<'a>(value: &'a Value, title: &str) -> &'a Value {
    value["notes"]
        .as_array()
        .expect("notes must be an array")
        .iter()
        .find(|note| note["title"] == title)
        .unwrap_or_else(|| panic!("note {title} missing from {value}"))
}

#[test]
fn check_reports_the_same_counts_as_the_human_path_and_exits_nonzero_on_warnings() {
    let dir = broken_vault();
    let human = run(dir.path(), &["check"]);
    let output = run(dir.path(), &["check", "--json"]);
    assert!(
        !output.status.success(),
        "check must fail while warnings exist"
    );
    let value = parse(&output);
    assert_eq!(value["notes"], 3);
    assert_eq!(value["relationships"], 3);
    assert_eq!(
        String::from_utf8_lossy(&human.stdout),
        "3 notes, 3 relationships.\n"
    );
    let warnings = value["warnings"].as_array().expect("warnings array");
    assert_eq!(
        warnings
            .iter()
            .map(|w| w.as_str().unwrap())
            .collect::<Vec<_>>(),
        vec![
            "projects/profile-tailors.md: Note not found: \"Spring Boot\"",
            "projects/profile-tailors.md: Note not found: \"Missing\"",
        ]
    );
    assert!(
        !stderr(&output).contains("Warning:"),
        "json mode must not print human warning lines: {}",
        stderr(&output)
    );

    let clean = healthy_vault();
    let output = run(clean.path(), &["check", "--json"]);
    assert!(output.status.success());
    let value = parse(&output);
    assert_eq!(value["notes"], 2);
    assert_eq!(value["relationships"], 1);
    assert_eq!(value["warnings"].as_array().unwrap().len(), 0);
    assert_eq!(
        String::from_utf8_lossy(&run(clean.path(), &["check"]).stdout),
        "2 notes, 1 relationships.\n"
    );
}

#[test]
fn list_notes_carry_id_title_kind_path_tags_and_starred_state() {
    let dir = broken_vault();
    let output = run(dir.path(), &["list", "--json"]);
    assert!(output.status.success());
    let value = parse(&output);
    assert_eq!(
        note_ids(&value),
        vec!["Cortex", "Kotlin", "Profile Tailors"]
    );

    let kotlin = note_by_title(&value, "Kotlin");
    assert_eq!(kotlin["id"], "kotlin");
    assert_eq!(kotlin["kind"], "Technology");
    assert_eq!(kotlin["path"], "kotlin.md");
    assert_eq!(kotlin["tags"], serde_json::json!(["language"]));

    let profile = note_by_title(&value, "Profile Tailors");
    assert!(
        profile["id"].is_null(),
        "a note without frontmatter id must serialize null: {profile}"
    );
    assert_eq!(profile["path"], "projects/profile-tailors.md");
    assert_eq!(profile["tags"], serde_json::json!([]));
    assert_eq!(profile["starred"], false);
    let keys = profile.as_object().unwrap().keys().collect::<Vec<_>>();
    assert_eq!(keys, vec!["id", "kind", "path", "starred", "tags", "title"]);

    // The human path is unchanged: text lines, and warnings on stderr.
    let human = run(dir.path(), &["list"]);
    assert_eq!(
        String::from_utf8_lossy(&human.stdout),
        "Cortex [Project]  cortex.md\nKotlin [Technology]  kotlin.md\nProfile Tailors [Project]  projects/profile-tailors.md\n"
    );
    assert!(stderr(&human).contains("Warning: projects/profile-tailors.md"));
}

#[test]
fn search_json_filters_like_the_human_path_and_reports_empty_results_as_an_array() {
    let dir = broken_vault();
    let output = run(
        dir.path(),
        &["search", "LENGUAJE", "--type", "Technology", "--json"],
    );
    assert!(output.status.success());
    let value = parse(&output);
    assert_eq!(note_ids(&value), vec!["Kotlin"]);
    assert!(value["warnings"].as_array().is_some());

    let empty = run(dir.path(), &["search", "inexistente", "--json"]);
    assert!(empty.status.success());
    let value = parse(&empty);
    assert_eq!(value["notes"], serde_json::json!([]));
    assert_eq!(
        String::from_utf8_lossy(&run(dir.path(), &["search", "inexistente"]).stdout),
        "No matching notes.\n"
    );
}

#[test]
fn show_json_includes_the_raw_source_and_the_body_links() {
    let dir = broken_vault();
    let output = run(dir.path(), &["show", "Profile Tailors", "--json"]);
    assert!(output.status.success());
    let value = parse(&output);
    assert!(value["id"].is_null());
    assert_eq!(value["title"], "Profile Tailors");
    assert_eq!(value["kind"], "Project");
    assert_eq!(value["path"], "projects/profile-tailors.md");
    assert_eq!(value["tags"], serde_json::json!([]));
    assert_eq!(value["starred"], false);
    assert_eq!(value["source"], PROFILE);
    assert_eq!(
        value["links"],
        serde_json::json!(["Kotlin", "Spring Boot", "Missing"])
    );
    assert_eq!(value["warnings"].as_array().unwrap().len(), 2);

    let human = run(dir.path(), &["show", "Profile Tailors"]);
    assert_eq!(String::from_utf8_lossy(&human.stdout), PROFILE);
}

#[test]
fn graph_json_nests_the_source_and_target_note_objects() {
    let dir = broken_vault();
    let output = run(dir.path(), &["graph", "--json"]);
    assert!(output.status.success());
    let value = parse(&output);
    let edges = value["edges"].as_array().expect("edges array");
    assert_eq!(edges.len(), 3);
    assert_eq!(edges[0]["source"]["title"], "Cortex");
    assert_eq!(edges[0]["source"]["id"], "cortex");
    assert_eq!(edges[0]["predicate"], "USES");
    assert_eq!(edges[0]["target"]["title"], "Kotlin");
    assert_eq!(edges[0]["target"]["path"], "kotlin.md");
    assert_eq!(edges[0]["target"]["kind"], "Technology");
    assert_eq!(edges[1]["source"]["title"], "Profile Tailors");
    assert_eq!(edges[1]["predicate"], "LINKS");
    assert_eq!(edges[2]["predicate"], "USES");
    assert_eq!(value["warnings"].as_array().unwrap().len(), 2);

    let focused = run(
        dir.path(),
        &[
            "graph",
            "Kotlin",
            "--direction",
            "incoming",
            "--predicate",
            "links",
            "--json",
        ],
    );
    assert!(focused.status.success());
    let value = parse(&focused);
    let edges = value["edges"].as_array().unwrap();
    assert_eq!(edges.len(), 1);
    assert_eq!(edges[0]["source"]["title"], "Profile Tailors");
    assert_eq!(edges[0]["predicate"], "LINKS");
    assert_eq!(edges[0]["target"]["title"], "Kotlin");

    let unknown = run(
        dir.path(),
        &["graph", "Spring Boot", "--predicate", "USES", "--json"],
    );
    assert!(
        !unknown.status.success(),
        "an unresolved focus must still fail"
    );
    assert_eq!(stderr(&unknown), "Error: Note not found: \"Spring Boot\"\n");

    let clean = healthy_vault();
    let empty = run(
        clean.path(),
        &["graph", "--predicate", "REQUIRES", "--json"],
    );
    assert!(empty.status.success());
    let value = parse(&empty);
    assert_eq!(value["edges"], serde_json::json!([]));
    assert_eq!(
        String::from_utf8_lossy(&run(clean.path(), &["graph", "--predicate", "REQUIRES"]).stdout),
        "No matching relationships.\n"
    );
}

#[test]
fn shared_json_shares_the_list_shape() {
    let dir = broken_vault();
    let output = run(
        dir.path(),
        &["shared", "Cortex", "Profile Tailors", "--json"],
    );
    assert!(output.status.success());
    let value = parse(&output);
    assert_eq!(note_ids(&value), vec!["Kotlin"]);
    assert_eq!(
        value.as_object().unwrap().keys().collect::<Vec<_>>(),
        vec!["notes", "warnings"]
    );
    assert_eq!(
        note_by_title(&value, "Kotlin")["id"],
        serde_json::json!("kotlin")
    );

    let human = run(dir.path(), &["shared", "Cortex", "Profile Tailors"]);
    assert_eq!(
        String::from_utf8_lossy(&human.stdout),
        "Kotlin [Technology]  kotlin.md\n"
    );
}

#[test]
fn every_json_response_carries_top_level_warnings() {
    let dir = broken_vault();
    let commands: [&[&str]; 6] = [
        &["check", "--json"],
        &["list", "--json"],
        &["search", "kotlin", "--json"],
        &["graph", "--json"],
        &["shared", "Cortex", "Profile Tailors", "--json"],
        &["show", "Kotlin", "--json"],
    ];
    for args in commands {
        let output = run(dir.path(), args);
        let value = parse(&output);
        assert!(
            value["warnings"].is_array(),
            "{args:?} must expose top-level warnings: {value}"
        );
        assert!(
            !stderr(&output).contains("Warning:"),
            "{args:?} must not print human warnings: {}",
            stderr(&output)
        );
    }
}

#[test]
fn json_mode_reports_a_missing_notes_root_without_a_success_object() {
    let parent = tempdir().unwrap();
    let workspace = parent.path().join("not-a-vault");
    let expected = format!(
        "Error: Notes root does not exist: {}\n",
        std::path::absolute(&workspace).unwrap().display()
    );
    for args in [
        vec!["check", "--json"],
        vec!["list", "--json"],
        vec!["graph", "--json"],
    ] {
        let output = run(&workspace, &args);
        assert!(!output.status.success(), "{args:?} must exit non-zero");
        assert!(
            output.stdout.is_empty(),
            "{args:?} must not print a success object for a missing root: {:?}",
            String::from_utf8_lossy(&output.stdout)
        );
        assert_eq!(stderr(&output), expected, "{args:?} must name the root");
    }

    // An existing empty directory stays a valid vault, in JSON mode too.
    let empty = tempdir().unwrap();
    let output = run(empty.path(), &["check", "--json"]);
    assert!(output.status.success());
    let value = parse(&output);
    assert_eq!(value["notes"], 0);
    assert_eq!(value["relationships"], 0);
    assert_eq!(value["warnings"], serde_json::json!([]));
    assert_eq!(stderr(&output), "");
}

#[test]
fn json_mode_keeps_resolution_errors_on_stderr_with_a_failing_exit_code() {
    let dir = broken_vault();
    for args in [
        vec!["show", "Spring Boot", "--json"],
        vec!["graph", "Spring Boot", "--json"],
        vec!["shared", "Cortex", "Spring Boot", "--json"],
    ] {
        let output = run(dir.path(), &args);
        assert!(!output.status.success(), "{args:?} must exit non-zero");
        assert!(
            output.stdout.is_empty(),
            "{args:?} must not print JSON when it fails: {:?}",
            String::from_utf8_lossy(&output.stdout)
        );
        assert_eq!(
            stderr(&output),
            "Error: Note not found: \"Spring Boot\"\n",
            "{args:?} must report the error on stderr"
        );
    }
}
