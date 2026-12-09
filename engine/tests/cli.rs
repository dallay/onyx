use serde_json::{Value, json};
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

/// Run one command with [stdin] as its standard input.
fn run_with_stdin(workspace: &Path, args: &[&str], stdin: &str) -> Output {
    use std::io::Write as _;
    use std::process::Stdio;
    let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(workspace)
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(stdin.as_bytes())
        .unwrap();
    child.wait_with_output().unwrap()
}

fn successful(output: Output) -> String {
    assert!(
        output.status.success(),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    String::from_utf8(output.stdout).unwrap()
}

/// The notes root as the engine resolves it: absolute workspace, flag joined.
fn resolved_root(workspace: &Path, notes_root: Option<&str>) -> std::path::PathBuf {
    let workspace = std::path::absolute(workspace).unwrap();
    match notes_root {
        Some(root) => workspace.join(root),
        None => workspace,
    }
}

fn root_error(message: &str, workspace: &Path, notes_root: Option<&str>) -> String {
    format!(
        "Error: {message}: {}\n",
        resolved_root(workspace, notes_root).display()
    )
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
        fs::canonicalize(project_path.parent().unwrap()).unwrap(),
        fs::canonicalize(root).unwrap(),
        "new must create the note in the vault root"
    );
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
fn new_names_the_file_after_the_title_as_it_was_written() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();

    // Capitals, spaces and accents are the title, so they are the file name.
    let first = successful(run(root, &["new", "Reunión de Equipo"]));
    assert!(first.trim().ends_with("Reunión de Equipo.md"), "{first}");
    assert!(root.join("Reunión de Equipo.md").is_file());

    // The name is taken, so the next one is numbered beside it and nothing is overwritten.
    let second = successful(run(root, &["new", "Reunión de Equipo"]));
    assert!(
        second.trim().ends_with("Reunión de Equipo 1.md"),
        "{second}"
    );
    assert!(root.join("Reunión de Equipo 1.md").is_file());

    // A title nothing can be made of is still refused, and writes nothing.
    let refused = run(root, &["new", "???"]);
    assert!(!refused.status.success());
    assert!(
        String::from_utf8_lossy(&refused.stderr)
            .contains("A note title needs a letter or a number"),
        "{}",
        String::from_utf8_lossy(&refused.stderr)
    );
    assert_eq!(fs::read_dir(root).unwrap().count(), 2, "only the two notes");
}

