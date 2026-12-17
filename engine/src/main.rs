use clap::{Parser, Subcommand, ValueEnum};
use onyx_cli::layout::{DEFAULT_MAX_ITERATIONS, DEFAULT_SEED, DEFAULT_TOLERANCE};
use onyx_cli::{
    Direction as FilterDirection, Edge, Frontmatter, GlobalSearchHit, Graph, LayoutOptions, Note,
    PropertyOp, Query, Relation, Result, Selection, Session, TreeKind, Vault, broken_links_note,
    create_note_at, created_payload, delete_payload, layout_payload, move_payload, notes_path,
    payload, rename_payload, select, snapshots_payload, tree_payload, vault_graph_payload,
};
use serde::Serialize;
use std::io::{BufRead, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode};

#[derive(Parser)]
#[command(version, about = "Explore a Markdown knowledge workspace")]
struct Cli {
    #[arg(short, long, global = true, default_value = ".")]
    workspace: PathBuf,
    /// Directory holding the Markdown notes, relative to the workspace. The workspace
    /// root is the notes root by default; name a subdirectory to narrow indexing to it.
    /// It must already exist and be a directory; only `new` creates it.
    #[arg(
        long = "notes-root",
        global = true,
        default_value = ".",
        value_name = "DIR"
    )]
    notes_root: PathBuf,
    /// Print machine-readable JSON instead of text and keep warnings inside it.
    #[arg(long, global = true)]
    json: bool,
    #[command(subcommand)]
    command: Action,
}

#[derive(Subcommand)]
enum Action {
    /// Create a Markdown note with a persistent ID.
    New {
        title: String,
        #[arg(long = "type", default_value = "Note")]
        kind: String,
        #[arg(long, default_value = "")]
        body: String,
        #[arg(long = "tag")]
        tags: Vec<String>,
        #[arg(long = "relation", value_name = "PREDICATE=TARGET", value_parser = parse_relation)]
        relations: Vec<Relation>,
    },
    /// Print the original Markdown of a note.
    Show { note: String },
    /// Open a note with VISUAL, EDITOR, or vi.
    Edit {
        note: String,
        #[arg(long, value_name = "EXECUTABLE")]
        editor: Option<PathBuf>,
    },
    /// Replace a note body read from stdin, preserving its frontmatter byte for byte.
    SetBody { note: String },
    /// Set, remove and rename frontmatter keys in one write, keeping the body untouched.
    SetProperties {
        note: String,
        /// Keys to set, as `KEY=VALUE`, where VALUE is JSON when it parses as JSON and a
        /// literal string otherwise; lists are arrays of JSON scalars.
        #[arg(long = "set", value_name = "KEY=VALUE")]
        set: Vec<String>,
        /// Keys to remove.
        #[arg(long, value_name = "KEY")]
        remove: Vec<String>,
        /// Keys to rename, as `OLD=NEW`, keeping the value each old key holds.
        #[arg(long, value_name = "OLD=NEW")]
        rename: Vec<String>,
    },
    /// Change a note's title: its file takes the new name and the notes that link here follow.
    Rename { note: String, title: String },
    /// Move a note to <vault>/.trash, keeping the file's bytes; never deletes it permanently.
    Delete { note: String },
    /// Print the vault structure: every folder, Markdown note and attachment,
    /// recursively, sorted by path.
    Tree,
    /// Create an empty Markdown note at a vault-relative path, creating its folders on the way.
    NewNote { path: String },
    /// Create a folder at a vault-relative path, refusing when something is already there.
    NewFolder { path: String },
    /// Move a note or a folder — with its subtree — to a new vault-relative path.
    Move { path: String, new_path: String },
    /// Send a note or folder to the OS trash; on platforms without one it is refused.
    Trash { path: String },
    /// List a note's recovery snapshots: the content every vault write replaced,
    /// newest first.
    Snapshots { note: String },
    /// Restore a snapshot of a note by its index in `snapshots` (0 is the newest),
    /// keeping a snapshot of the content it replaces.
    RestoreSnapshot { note: String, index: usize },
    /// List notes, optionally filtering by type.
    List {
        #[arg(long = "type")]
        kind: Option<String>,
    },
    /// Find a literal query in note titles, paths, or text.
    Search {
        query: String,
        #[arg(long = "type")]
        kind: Option<String>,
    },
    /// List directed relationships, optionally focused on one note.
    Graph {
        note: Option<String>,
        #[arg(long, value_enum, requires = "note")]
        direction: Option<Direction>,
        #[arg(long)]
        predicate: Option<String>,
        #[arg(long = "type", requires = "note")]
        kind: Option<String>,
    },
    /// Print the whole vault as one compact picture: nodes by index, relationships by index.
    GraphAll,
    /// Lay the whole vault out with a deterministic force simulation and print the positions.
    Layout {
        #[arg(long, default_value_t = DEFAULT_SEED)]
        seed: u64,
        /// How many iterations the simulation may run; it stops earlier when it settles.
        #[arg(long, default_value_t = DEFAULT_MAX_ITERATIONS)]
        iterations: usize,
        /// The largest move, as a fraction of the ideal spacing, that still counts as settled.
        #[arg(long, default_value_t = DEFAULT_TOLERANCE)]
        tolerance: f32,
    },
    /// Find outgoing targets shared by two notes.
    Shared {
        left: String,
        right: String,
        #[arg(long)]
        predicate: Option<String>,
        #[arg(long = "type")]
        kind: Option<String>,
    },
    /// List the notes whose relationships point at a note.
    Backlinks { note: String },
    /// Verify that note metadata and relationship targets can be resolved.
    Check,
    /// Answer JSON requests on stdin until it closes, keeping the graph warm.
    Serve,
}

