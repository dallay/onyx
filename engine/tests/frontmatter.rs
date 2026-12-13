//! The `show` payload carries the complete frontmatter, not only the modelled fields.
//!
//! Every assertion runs the real binary and reads the JSON a client would decode, so the
//! panel that displays properties sees exactly what the engine retains.

use serde_json::{Value, json};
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

/// Known and unknown keys in one block, with one value of each shape.
const PROFILE: &str = "---
id: profile-tailors
title: Profile Tailors
type: Project
tags: [saas, backend]
source: chat
author: Alguien
published: 2024-01-02
draft: false
rating: 4.5
weight: 7
areas:
  - perfiles
  - sastreria
meta:
  origin: import
  revision: 3
relations:
  - predicate: USES
    target: \"[[Kotlin]]\"
---

Usa [[Kotlin]].
";

/// Only keys the engine does not model.
const INBOX: &str = "---
source: chat
author: Alguien
published: 2024-01-02
---

Sin campos modelados.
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

fn parse(output: &Output) -> Value {
    serde_json::from_slice(&output.stdout).unwrap_or_else(|error| {
        panic!(
            "stdout must be valid JSON, got {:?} ({error})",
            String::from_utf8_lossy(&output.stdout)
        )
    })
}

/// The exact bytes a JSON command writes, trailing newline included.
fn json_line(workspace: &Path, args: &[&str]) -> String {
    let mut args = args.to_vec();
    args.push("--json");
    let output = run(workspace, &args);
    assert!(
        output.status.success(),
        "{args:?} failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    String::from_utf8(output.stdout).unwrap()
}

fn show_json(workspace: &Path, note: &str) -> Value {
    let output = run(workspace, &["show", note, "--json"]);
    assert!(
        output.status.success(),
        "show {note:?} failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    parse(&output)
}

#[test]
fn show_answers_every_frontmatter_key_a_note_writes() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "inbox.md", INBOX);

    let value = show_json(dir.path(), "inbox");
    assert_eq!(
        value["frontmatter"],
        json!({
            "source": "chat",
            "author": "Alguien",
            "published": "2024-01-02",
        }),
        "a key the engine does not model must survive the read path: {value}"
    );

    // The modelled fields keep their meaning when the frontmatter carries none of them.
    assert!(value["id"].is_null());
    assert_eq!(value["title"], "inbox");
    assert_eq!(value["kind"], "Note");
    assert_eq!(value["path"], "inbox.md");
    assert_eq!(value["tags"], json!([]));
}

#[test]
fn frontmatter_keys_are_written_in_a_stable_order() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "inbox.md", INBOX);

    let line = json_line(dir.path(), &["show", "inbox"]);
    assert!(
        line.contains(
            r#""frontmatter":{"author":"Alguien","published":"2024-01-02","source":"chat"}"#
        ),
        "the frontmatter object must be ordered by key so a client renders a stable panel: {line}"
    );
}

#[test]
fn show_keeps_modelled_and_unknown_keys_under_their_original_names() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "profile.md", PROFILE);

    let value = show_json(dir.path(), "Profile Tailors");
    assert_eq!(
        value["frontmatter"],
        json!({
            "id": "profile-tailors",
            "title": "Profile Tailors",
            "type": "Project",
            "tags": ["saas", "backend"],
            "source": "chat",
            "author": "Alguien",
            "published": "2024-01-02",
            "draft": false,
            "rating": 4.5,
            "weight": 7,
            "areas": ["perfiles", "sastreria"],
            "meta": {"origin": "import", "revision": 3},
            "relations": [{"predicate": "USES", "target": "[[Kotlin]]"}],
        }),
        "{value}"
    );

    // The modelled fields are still their own payload fields, with the same values.
    assert_eq!(value["id"], "profile-tailors");
    assert_eq!(value["title"], "Profile Tailors");
    assert_eq!(value["kind"], "Project");
    assert_eq!(value["tags"], json!(["saas", "backend"]));
    assert_eq!(value["links"], json!(["Kotlin"]));

    // The frontmatter keeps the key the file wrote, not the payload field name.
    assert_eq!(value["frontmatter"]["type"], "Project");
    assert!(
        value["frontmatter"].get("kind").is_none(),
        "the frontmatter must not invent a `kind` key: {value}"
    );
}