#[test]
fn queries_the_sample_graph_and_intersects_typed_targets() {
    let example = Path::new(env!("CARGO_MANIFEST_DIR")).join("examples/profile-tailors");
    assert_eq!(
        successful(run(&example, &["--notes-root", "notes", "check"])).trim(),
        "6 notes, 6 relationships."
    );
    let shared = successful(run(
        &example,
        &[
            "--notes-root",
            "notes",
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
    let notes = root;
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
    let notes = root;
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

#[test]
fn a_vault_with_notes_at_the_root_is_read_without_the_flag() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(
        root.join("a.md"),
        "---
id: a
title: A
---

Enlaza [[b]].
",
    )
    .unwrap();
    fs::create_dir_all(root.join("sub")).unwrap();
    fs::write(
        root.join("sub/b.md"),
        "---
id: b
title: B
---

Enlaza [[a]].
",
    )
    .unwrap();

    // Hidden entries are not notes, wherever they sit in the vault.
    for hidden in [".obsidian/app.md", ".git/objects.md"] {
        let path = root.join(hidden);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, "No es una nota.\n").unwrap();
    }
    fs::write(root.join(".DS_Store"), "No es una nota.\n").unwrap();

    let check = run(root, &["check"]);
    assert_eq!(
        String::from_utf8(check.stdout).unwrap().trim(),
        "2 notes, 2 relationships."
    );
    assert!(
        check.status.success(),
        "hidden entries must not become notes or warnings: {}",
        String::from_utf8_lossy(&check.stderr)
    );

    assert_eq!(
        successful(run(root, &["backlinks", "a"])).trim(),
        "B [Note] -LINKS-> A [Note]"
    );
    assert_eq!(
        successful(run(root, &["backlinks", "b"])).trim(),
        "A [Note] -LINKS-> B [Note]"
    );
    // Paths stay relative to the vault root, subdirectories included.
    assert_eq!(
        successful(run(root, &["list"])).trim(),
        "A [Note]  a.md\nB [Note]  sub/b.md"
    );
}

#[test]
fn notes_root_flag_narrows_indexing_to_a_subdirectory() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::create_dir_all(root.join("projects")).unwrap();
    fs::create_dir_all(root.join("notes")).unwrap();
    fs::write(
        root.join("kotlin.md"),
        "---
id: kotlin
title: Kotlin
---

Lenguaje.
",
    )
    .unwrap();
    fs::write(
        root.join("projects/pt.md"),
        "---
id: pt
title: Profile Tailors
---

Usa [[Kotlin]].
",
    )
    .unwrap();
    fs::write(
        root.join("notes/archive.md"),
        "---
id: archive
title: Archive
---

Nota archivada.
",
    )
    .unwrap();

    assert_eq!(
        successful(run(root, &["check"])).trim(),
        "3 notes, 1 relationships."
    );

    // The narrowing root is still relative to the workspace, and the reported path
    // is relative to that root, not to the workspace.
    assert_eq!(
        successful(run(root, &["--notes-root", "notes", "check"])).trim(),
        "1 notes, 0 relationships."
    );
    assert_eq!(
        successful(run(root, &["--notes-root", "notes", "list"])).trim(),
        "Archive [Note]  archive.md"
    );
    assert_eq!(
        successful(run(root, &["--notes-root", "projects", "list"])).trim(),
        "Profile Tailors [Note]  pt.md"
    );

    let outside = run(root, &["--notes-root", "notes", "backlinks", "Kotlin"]);
    assert!(
        !outside.status.success(),
        "a narrowed root must not reach notes above it"
    );
    assert!(
        String::from_utf8(outside.stderr)
            .unwrap()
            .contains("Note not found: \"Kotlin\"")
    );
}

#[test]
fn a_missing_workspace_fails_instead_of_reporting_an_empty_vault() {
    let parent = tempdir().unwrap();
    let workspace = parent.path().join("not-a-vault");
    let commands: [&[&str]; 6] = [
        &["check"],
        &["list"],
        &["search", "kotlin"],
        &["graph"],
        &["backlinks", "Kotlin"],
        &["show", "Kotlin"],
    ];
    for args in commands {
        let output = run(&workspace, args);
        assert!(
            !output.status.success(),
            "{args:?} must not turn a wrong directory into an empty vault"
        );
        assert!(
            output.stdout.is_empty(),
            "{args:?} must not print a success payload: {:?}",
            String::from_utf8_lossy(&output.stdout)
        );
        assert_eq!(
            String::from_utf8(output.stderr).unwrap(),
            root_error("Notes root does not exist", &workspace, None),
            "{args:?} must name the resolved notes root"
        );
    }
}

#[test]
fn a_missing_explicit_notes_root_fails_instead_of_reporting_an_empty_vault() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(root.join("a.md"), "---\ntitle: A\n---\n").unwrap();

    for args in [
        vec!["--notes-root", "does-not-exist", "check"],
        vec!["--notes-root", "does-not-exist", "list"],
    ] {
        let output = run(root, &args);
        assert!(!output.status.success(), "{args:?} must fail");
        assert!(
            output.stdout.is_empty(),
            "{args:?} must not print a success payload: {:?}",
            String::from_utf8_lossy(&output.stdout)
        );
        assert_eq!(
            String::from_utf8(output.stderr).unwrap(),
            root_error("Notes root does not exist", root, Some("does-not-exist")),
            "{args:?} must name the resolved notes root"
        );
    }

    // The workspace itself is still a valid vault, so the defect is only the flag.
    assert_eq!(
        successful(run(root, &["check"])).trim(),
        "1 notes, 0 relationships."
    );
}