/// The `--direction` filter as the command line spells it.
#[derive(Clone, Copy, PartialEq, Eq, ValueEnum)]
enum Direction {
    Incoming,
    Outgoing,
    Both,
}

impl From<Direction> for FilterDirection {
    fn from(direction: Direction) -> Self {
        match direction {
            Direction::Incoming => FilterDirection::Incoming,
            Direction::Outgoing => FilterDirection::Outgoing,
            Direction::Both => FilterDirection::Both,
        }
    }
}

fn parse_relation(value: &str) -> std::result::Result<Relation, String> {
    if let Some((predicate, target)) = value.split_once('=') {
        let predicate = predicate.trim();
        let target = target.trim();
        if !predicate.is_empty() && !target.is_empty() {
            return Ok(Relation {
                predicate: predicate.to_owned(),
                target: target.to_owned(),
            });
        }
    }
    Err("expected PREDICATE=TARGET, with both parts present".to_owned())
}

fn run(cli: Cli) -> Result<()> {
    let Cli {
        workspace,
        notes_root,
        json,
        command,
    } = cli;
    let workspace = std::path::absolute(workspace)?;
    if let Action::New {
        title,
        kind,
        body,
        tags,
        relations,
    } = command
    {
        let metadata = Frontmatter {
            title: Some(title),
            kind: Some(kind),
            tags,
            relations,
            ..Default::default()
        };
        println!(
            "{}",
            create_note_at(&workspace, &notes_root, metadata, &body)?.display()
        );
        return Ok(());
    }
    if let Action::Serve = command {
        return serve(&workspace, &notes_root);
    }
    match &command {
        Action::Rename { note, title } => {
            return rename_at(&workspace, &notes_root, note, title, json);
        }
        Action::Delete { note } => return delete_at(&workspace, &notes_root, note, json),
        Action::Tree => return tree_at(&workspace, &notes_root, json),
        Action::NewNote { path } => return new_note_at(&workspace, &notes_root, path, json),
        Action::NewFolder { path } => return new_folder_at(&workspace, &notes_root, path, json),
        Action::Move { path, new_path } => {
            return move_at(&workspace, &notes_root, path, new_path, json);
        }
        Action::Trash { path } => return trash_at(&workspace, &notes_root, path, json),
        Action::Snapshots { note } => return snapshots_at(&workspace, &notes_root, note, json),
        Action::RestoreSnapshot { note, index } => {
            return restore_snapshot_at(&workspace, &notes_root, note, *index, json);
        }
        Action::SetProperties {
            note,
            set,
            remove,
            rename,
        } => {
            return set_properties_at(&workspace, &notes_root, note, &set, &remove, &rename, json);
        }
        _ => {}
    }

    let graph = Graph::load_at(&workspace, &notes_root)?;
    if !json {
        for warning in &graph.warnings {
            eprintln!("Warning: {warning}");
        }
    }

    match command {
        Action::SetBody { note } => {
            let mut vault = Vault::at(&workspace, &notes_root);
            vault.refresh()?;
            let index = vault.graph().resolve(note.as_str())?;
            let relative = vault.graph().notes[index].relative_path.clone();
            let mut body = String::new();
            std::io::stdin().read_to_string(&mut body)?;
            vault.write_body(&relative, &body)?;
            println!("{relative}");
            return Ok(());
        }
        Action::Edit { note, editor } => {
            return edit(&workspace, &notes_root, &graph, &note, editor);
        }
        Action::New { .. }
        | Action::Serve
        | Action::Rename { .. }
        | Action::Delete { .. }
        | Action::Tree { .. }
        | Action::NewNote { .. }
        | Action::NewFolder { .. }
        | Action::Move { .. }
        | Action::Trash { .. }
        | Action::Snapshots { .. }
        | Action::RestoreSnapshot { .. }
        | Action::SetProperties { .. } => {
            unreachable!()
        }
        Action::Show { note } => run_query(&graph, Query::Show { note }, json),
        Action::List { kind } => run_query(&graph, Query::List { kind }, json),
        Action::Search { query, kind } => run_query(&graph, Query::Search { query, kind }, json),
        Action::Graph {
            note,
            direction,
            predicate,
            kind,
        } => run_query(
            &graph,
            Query::Graph {
                note,
                direction: direction.map(FilterDirection::from),
                predicate,
                kind,
            },
            json,
        ),
        Action::Shared {
            left,
            right,
            predicate,
            kind,
        } => run_query(
            &graph,
            Query::Shared {
                left,
                right,
                predicate,
                kind,
            },
            json,
        ),
        Action::Backlinks { note } => run_query(&graph, Query::Backlinks { note }, json),
        Action::Check => run_query(&graph, Query::Check, json),
        Action::GraphAll => {
            if json {
                return emit(&vault_graph_payload(&graph));
            }
            println!(
                "{} notes, {} relationships.",
                graph.notes.len(),
                graph.edges.len()
            );
            Ok(())
        }
        Action::Layout {
            seed,
            iterations,
            tolerance,
        } => {
            let options = LayoutOptions {
                seed,
                iterations,
                budget: iterations,
                offset: 0,
                tolerance,
            };
            let answer = layout_payload(&graph, &[], options);
            if json {
                return emit(&answer);
            }
            match &answer {
                onyx_cli::Payload::Layout(response) => println!("{}", response.summary()),
                _ => unreachable!("a layout payload is a layout payload"),
            }
            Ok(())
        }
    }
}

