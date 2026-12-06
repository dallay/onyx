use clap::{Parser, Subcommand, ValueEnum};
use onyx_cli::{
    Edge, Frontmatter, Graph, Note, Relation, Result, Vault, create_note_at, matches_filter,
    normalize, notes_path, set_body,
};
use serde::Serialize;
use serde_json::Value;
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
    #[arg(long = "notes-root", global = true, default_value = ".", value_name = "DIR")]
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

#[derive(Clone, Copy, PartialEq, Eq, ValueEnum)]
enum Direction {
    Incoming,
    Outgoing,
    Both,
}

/// A query whose answer does not depend on how it was asked for.
enum Query {
    Check,
    List {
        kind: Option<String>,
    },
    Search {
        query: String,
        kind: Option<String>,
    },
    Show {
        note: String,
    },
    Graph {
        note: Option<String>,
        direction: Option<Direction>,
        predicate: Option<String>,
        kind: Option<String>,
    },
    Shared {
        left: String,
        right: String,
        predicate: Option<String>,
        kind: Option<String>,
    },
    Backlinks {
        note: String,
    },
}

/// What a query selects from the graph, before it is turned into text or JSON.
enum Selection<'a> {
    Check,
    Notes(Vec<&'a Note>),
    Show(&'a Note),
    Edges(Vec<&'a Edge>),
    Backlinks(Vec<&'a Edge>),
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

    let graph = Graph::load_at(&workspace, &notes_root)?;
    if !json {
        for warning in &graph.warnings {
            eprintln!("Warning: {warning}");
        }
    }

    match command {
        Action::SetBody { note } => {
            let index = graph.resolve(&note)?;
            let relative = graph.notes[index].relative_path.clone();
            let mut body = String::new();
            std::io::stdin().read_to_string(&mut body)?;
            set_body(&notes_path(&workspace, &notes_root).join(&relative), &body)?;
            println!("{relative}");
            return Ok(());
        }
        Action::Edit { note, editor } => {
            return edit(&workspace, &notes_root, &graph, &note, editor);
        }
        Action::New { .. } | Action::Serve => unreachable!(),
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
                direction,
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

/// The single place that decides which part of the graph a query selects.
fn select<'a>(graph: &'a Graph, query: &Query) -> Result<Selection<'a>> {
    Ok(match query {
        Query::Check => Selection::Check,
        Query::List { kind } => Selection::Notes(
            graph
                .notes
                .iter()
                .filter(|note| note.matches("", kind.as_deref()))
                .collect(),
        ),
        Query::Search { query, kind } => {
            let query = normalize(query);
            if query.is_empty() {
                return Err("Enter a nonempty search query".into());
            }
            Selection::Notes(
                graph
                    .notes
                    .iter()
                    .filter(|note| note.matches(&query, kind.as_deref()))
                    .collect(),
            )
        }
        Query::Show { note } => Selection::Show(&graph.notes[graph.resolve(note)?]),
        Query::Graph {
            note,
            direction,
            predicate,
            kind,
        } => {
            let focus = note
                .as_deref()
                .map(|note| graph.resolve(note))
                .transpose()?;
            Selection::Edges(
                graph
                    .edges
                    .iter()
                    .filter(|edge| {
                        matches_filter(&edge.predicate, predicate.as_deref())
                            && in_neighborhood(graph, edge, focus, *direction, kind.as_deref())
                    })
                    .collect(),
            )
        }
        Query::Shared {
            left,
            right,
            predicate,
            kind,
        } => {
            let left = graph.resolve(left)?;
            let right = graph.resolve(right)?;
            Selection::Notes(
                graph
                    .shared_targets(left, right, predicate.as_deref())
                    .into_iter()
                    .map(|target| &graph.notes[target])
                    .filter(|note| matches_filter(&note.kind, kind.as_deref()))
                    .collect(),
            )
        }
        Query::Backlinks { note } => {
            let focus = graph.resolve(note)?;
            Selection::Backlinks(graph.incoming(focus))
        }
    })
}

fn in_neighborhood(
    graph: &Graph,
    edge: &Edge,
    focus: Option<usize>,
    direction: Option<Direction>,
    kind: Option<&str>,
) -> bool {
    let Some(focus) = focus else { return true };
    let incoming = !matches!(direction, Some(Direction::Outgoing))
        && edge.target == focus
        && matches_filter(&graph.notes[edge.source].kind, kind);
    let outgoing = !matches!(direction, Some(Direction::Incoming))
        && edge.source == focus
        && matches_filter(&graph.notes[edge.target].kind, kind);
    incoming || outgoing
}

/// A note as the JSON protocol exposes it. `id` is null when the frontmatter has none.
#[derive(Serialize)]
struct NoteJson<'a> {
    id: Option<&'a str>,
    title: &'a str,
    kind: &'a str,
    path: &'a str,
    tags: &'a [String],
}

impl<'a> NoteJson<'a> {
    fn of(note: &'a Note) -> Self {
        Self {
            id: note
                .metadata
                .id
                .as_deref()
                .map(str::trim)
                .filter(|id| !id.is_empty()),
            title: &note.title,
            kind: &note.kind,
            path: &note.relative_path,
            tags: &note.metadata.tags,
        }
    }
}

#[derive(Serialize)]
struct NotesResponse<'a> {
    notes: Vec<NoteJson<'a>>,
    warnings: &'a [String],
}

#[derive(Serialize)]
struct CheckResponse<'a> {
    notes: usize,
    relationships: usize,
    warnings: &'a [String],
}