#[test]
fn a_notes_root_that_is_a_file_fails_instead_of_reporting_an_empty_vault() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(root.join("not-a-directory.md"), "No es un directorio.\n").unwrap();

    let output = run(root, &["--notes-root", "not-a-directory.md", "check"]);
    assert!(!output.status.success(), "a file is not a notes root");
    assert!(
        output.stdout.is_empty(),
        "a file root must not print a success payload: {:?}",
        String::from_utf8_lossy(&output.stdout)
    );
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        root_error(
            "Notes root is not a directory",
            root,
            Some("not-a-directory.md")
        )
    );

    // The same check applies to the default root when the workspace is a file.
    let file_workspace = root.join("not-a-directory.md");
    let output = run(&file_workspace, &["check"]);
    assert!(!output.status.success());
    assert!(output.stdout.is_empty());
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        root_error("Notes root is not a directory", &file_workspace, None)
    );
}

#[test]
fn an_existing_empty_directory_is_a_valid_empty_vault() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::create_dir_all(root.join("notes")).unwrap();

    let check = run(root, &["--notes-root", "notes", "check"]);
    assert!(
        check.status.success(),
        "an empty vault is valid: {}",
        String::from_utf8_lossy(&check.stderr)
    );
    assert_eq!(
        String::from_utf8(check.stdout).unwrap(),
        "0 notes, 0 relationships.\n"
    );
    assert!(
        check.stderr.is_empty(),
        "an empty vault is not a problem: {:?}",
        String::from_utf8_lossy(&check.stderr)
    );
    assert_eq!(
        successful(run(root, &["--notes-root", "notes", "list"])),
        "No matching notes.\n"
    );

    // Files that are not Markdown do not make the directory invalid either.
    fs::write(root.join("notes/readme.txt"), "No es una nota.\n").unwrap();
    fs::write(root.join("notes/.DS_Store"), "No es una nota.\n").unwrap();
    assert_eq!(
        successful(run(root, &["--notes-root", "notes", "check"])).trim(),
        "0 notes, 0 relationships."
    );

    // The default root follows the same rule.
    let default = tempdir().unwrap();
    assert_eq!(
        successful(run(default.path(), &["check"])).trim(),
        "0 notes, 0 relationships."
    );
}

#[test]
fn set_body_reads_the_new_body_from_stdin() {
    use std::io::Write as _;
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(
        root.join("note.md"),
        "---\nid: n\ntitle: Alpine\nstatus: active\n---\n\nViejo.\n",
    )
    .unwrap();
    let mut child = Command::new(env!("CARGO_BIN_EXE_onyx"))
        .arg("--workspace")
        .arg(root)
        .args(["set-body", "Alpine"])
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(b"Desde stdin.\n")
        .unwrap();
    let output = child.wait_with_output().unwrap();
    assert!(
        output.status.success(),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    assert_eq!(String::from_utf8(output.stdout).unwrap().trim(), "note.md");
    let on_disk = fs::read_to_string(root.join("note.md")).unwrap();
    assert!(on_disk.contains("status: active"), "{on_disk}");
    assert!(on_disk.contains("Desde stdin."), "{on_disk}");
    assert!(!on_disk.contains("Viejo."), "{on_disk}");
}

#[test]
fn delete_moves_the_note_into_the_vault_trash_and_prints_where() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let body = "---\nid: alpine\ntitle: Alpine\nstatus: active\n---\n\nCuerpo.\n";
    fs::write(root.join("alpine.md"), body).unwrap();

    let trashed = successful(run(root, &["delete", "Alpine"]));
    let trashed = trashed.trim();
    assert!(trashed.starts_with(".trash/"), "{trashed}");
    assert!(trashed.ends_with("-alpine.md"), "{trashed}");
    assert!(
        !root.join("alpine.md").exists(),
        "the note left the notes root"
    );
    assert_eq!(fs::read_to_string(root.join(trashed)).unwrap(), body);
    assert_eq!(
        successful(run(root, &["check"])).trim(),
        "0 notes, 0 relationships."
    );

    // A note that does not exist is refused and nothing is moved.
    let missing = run(root, &["delete", "Missing"]);
    assert!(!missing.status.success());
    assert!(String::from_utf8_lossy(&missing.stderr).contains("Note not found"));
    assert_eq!(fs::read_to_string(root.join(trashed)).unwrap(), body);
}