/// Resolve, print, and apply the exit-code rules of one command.
fn run_query(graph: &Graph, query: Query, json: bool) -> Result<()> {
    let selection = select(graph, &query)?;
    if json {
        emit(&payload(graph, selection))?;
    } else {
        print_selection(graph, selection);
    }
    if matches!(query, Query::Check) && !graph.warnings.is_empty() {
        return Err(format!("{} workspace issue(s)", graph.warnings.len()).into());
    }
    Ok(())
}

/// Rename one note and answer with the note as it now reads, where its file went and what followed.
///
/// The command prints the path the note has now, which is the new file name, so a caller reading
/// standard output sees exactly where the note is; `--json` publishes the same payload the protocol
/// does, with `previous_path`, `rewritten`, `rewritten_paths` and `broken_links`.
fn rename_at(
    workspace: &Path,
    notes_root: &Path,
    note: &str,
    title: &str,
    json: bool,
) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let renamed = vault.rename(note, title)?;
    // Found by its path rather than by its title: the title just changed.
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == renamed.relative_path)
        .ok_or_else(|| {
            format!(
                "the renamed note {} is missing from the vault",
                renamed.relative_path
            )
        })?;
    if json {
        return emit(&rename_payload(
            vault.graph(),
            &vault.graph().notes[index],
            &renamed,
        ));
    }
    println!("{}", renamed.relative_path);
    if renamed.broken_links > 0 {
        eprintln!("Warning: {}", broken_links_note(renamed.broken_links));
    }
    Ok(())
}

/// Move one note to the vault's trash and print where it landed, relative to the vault.
fn delete_at(workspace: &Path, notes_root: &Path, note: &str, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let trashed = vault.delete(note)?;
    if json {
        return emit(&delete_payload(vault.graph(), &trashed));
    }
    println!("{}", trashed.trashed);
    Ok(())
}

/// Print the vault structure, one line per folder and note, in the sorted order the JSON publishes.
fn tree_at(workspace: &Path, notes_root: &Path, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let listing = vault.tree()?;
    if json {
        return emit(&tree_payload(&listing, vault.graph().warnings.as_slice()));
    }
    for warning in vault.graph().warnings.clone() {
        eprintln!("Warning: {warning}");
    }
    for entry in &listing.entries {
        let kind = match entry.kind {
            TreeKind::Folder => "folder",
            TreeKind::Note => "note",
            TreeKind::File => "file",
        };
        println!("{kind}  {}", entry.path);
    }
    Ok(())
}