#[test]
fn frontmatter_values_keep_their_yaml_shape() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "profile.md", PROFILE);

    let value = show_json(dir.path(), "Profile Tailors");
    let frontmatter = &value["frontmatter"];

    // A string stays a string, even when it looks like a date.
    assert!(frontmatter["published"].is_string());
    assert_eq!(frontmatter["published"], "2024-01-02");
    // An integer stays an integer and is not widened to a float.
    assert_eq!(frontmatter["weight"], json!(7));
    assert!(frontmatter["weight"].is_i64(), "{}", frontmatter["weight"]);
    // A float stays a float.
    assert_eq!(frontmatter["rating"], json!(4.5));
    assert!(frontmatter["rating"].is_f64(), "{}", frontmatter["rating"]);
    // A boolean stays a boolean.
    assert_eq!(frontmatter["draft"], json!(false));
    assert!(frontmatter["draft"].is_boolean());
    // A list stays a list, in document order.
    assert_eq!(frontmatter["areas"], json!(["perfiles", "sastreria"]));
    // A nested mapping stays a mapping, nested keys and all.
    assert_eq!(
        frontmatter["meta"],
        json!({"origin": "import", "revision": 3})
    );
    assert_eq!(frontmatter["meta"]["revision"], json!(3));
}

#[test]
fn a_note_without_frontmatter_answers_an_empty_object() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "loose.md", "Sin frontmatter.\n");
    note_file(dir.path(), "empty.md", "---\n---\n\nCuerpo vacio.\n");

    for (note, title) in [("loose", "loose"), ("empty", "empty")] {
        let value = show_json(dir.path(), note);
        assert_eq!(
            value["frontmatter"],
            json!({}),
            "a note with no frontmatter must answer an empty object, not null: {value}"
        );
        assert_eq!(value["title"], title);
        assert_eq!(value["kind"], "Note");
    }
}

#[test]
fn a_duplicate_frontmatter_key_is_reported_and_the_note_is_not_loaded() {
    let dir = tempdir().unwrap();
    note_file(
        dir.path(),
        "duplicate.md",
        "---\ntitle: uno\ntitle: dos\n---\n\nCuerpo.\n",
    );

    let output = run(dir.path(), &["check", "--json"]);
    assert!(
        !output.status.success(),
        "a duplicate frontmatter key is still a workspace issue"
    );
    let value = parse(&output);
    assert_eq!(value["notes"], 0, "{value}");
    assert_eq!(value["relationships"], 0);
    let warnings = value["warnings"].as_array().unwrap();
    assert_eq!(warnings.len(), 1, "{value}");
    let warning = warnings[0].as_str().unwrap();
    assert!(warning.starts_with("duplicate.md: "), "{warning}");
    assert!(
        warning.contains("duplicate mapping key: title"),
        "{warning}"
    );
}