#[test]
fn rename_names_the_file_after_the_title_and_rewrites_the_links_to_it() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    // The file name is not the title, so `[[Kotlin]]` really does resolve through the title.
    fs::write(
        root.join("k1.md"),
        "---\nid: kotlin\ntitle: Kotlin\nstatus: active\n---\n\nCuerpo.\n",
    )
    .unwrap();
    fs::write(
        root.join("cortex.md"),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin]].\n",
    )
    .unwrap();

    let output = run(root, &["rename", "Kotlin", "Kotlin JVM"]);
    assert_eq!(
        String::from_utf8(output.stderr.clone()).unwrap(),
        "",
        "a rename that fixes every link has nothing to warn about"
    );
    assert_eq!(successful(output).trim(), "Kotlin JVM.md");
    assert!(
        !root.join("k1.md").exists(),
        "the file is named after the title"
    );
    assert_eq!(
        fs::read_to_string(root.join("Kotlin JVM.md")).unwrap(),
        "---\nid: kotlin\ntitle: Kotlin JVM\nstatus: active\n---\n\nCuerpo.\n"
    );
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin JVM]].\n"
    );

    // `--json` publishes the same answer the protocol does, the rewritten notes included.
    let json = successful(run(root, &["--json", "rename", "Kotlin JVM", "Kotlin VM"]));
    let payload: serde_json::Value = serde_json::from_str(&json).unwrap();
    assert_eq!(payload["title"], "Kotlin VM");
    assert_eq!(payload["path"], "Kotlin VM.md");
    assert_eq!(payload["previous_path"], "Kotlin JVM.md");
    assert_eq!(payload["rewritten"], 1);
    assert_eq!(payload["rewritten_paths"], serde_json::json!(["cortex.md"]));
    assert_eq!(payload["broken_links"], 0);
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[Kotlin VM]].\n"
    );

    // An empty title is refused with a nonzero exit code and the file is untouched.
    let blank = run(root, &["rename", "Kotlin VM", "   "]);
    assert!(!blank.status.success());
    assert!(String::from_utf8_lossy(&blank.stderr).contains("A note needs a title"));
    assert!(
        fs::read_to_string(root.join("Kotlin VM.md"))
            .unwrap()
            .contains("title: Kotlin VM")
    );
}

/// Una nota con un comentario dentro del bloque y valores con su ortografia propia,
/// para probar que `set-properties` solo toca las lineas de las claves que edita.
const PROPERTIES_NOTE: &str = "---
id: alpine
title: Alpine
status: 'active'
# Un comentario dentro del bloque.
tags: [draft]
---

Cuerpo.
";

#[test]
fn set_properties_edits_properties_from_the_command_line() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(root.join("note.md"), PROPERTIES_NOTE).unwrap();

    let written = successful(run(
        root,
        &[
            "set-properties",
            "Alpine",
            "--set",
            "weight=7",
            "--set",
            "draft=true",
            "--set",
            "areas=[\"perfiles\",\"a: b\"]",
            "--remove",
            "tags",
            "--rename",
            "status=period",
        ],
    ));
    assert_eq!(written.trim(), "note.md", "{written}");
    assert_eq!(
        fs::read_to_string(root.join("note.md")).unwrap(),
        "---
id: alpine
title: Alpine
period: 'active'
# Un comentario dentro del bloque.
weight: 7
draft: true
areas:
  - perfiles
  - \"a: b\"
---

Cuerpo.
",
        "sets run first and append, then the removal, then the rename in place; the comment, the body and the value bytes stay"
    );

    // Con --json publica la misma forma que show, igual que el protocolo.
    fs::write(root.join("note.md"), PROPERTIES_NOTE).unwrap();
    let payload: Value = serde_json::from_str(&successful(run(
        root,
        &[
            "--json",
            "set-properties",
            "Alpine",
            "--set",
            "state=done",
        ],
    )))
    .unwrap();
    assert_eq!(payload["path"], "note.md", "{payload}");
    assert_eq!(payload["frontmatter"]["state"], "done");
    assert_eq!(payload["frontmatter"]["status"], "active");
    assert_eq!(payload["title"], "Alpine");
    assert_eq!(payload["warnings"], json!([]));
}