/// Create an empty note at a vault-relative path and print the path the note has now.
fn new_note_at(workspace: &Path, notes_root: &Path, path: &str, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let created = vault.new_note(path)?;
    if json {
        let index = vault
            .graph()
            .notes
            .iter()
            .position(|note| note.relative_path == created.path)
            .ok_or_else(|| format!("the new note {} is missing from the vault", created.path))?;
        let note = &vault.graph().notes[index];
        return emit(&payload(vault.graph(), Selection::Show(note)));
    }
    println!("{}", created.path);
    Ok(())
}

/// Create a folder at a vault-relative path and print the path the folder has now.
fn new_folder_at(workspace: &Path, notes_root: &Path, path: &str, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let created = vault.new_folder(path)?;
    if json {
        return emit(&created_payload(
            &created,
            vault.graph().warnings.as_slice(),
        ));
    }
    println!("{}", created.path);
    Ok(())
}

/// Move a note or a folder and print the path it has now, with the count of references
/// that were rewritten so they still resolve to what moved.
fn move_at(
    workspace: &Path,
    notes_root: &Path,
    path: &str,
    new_path: &str,
    json: bool,
) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let moved = vault.move_path(path, new_path)?;
    if json {
        return emit(&move_payload(&moved, vault.graph().warnings.as_slice()));
    }
    println!("{}", moved.path);
    if moved.links_updated > 0 {
        let notes = moved.updated_paths.len();
        println!(
            "Updated {} link{} in {} note{}.",
            moved.links_updated,
            if moved.links_updated == 1 { "" } else { "s" },
            notes,
            if notes == 1 { "" } else { "s" },
        );
    }
    Ok(())
}

/// Send a note or folder to the OS trash and print where it landed, absolute, because it
/// left the vault.
fn trash_at(workspace: &Path, notes_root: &Path, path: &str, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let trashed = vault.trash_path(path)?;
    if json {
        return emit(&delete_payload(vault.graph(), &trashed));
    }
    println!("{}", trashed.trashed);
    Ok(())
}

/// List a note's recovery snapshots, newest first, one line per snapshot.
fn snapshots_at(workspace: &Path, notes_root: &Path, note: &str, json: bool) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let listing = vault.snapshots(note)?;
    if json {
        return emit(&snapshots_payload(
            &listing,
            vault.graph().warnings.as_slice(),
        ));
    }
    if listing.snapshots.is_empty() {
        println!("No snapshots.");
        return Ok(());
    }
    for snapshot in &listing.snapshots {
        println!(
            "{}  {}  {}",
            snapshot.index, snapshot.timestamp, snapshot.op
        );
    }
    Ok(())
}

/// Restore one snapshot of a note and print the path the note has now; with `--json`
/// the payload is the note in the same shape `show` produces.
fn restore_snapshot_at(
    workspace: &Path,
    notes_root: &Path,
    note: &str,
    index: usize,
    json: bool,
) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    let restored = vault.restore_snapshot(note, index)?;
    if json {
        let position = vault
            .graph()
            .notes
            .iter()
            .position(|note| note.relative_path == restored.path)
            .ok_or_else(|| format!("the note {} is missing from the vault", restored.path))?;
        return emit(&payload(
            vault.graph(),
            Selection::Show(&vault.graph().notes[position]),
        ));
    }
    println!("{}", restored.path);
    Ok(())
}

/// Set, remove and rename several frontmatter keys of a note in one atomic write, and print
/// the path the note has now.
///
/// With `--json` the payload is the same one the protocol publishes: the note in the same shape
/// `show` produces, with the complete frontmatter it now holds.
fn set_properties_at(
    workspace: &Path,
    notes_root: &Path,
    note: &str,
    set: &[String],
    remove: &[String],
    rename: &[String],
    json: bool,
) -> Result<()> {
    let ops = cli_property_ops(set, remove, rename)?;
    let mut vault = Vault::at(workspace, notes_root);
    vault.refresh()?;
    let relative = {
        let graph = vault.graph();
        let index = graph.resolve(note)?;
        graph.notes[index].relative_path.clone()
    };
    vault.write_properties(&relative, &ops)?;
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the note {relative} is missing from the vault"))?;
    if json {
        return emit(&payload(
            vault.graph(),
            Selection::Show(&vault.graph().notes[index]),
        ));
    }
    println!("{relative}");
    Ok(())
}