#[test]
fn check_list_graph_and_backlinks_include_the_vault_starred_field() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "cortex.md", CORTEX);
    note_file(dir.path(), "profile.md", PROFILE);

    assert_eq!(
        json_line(dir.path(), &["check"]),
        "{\"notes\":3,\"relationships\":3,\"warnings\":[]}\n"
    );
    assert_eq!(
        json_line(dir.path(), &["list"]),
        "{\"notes\":[{\"id\":\"cortex\",\"title\":\"Cortex\",\"kind\":\"Project\",\"path\":\"cortex.md\",\"tags\":[],\"starred\":false},{\"id\":\"kotlin\",\"title\":\"Kotlin\",\"kind\":\"Technology\",\"path\":\"kotlin.md\",\"tags\":[\"language\"],\"starred\":false},{\"id\":\"profile-tailors\",\"title\":\"Profile Tailors\",\"kind\":\"Project\",\"path\":\"profile.md\",\"tags\":[\"saas\",\"backend\"],\"starred\":false}],\"warnings\":[]}\n"
    );
    assert_eq!(
        json_line(dir.path(), &["graph"]),
        "{\"edges\":[{\"source\":{\"id\":\"cortex\",\"title\":\"Cortex\",\"kind\":\"Project\",\"path\":\"cortex.md\",\"tags\":[],\"starred\":false},\"predicate\":\"USES\",\"target\":{\"id\":\"kotlin\",\"title\":\"Kotlin\",\"kind\":\"Technology\",\"path\":\"kotlin.md\",\"tags\":[\"language\"],\"starred\":false}},{\"source\":{\"id\":\"profile-tailors\",\"title\":\"Profile Tailors\",\"kind\":\"Project\",\"path\":\"profile.md\",\"tags\":[\"saas\",\"backend\"],\"starred\":false},\"predicate\":\"LINKS\",\"target\":{\"id\":\"kotlin\",\"title\":\"Kotlin\",\"kind\":\"Technology\",\"path\":\"kotlin.md\",\"tags\":[\"language\"],\"starred\":false}},{\"source\":{\"id\":\"profile-tailors\",\"title\":\"Profile Tailors\",\"kind\":\"Project\",\"path\":\"profile.md\",\"tags\":[\"saas\",\"backend\"],\"starred\":false},\"predicate\":\"USES\",\"target\":{\"id\":\"kotlin\",\"title\":\"Kotlin\",\"kind\":\"Technology\",\"path\":\"kotlin.md\",\"tags\":[\"language\"],\"starred\":false}}],\"warnings\":[]}\n"
    );
    assert_eq!(
        json_line(dir.path(), &["backlinks", "Kotlin"]),
        "{\"backlinks\":[{\"source\":{\"id\":\"cortex\",\"title\":\"Cortex\",\"kind\":\"Project\",\"path\":\"cortex.md\",\"tags\":[],\"starred\":false},\"predicate\":\"USES\"},{\"source\":{\"id\":\"profile-tailors\",\"title\":\"Profile Tailors\",\"kind\":\"Project\",\"path\":\"profile.md\",\"tags\":[\"saas\",\"backend\"],\"starred\":false},\"predicate\":\"LINKS\"},{\"source\":{\"id\":\"profile-tailors\",\"title\":\"Profile Tailors\",\"kind\":\"Project\",\"path\":\"profile.md\",\"tags\":[\"saas\",\"backend\"],\"starred\":false},\"predicate\":\"USES\"}],\"warnings\":[]}\n"
    );
}

#[test]
fn show_carries_note_fields_and_the_complete_frontmatter() {
    let dir = tempdir().unwrap();
    note_file(dir.path(), "kotlin.md", KOTLIN);
    note_file(dir.path(), "profile.md", PROFILE);

    let value = show_json(dir.path(), "Profile Tailors");
    assert_eq!(
        value.as_object().unwrap().keys().collect::<Vec<_>>(),
        vec![
            "frontmatter",
            "id",
            "kind",
            "links",
            "path",
            "source",
            "starred",
            "tags",
            "title",
            "warnings"
        ],
        "the protocol must include both vault-level starred state and full frontmatter: {value}"
    );
    assert_eq!(value["path"], "profile.md");
    assert_eq!(value["source"], PROFILE);
    assert_eq!(value["links"], json!(["Kotlin"]));
    assert_eq!(value["warnings"], json!([]));

    // The text path is untouched: it still prints the original Markdown.
    let human = run(dir.path(), &["show", "Profile Tailors"]);
    assert!(human.status.success());
    assert_eq!(String::from_utf8(human.stdout).unwrap(), PROFILE);
}