#[test]
fn set_properties_refuses_a_bad_operation_and_leaves_the_file_alone() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(root.join("note.md"), PROPERTIES_NOTE).unwrap();

    let cases: [&[&str]; 5] = [
        // Renombrar sobre una clave que ya existe.
        &["set-properties", "Alpine", "--rename", "status=tags"],
        // Un objeto no es un valor de propiedad.
        &["set-properties", "Alpine", "--set", "meta={\"a\":1}"],
        // La identidad del vault no se toca desde las propiedades.
        &["set-properties", "Alpine", "--remove", "id"],
        &["set-properties", "Alpine", "--rename", "status"],
        &["set-properties", "Alpine", "--set", "novalue"],
    ];
    for args in cases {
        let output = run(root, args);
        assert!(
            !output.status.success(),
            "{args:?} must be refused: {}",
            String::from_utf8_lossy(&output.stdout)
        );
        assert!(
            !String::from_utf8_lossy(&output.stderr).is_empty(),
            "{args:?} must say why"
        );
    }

    assert_eq!(
        fs::read_to_string(root.join("note.md")).unwrap(),
        PROPERTIES_NOTE,
        "no refused request may touch the file"
    );

    // Una nota que no existe también se rechaza.
    let missing = run(root, &["set-properties", "Missing", "--set", "a=x"]);
    assert!(!missing.status.success());
    assert!(String::from_utf8_lossy(&missing.stderr).contains("not found"));
}

fn tree_vault() -> tempfile::TempDir {
    let workspace = tempfile::tempdir().unwrap();
    let root = workspace.path();
    fs::write(
        root.join("kotlin.md"),
        "---\nid: kotlin\ntitle: Kotlin\n---\n\nLenguaje.\n",
    )
    .unwrap();
    fs::create_dir_all(root.join("projects/2024")).unwrap();
    fs::create_dir_all(root.join("projects/empty")).unwrap();
    fs::write(
        root.join("projects/2024/plan.md"),
        "---\ntitle: Plan\n---\n\nCuerpo.\n",
    )
    .unwrap();
    fs::write(root.join("projects/notas.txt"), "No es una nota.\n").unwrap();
    workspace
}

#[test]
fn tree_prints_the_vault_structure_and_matches_the_json_payload() {
    let workspace = tree_vault();
    let root = workspace.path();
    assert_eq!(
        successful(run(root, &["tree"])),
        "note  kotlin.md\
         \nfolder  projects\
         \nfolder  projects/2024\
         \nnote  projects/2024/plan.md\
         \nfolder  projects/empty\
         \nfile  projects/notas.txt\
         \n"
    );

    let payload: serde_json::Value =
        serde_json::from_str(&successful(run(root, &["--json", "tree"]))).unwrap();
    assert_eq!(
        payload["entries"],
        serde_json::json!([
            {"kind": "note", "path": "kotlin.md"},
            {"kind": "folder", "path": "projects"},
            {"kind": "folder", "path": "projects/2024"},
            {"kind": "note", "path": "projects/2024/plan.md"},
            {"kind": "folder", "path": "projects/empty"},
            {"kind": "file", "path": "projects/notas.txt"},
        ])
    );
}

#[test]
fn new_note_creates_parents_and_new_folder_creates_folders_refusing_collisions() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();

    let created = successful(run(root, &["new-note", "projects/ideas/hoy.md"]));
    assert_eq!(created.trim(), "projects/ideas/hoy.md");
    let path = root.join("projects/ideas/hoy.md");
    assert!(path.is_file());
    assert_eq!(fs::read(&path).unwrap().len(), 0, "the note is empty");

    // The same path is refused, and the empty note is untouched.
    let again = run(root, &["new-note", "projects/ideas/hoy.md"]);
    assert!(!again.status.success());
    assert!(
        String::from_utf8_lossy(&again.stderr)
            .contains("already exists"),
        "{}",
        String::from_utf8_lossy(&again.stderr)
    );
    assert_eq!(fs::read(&path).unwrap().len(), 0);

    let folder = successful(run(root, &["new-folder", "projects/archive/2025"]));
    assert_eq!(folder.trim(), "projects/archive/2025");
    assert!(root.join("projects/archive/2025").is_dir());

    let same = run(root, &["new-folder", "projects/archive/2025"]);
    assert!(!same.status.success());
    assert!(String::from_utf8_lossy(&same.stderr).contains("already exists"));

    // A path a note occupies is not a folder.
    let occupied = run(root, &["new-folder", "projects/ideas/hoy.md"]);
    assert!(!occupied.status.success());
    assert_eq!(fs::read(&path).unwrap().len(), 0);
}