/// The operations the command line asks for, in the order they are applied: the sets first,
/// then the removals, then the renames.
fn cli_property_ops(
    set: &[String],
    remove: &[String],
    rename: &[String],
) -> Result<Vec<PropertyOp>> {
    let mut ops = Vec::new();
    for spec in set {
        let Some((key, value)) = spec.split_once('=') else {
            return Err(format!("expected KEY=VALUE for --set, got {spec:?}").into());
        };
        ops.push(PropertyOp::Set {
            key: key.to_owned(),
            value: cli_property_value(value),
        });
    }
    for key in remove {
        ops.push(PropertyOp::Remove { key: key.clone() });
    }
    for spec in rename {
        let Some((from, to)) = spec.split_once('=') else {
            return Err(format!("expected OLD=NEW for --rename, got {spec:?}").into());
        };
        ops.push(PropertyOp::Rename {
            from: from.to_owned(),
            to: to.to_owned(),
        });
    }
    Ok(ops)
}

/// The value a `--set` carries: JSON when the text parses as one JSON value, a literal string
/// otherwise. Nothing is guessed beyond that rule, so `7` is a number, `true` a boolean, a JSON
/// array a list — and a value that would be read back as something else can always be written
/// quoted, as `code="7"`.
fn cli_property_value(text: &str) -> serde_json::Value {
    serde_json::from_str(text).unwrap_or_else(|_| serde_json::Value::String(text.to_owned()))
}

fn edit(
    workspace: &Path,
    notes_root: &Path,
    graph: &Graph,
    note: &str,
    editor: Option<PathBuf>,
) -> Result<()> {
    let note = &graph.notes[graph.resolve(note)?];
    let editor = editor
        .or_else(|| std::env::var_os("VISUAL").map(PathBuf::from))
        .or_else(|| std::env::var_os("EDITOR").map(PathBuf::from))
        .unwrap_or_else(|| PathBuf::from("vi"));
    let status = Command::new(&editor)
        .arg(notes_path(workspace, notes_root).join(&note.relative_path))
        .status()
        .map_err(|error| format!("Could not start {}: {error}", editor.display()))?;
    if !status.success() {
        return Err(format!("{} exited with {status}", editor.display()).into());
    }
    Ok(())
}

fn emit<T: Serialize>(value: &T) -> Result<()> {
    println!("{}", serde_json::to_string(value)?);
    Ok(())
}

fn print_selection(graph: &Graph, selection: Selection) {
    match selection {
        Selection::Check => println!(
            "{} notes, {} relationships.",
            graph.notes.len(),
            graph.edges.len()
        ),
        Selection::Notes(notes) => print_notes(notes),
        Selection::GlobalSearch(results) => print_global_search(results),
        Selection::Show(note) => print!("{}", note.source),
        Selection::Edges(edges) | Selection::Backlinks(edges) => print_edges(graph, edges),
        Selection::LocalGraph { nodes, edges } => {
            for (index, hop, weight) in nodes {
                println!("{} [hop {hop}, weight {weight}]", graph.notes[index].title);
            }
            print_edges(graph, edges);
        }
    }
}

fn print_global_search(results: Vec<GlobalSearchHit>) {
    if results.is_empty() {
        println!("No matching files.");
    }
    for result in results {
        println!("{}  {}", result.title, result.path);
        for snippet in result.snippets {
            println!("  {}: {}", snippet.line, snippet.text);
        }
    }
}

fn print_edges(graph: &Graph, edges: Vec<&Edge>) {
    if edges.is_empty() {
        println!("No matching relationships.");
    }
    for edge in edges {
        let source = &graph.notes[edge.source];
        let target = &graph.notes[edge.target];
        println!(
            "{} [{}] -{}-> {} [{}]",
            source.title, source.kind, edge.predicate, target.title, target.kind
        );
    }
}

fn print_notes<'a>(notes: impl IntoIterator<Item = &'a Note>) {
    let mut notes = notes.into_iter().peekable();
    if notes.peek().is_none() {
        println!("No matching notes.");
    }
    for note in notes {
        println!("{} [{}]  {}", note.title, note.kind, note.relative_path);
    }
}

/// One response line for one request line. Diagnostics never reach stdout.
///
/// The session validates the notes root before the first request, so a wrong root fails
/// the process instead of answering every request with an empty vault.
fn serve(workspace: &Path, notes_root: &Path) -> Result<()> {
    let mut session = Session::open(workspace, notes_root)?;
    let stdin = std::io::stdin();
    let mut input = stdin.lock();
    let stdout = std::io::stdout();
    let mut output = stdout.lock();
    let mut line = String::new();
    loop {
        line.clear();
        if input.read_line(&mut line)? == 0 {
            return Ok(());
        }
        if line.trim().is_empty() {
            continue;
        }
        let response = session.exchange(&line);
        writeln!(output, "{response}")?;
        output.flush()?;
    }
}

fn main() -> ExitCode {
    match run(Cli::parse()) {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("Error: {error}");
            ExitCode::FAILURE
        }
    }
}
