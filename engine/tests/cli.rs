use std::fs;
use std::path::Path;
use std::process::{Command, Output};
use tempfile::tempdir;

fn run(workspace: &Path, args: &[&str]) -> Output {
    Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(workspace)
        .args(args)
        .output()
        .unwrap()
}

fn successful(output: Output) -> String {
    assert!(
        output.status.success(),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    String::from_utf8(output.stdout).unwrap()
}

#[test]
fn restores_graph_from_markdown_after_an_external_edit() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    successful(run(root, &["new", "Kotlin", "--type", "Technology"]));
    let created = successful(run(
        root,
        &[
            "new",
            "Profile Tailors",
            "--type",
            "Project",
            "--body",
            "A profile builder",
            "--relation",
            "USES=[[Kotlin]]",
        ],
    ));
    let project_path = Path::new(created.trim());
    let original = fs::read_to_string(project_path).unwrap();
    assert!(original.contains("id:"));
    assert_eq!(
        successful(run(root, &["show", "Profile Tailors"])),
        original
    );
    assert!(
        successful(run(
            root,
            &["search", "PROFILE BUILDER", "--type", "Project"]
        ))
        .contains("Profile Tailors")
    );

    let relationships = [
        "graph",
        "Kotlin",
        "--direction",
        "incoming",
        "--predicate",
        "uses",
        "--type",
        "Project",
    ];
    assert_eq!(
        successful(run(root, &relationships)).trim(),
        "Profile Tailors [Project] -USES-> Kotlin [Technology]"
    );

    fs::write(
        project_path,
        "---\r\ntitle: Profile Tailors\r\ntype: Project\r\n---\r\n\r\nUpdated externally.\r\n",
    )
    .unwrap();
    assert_eq!(
        successful(run(root, &relationships)).trim(),
        "No matching relationships."
    );
    assert!(successful(run(root, &["search", "updated externally"])).contains("Profile Tailors"));
    assert_eq!(
        successful(run(root, &["check"])).trim(),
        "2 notes, 0 relationships."
    );
}

#[test]
fn queries_the_sample_graph_and_intersects_typed_targets() {
    let example = Path::new(env!("CARGO_MANIFEST_DIR")).join("examples/profile-tailors");
    assert_eq!(
        successful(run(&example, &["check"])).trim(),
        "6 notes, 6 relationships."
    );
    let shared = successful(run(
        &example,
        &[
            "shared",
            "cortex",
            "profile-tailors",
            "--predicate",
            "USES",
            "--type",
            "Technology",
        ],
    ));
    assert!(shared.contains("Kotlin [Technology]"));
    assert!(shared.contains("PostgreSQL [Technology]"));
    assert!(!shared.contains("Spring Boot"));
}

#[test]
fn diagnoses_ambiguous_and_missing_targets_without_hiding_healthy_notes() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let notes = root.join("notes");
    fs::create_dir_all(notes.join("languages")).unwrap();
    fs::write(notes.join("kotlin.md"), "# Kotlin\n").unwrap();
    fs::write(
        notes.join("languages/kotlin.md"),
        "---\nid: kotlin-language\ntitle: Kotlin\n---\n",
    )
    .unwrap();
    fs::write(notes.join("invalid.md"), "---\ntitle: Missing delimiter\n").unwrap();
    fs::write(
        notes.join("project.md"),
        r#"---
relations:
  - predicate: USES
    target: "[[Kotlin]]"
  - predicate: USES
    target: "[[Missing]]"
  - predicate: USES
    target: "[[languages/kotlin]]"
---
"#,
    )
    .unwrap();
    let check = run(root, &["check"]);
    assert!(!check.status.success());
    assert_eq!(
        String::from_utf8(check.stdout).unwrap().trim(),
        "3 notes, 1 relationships."
    );
    let warnings = String::from_utf8(check.stderr).unwrap();
    assert!(warnings.contains("invalid.md: frontmatter is missing its closing ---"));
    assert!(warnings.contains("Ambiguous note"));
    assert!(warnings.contains("Note not found"));
    assert!(successful(run(root, &["show", "kotlin-language"])).contains("title: Kotlin"));
}

#[test]
fn body_wikilinks_create_links_and_backlinks() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let notes = root.join("notes");
    fs::create_dir_all(&notes).unwrap();
    fs::write(
        notes.join("kotlin.md"),
        "---
id: kotlin
title: Kotlin
---

Lenguaje.
",
    )
    .unwrap();
    fs::write(
        notes.join("project.md"),
        "---
id: project
title: Profile Tailors
---

Usa [[Kotlin]] y deja `[[PostgreSQL]]` fuera.
",
    )
    .unwrap();

    assert_eq!(
        successful(run(
            root,
            &[
                "graph",
                "Kotlin",
                "--direction",
                "incoming",
                "--predicate",
                "links"
            ]
        ))
        .trim(),
        "Profile Tailors [Note] -LINKS-> Kotlin [Note]"
    );
    let healthy = run(root, &["check"]);
    assert_eq!(
        String::from_utf8(healthy.stdout).unwrap().trim(),
        "2 notes, 1 relationships."
    );
    assert!(healthy.status.success());
    assert!(
        String::from_utf8(healthy.stderr).unwrap().is_empty(),
        "the backticked target must not create a link or a warning"
    );

    fs::write(
        notes.join("project.md"),
        "---
id: project
title: Profile Tailors
---

Usa [[Kotlin]], [[Spring Boot]] y [[Kotlin]] otra vez.
",
    )
    .unwrap();
    let broken = run(root, &["check"]);
    assert_eq!(
        String::from_utf8(broken.stdout).unwrap().trim(),
        "2 notes, 1 relationships."
    );
    assert!(!broken.status.success());
    assert!(
        String::from_utf8(broken.stderr)
            .unwrap()
            .contains("project.md: Note not found: \"Spring Boot\"")
    );
}