#[test]
fn move_moves_notes_and_folders_refusing_collisions_and_keeping_the_rest_intact() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let body = "---\nid: kotlin\ntitle: Kotlin\nstatus: active\n---\n\nLenguaje.\n";
    fs::write(root.join("kotlin.md"), body).unwrap();
    let cortex = "---\ntitle: Cortex\n---\n\nUsa [[Kotlin]].\n";
    fs::write(root.join("cortex.md"), cortex).unwrap();
    fs::create_dir_all(root.join("projects/2024")).unwrap();
    let plan = "---\ntitle: Plan\n---\n\nCuerpo.\n";
    fs::write(root.join("projects/2024/plan.md"), plan).unwrap();

    let note = successful(run(root, &["move", "kotlin.md", "languages/kotlin.md"]));
    assert_eq!(note.trim(), "languages/kotlin.md");
    assert!(!root.join("kotlin.md").exists());
    assert_eq!(fs::read_to_string(root.join("languages/kotlin.md")).unwrap(), body);
    // A note the move did not touch keeps every byte, frontmatter included.
    assert_eq!(fs::read_to_string(root.join("cortex.md")).unwrap(), cortex);

    let folder = successful(run(root, &["move", "projects/2024", "archive"]));
    assert_eq!(folder.trim(), "archive");
    assert_eq!(fs::read_to_string(root.join("archive/plan.md")).unwrap(), plan);
    assert!(!root.join("projects/2024").exists());

    let collision = run(root, &["move", "cortex.md", "languages/kotlin.md"]);
    assert!(!collision.status.success());
    assert!(
        String::from_utf8_lossy(&collision.stderr)
            .contains("already exists"),
        "{}",
        String::from_utf8_lossy(&collision.stderr)
    );
    assert_eq!(fs::read_to_string(root.join("languages/kotlin.md")).unwrap(), body);

    let escape = run(root, &["move", "cortex.md", "../outside.md"]);
    assert!(!escape.status.success());
    assert_eq!(fs::read_to_string(root.join("cortex.md")).unwrap(), cortex);

    let missing = run(root, &["move", "missing.md", "archive/x.md"]);
    assert!(!missing.status.success());

    // The engine sees the vault as it now stands.
    assert_eq!(
        successful(run(root, &["show", "languages/kotlin"])),
        body
    );
}

#[test]
fn move_rewrites_wikilinks_that_resolved_to_the_moved_note_and_reports_the_count() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::create_dir_all(root.join("langs")).unwrap();
    fs::write(
        root.join("langs/kotlin.md"),
        "---\ntitle: Kotlin\n---\n\nLenguaje.\n",
    )
    .unwrap();
    let cortex = "---\ntitle: Cortex\n---\n\nUsa [[langs/kotlin]] y [[langs/kotlin|el lenguaje]].\n";
    fs::write(root.join("cortex.md"), cortex).unwrap();

    let note = successful(run(root, &["move", "langs/kotlin.md", "languages/kotlin.md"]));
    assert_eq!(
        note,
        "languages/kotlin.md\nUpdated 2 links in 1 note.\n",
        "the move reports how many links followed it"
    );
    assert_eq!(
        fs::read_to_string(root.join("cortex.md")).unwrap(),
        "---\ntitle: Cortex\n---\n\nUsa [[languages/kotlin]] y [[languages/kotlin|el lenguaje]].\n"
    );

    // The JSON payload carries the same count and the notes it rewrote.
    fs::create_dir_all(root.join("notes")).unwrap();
    fs::write(
        root.join("notes/spring.md"),
        "---\ntitle: Spring\n---\n\nFramework.\n",
    )
    .unwrap();
    let reader = "---\ntitle: Lector\n---\n\nLee [[notes/spring]].\n";
    fs::write(root.join("reader.md"), reader).unwrap();
    let json = successful(run(root, &["--json", "move", "notes/spring.md", "frameworks/spring.md"]));
    let payload: Value = serde_json::from_str(&json).unwrap();
    assert_eq!(payload["path"], "frameworks/spring.md", "{payload}");
    assert_eq!(payload["previous_path"], "notes/spring.md");
    assert_eq!(payload["links_updated"], 1, "{payload}");
    assert_eq!(payload["updated_paths"], json!(["reader.md"]));
    assert_eq!(
        fs::read_to_string(root.join("reader.md")).unwrap(),
        "---\ntitle: Lector\n---\n\nLee [[frameworks/spring]].\n"
    );
}