#[derive(Serialize)]
struct ShowResponse<'a> {
    #[serde(flatten)]
    note: NoteJson<'a>,
    source: &'a str,
    links: &'a [String],
    warnings: &'a [String],
}

#[derive(Serialize)]
struct EdgeJson<'a> {
    source: NoteJson<'a>,
    predicate: &'a str,
    target: NoteJson<'a>,
}

#[derive(Serialize)]
struct GraphResponse<'a> {
    edges: Vec<EdgeJson<'a>>,
    warnings: &'a [String],
}

#[derive(Serialize)]
struct BacklinkJson<'a> {
    source: NoteJson<'a>,
    predicate: &'a str,
}

#[derive(Serialize)]
struct BacklinksResponse<'a> {
    backlinks: Vec<BacklinkJson<'a>>,
    warnings: &'a [String],
}

/// Every JSON payload the CLI and the serve protocol can publish.
#[derive(Serialize)]
#[serde(untagged)]
enum Payload<'a> {
    Check(CheckResponse<'a>),
    Notes(NotesResponse<'a>),
    Show(ShowResponse<'a>),
    Graph(GraphResponse<'a>),
    Backlinks(BacklinksResponse<'a>),
}

/// Turn a selection into its JSON payload, so both surfaces cannot drift apart.
fn payload<'a>(graph: &'a Graph, selection: Selection<'a>) -> Payload<'a> {
    match selection {
        Selection::Check => Payload::Check(CheckResponse {
            notes: graph.notes.len(),
            relationships: graph.edges.len(),
            warnings: &graph.warnings,
        }),
        Selection::Notes(notes) => Payload::Notes(NotesResponse {
            notes: notes.into_iter().map(NoteJson::of).collect(),
            warnings: &graph.warnings,
        }),
        Selection::Show(note) => Payload::Show(ShowResponse {
            note: NoteJson::of(note),
            source: &note.source,
            links: &note.links,
            warnings: &graph.warnings,
        }),
        Selection::Edges(edges) => Payload::Graph(GraphResponse {
            edges: edges.into_iter().map(|edge| edge_json(graph, edge)).collect(),
            warnings: &graph.warnings,
        }),
        Selection::Backlinks(edges) => Payload::Backlinks(BacklinksResponse {
            backlinks: edges
                .into_iter()
                .map(|edge| BacklinkJson {
                    source: NoteJson::of(&graph.notes[edge.source]),
                    predicate: &edge.predicate,
                })
                .collect(),
            warnings: &graph.warnings,
        }),
    }
}

fn edge_json<'a>(graph: &'a Graph, edge: &'a Edge) -> EdgeJson<'a> {
    EdgeJson {
        source: NoteJson::of(&graph.notes[edge.source]),
        predicate: &edge.predicate,
        target: NoteJson::of(&graph.notes[edge.target]),
    }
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
        Selection::Show(note) => print!("{}", note.source),
        Selection::Edges(edges) | Selection::Backlinks(edges) => print_edges(graph, edges),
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
/// The notes root is validated before the first request, so a wrong root fails the
/// process instead of answering every request with an empty vault.
fn serve(workspace: &Path, notes_root: &Path) -> Result<()> {
    let mut vault = Vault::at(workspace, notes_root);
    vault.refresh()?;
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
        let request = line.trim();
        if request.is_empty() {
            continue;
        }
        let response = respond(&mut vault, request);
        writeln!(output, "{response}")?;
        output.flush()?;
    }
}

fn respond(vault: &mut Vault, line: &str) -> String {
    let request: Value = match serde_json::from_str(line) {
        Ok(request) => request,
        Err(error) => return failure(&Value::Null, &format!("invalid JSON request: {error}")),
    };
    let id = request.get("id").cloned().unwrap_or(Value::Null);
    match answer(vault, &request, &id) {
        Ok(response) => response,
        Err(error) => failure(&id, &error.to_string()),
    }
}

fn answer(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    if request.get("cmd").and_then(Value::as_str) == Some("set-body") {
        return write_body(vault, request, id);
    }
    let query = query_of(request)?;
    vault.refresh()?;
    let selection = select(vault.graph(), &query)?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(payload(vault.graph(), selection)),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// Replace one note body and answer with the note as it now reads, in the same shape
/// `show` produces, so a client needs no follow-up request after a save.
fn write_body(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "set-body", "note")?;
    let body = required(request, "set-body", "body")?;
    let relative = {
        let graph = vault.graph();
        let index = graph.resolve(&note)?;
        graph.notes[index].relative_path.clone()
    };
    set_body(&vault.root().join(&relative), &body)?;
    vault.invalidate(&relative);
    vault.refresh()?;
    let selection = select(vault.graph(), &Query::Show { note })?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(payload(vault.graph(), selection)),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

fn failure(id: &Value, message: &str) -> String {
    let response: ServeResponse<'_> = ServeResponse {
        id,
        ok: false,
        result: None,
        error: Some(message),
    };
    serde_json::to_string(&response).unwrap_or_else(|_| {
        r#"{"id":null,"ok":false,"error":"response serialization failed"}"#.to_owned()
    })
}

#[derive(Serialize)]
struct ServeResponse<'a> {
    id: &'a Value,
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    result: Option<Payload<'a>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<&'a str>,
}

/// Read one request object into the same `Query` the CLI builds.
fn query_of(request: &Value) -> Result<Query> {
    if !request.is_object() {
        return Err("a request must be a JSON object".into());
    }
    let command = text(request, "cmd")?.ok_or("a request needs a string \"cmd\"")?;
    Ok(match command.as_str() {
        "check" => Query::Check,
        "list" => Query::List {
            kind: text(request, "type")?,
        },
        "search" => Query::Search {
            query: required(request, "search", "query")?,
            kind: text(request, "type")?,
        },
        "show" => Query::Show {
            note: required(request, "show", "note")?,
        },
        "graph" => Query::Graph {
            note: text(request, "note")?,
            direction: direction_of(request)?,
            predicate: text(request, "predicate")?,
            kind: text(request, "type")?,
        },
        "shared" => Query::Shared {
            left: required(request, "shared", "left")?,
            right: required(request, "shared", "right")?,
            predicate: text(request, "predicate")?,
            kind: text(request, "type")?,
        },
        "backlinks" => Query::Backlinks {
            note: required(request, "backlinks", "note")?,
        },
        other => return Err(format!("unknown command {other:?}").into()),
    })
}

fn direction_of(request: &Value) -> Result<Option<Direction>> {
    let Some(direction) = text(request, "direction")? else {
        return Ok(None);
    };
    match direction.to_lowercase().as_str() {
        "incoming" => Ok(Some(Direction::Incoming)),
        "outgoing" => Ok(Some(Direction::Outgoing)),
        "both" => Ok(Some(Direction::Both)),
        other => Err(format!("unknown direction {other:?}").into()),
    }
}

/// A missing or `null` parameter is absent; a present non-string is an error.
fn text(request: &Value, name: &str) -> Result<Option<String>> {
    match request.get(name) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(text)) => Ok(Some(text.clone())),
        Some(_) => Err(format!("\"{name}\" must be a string").into()),
    }
}

fn required(request: &Value, command: &str, name: &str) -> Result<String> {
    text(request, name)?.ok_or_else(|| format!("a {command} request needs a string \"{name}\"").into())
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