#[test]
fn trash_sends_to_the_os_trash_where_one_exists_and_never_deletes() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let body = "---\nid: alpine\ntitle: Alpine\nstatus: active\n---\n\nCuerpo.\n";
    fs::write(root.join("alpine.md"), body).unwrap();

    let output = run(root, &["trash", "alpine.md"]);
    if cfg!(target_os = "macos") {
        let landed = successful(output);
        assert!(!root.join("alpine.md").exists(), "the note left the vault");
        assert!(
            Path::new(landed.trim()).is_file(),
            "the OS trash reports where the file landed: {landed}"
        );
        assert_eq!(
            successful(run(root, &["check"])).trim(),
            "0 notes, 0 relationships."
        );
    } else {
        assert!(!output.status.success());
        let stderr = String::from_utf8_lossy(&output.stderr);
        assert!(stderr.contains("trash"), "{stderr}");
        assert!(stderr.contains("never deletes"), "{stderr}");
        assert_eq!(
            fs::read_to_string(root.join("alpine.md")).unwrap(),
            body,
            "without an OS trash the file stays where it was"
        );
    }
}

#[test]
fn snapshots_and_restore_snapshot_round_trip_through_the_cli() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    let original = "---\ntitle: A\n---\n\nuno\n";
    fs::write(root.join("a.md"), original).unwrap();

    // A body edit takes one snapshot of the content it replaced.
    let saved = run_with_stdin(root, &["set-body", "a.md"], "dos\n");
    successful(saved);
    let listed: Value =
        serde_json::from_str(&successful(run(root, &["snapshots", "a.md", "--json"]))).unwrap();
    assert_eq!(listed["path"], "a.md", "{listed}");
    let snapshots = listed["snapshots"].as_array().unwrap();
    assert_eq!(snapshots.len(), 1, "{listed}");
    assert_eq!(snapshots[0]["op"], "set-body", "{listed}");
    assert_eq!(snapshots[0]["index"], 0, "{listed}");

    // The text output is one line per snapshot, newest first.
    let text = successful(run(root, &["snapshots", "a.md"]));
    assert_eq!(text.lines().count(), 1, "{text}");
    assert!(text.contains("set-body"), "{text}");

    // Restoring rewrites the whole file with the snapshot's bytes.
    let restored = successful(run(root, &["restore-snapshot", "a.md", "0"]));
    assert_eq!(restored.trim(), "a.md");
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), original);

    // The restore itself took a snapshot of what it replaced.
    let listed: Value =
        serde_json::from_str(&successful(run(root, &["snapshots", "a.md", "--json"]))).unwrap();
    assert_eq!(listed["snapshots"].as_array().unwrap().len(), 2, "{listed}");
    assert_eq!(listed["snapshots"][0]["op"], "restore-snapshot", "{listed}");

    // An index without a snapshot fails and the file stays as it is.
    let missing = run(root, &["restore-snapshot", "a.md", "9"]);
    assert!(!missing.status.success());
    let stderr = String::from_utf8_lossy(&missing.stderr);
    assert!(stderr.contains("snapshot"), "{stderr}");
    assert_eq!(fs::read_to_string(root.join("a.md")).unwrap(), original);
}

#[test]
fn the_hidden_snapshots_directory_is_refused_by_the_cli_too() {
    let workspace = tempdir().unwrap();
    let root = workspace.path();
    fs::write(
        root.join("a.md"),
        "---\ntitle: A\n---\n\nuno\n",
    )
    .unwrap();
    successful(run_with_stdin(root, &["set-body", "a.md"], "dos\n"));

    let output = run(root, &["trash", ".onyx/snapshots"]);
    assert!(!output.status.success());
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(stderr.contains("hidden"), "{stderr}");
    // Nothing was touched: the store still holds the snapshot it had.
    let store = root.join(".onyx").join("snapshots").join("a.md");
    assert!(store.is_dir(), "the store survives a refused trash");
    assert_eq!(fs::read_dir(&store).unwrap().count(), 2, "content + manifest");
}
