mod ffi;

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fs;
use std::io::Write;
use std::path::{Component, Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tempfile::NamedTempFile;
use uuid::Uuid;
use walkdir::WalkDir;

pub type Result<T> = std::result::Result<T, Box<dyn Error>>;

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
pub struct Relation {
    pub predicate: String,
    pub target: String,
}

#[derive(Clone, Default, Deserialize, Serialize)]
pub struct Frontmatter {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    #[serde(default, rename = "type", skip_serializing_if = "Option::is_none")]
    pub kind: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tags: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub relations: Vec<Relation>,
}

#[derive(Clone)]
pub struct Note {
    pub metadata: Frontmatter,
    /// Every frontmatter key as the note wrote it, keyed by its original name and ordered
    /// by key. `metadata` reads the same block into the fields the engine models; a key it
    /// does not model is kept here, with the shape its YAML value has. Empty, never null,
    /// for a note without frontmatter.
    pub frontmatter: BTreeMap<String, Value>,
    pub relative_path: String,
    pub title: String,
    pub kind: String,
    pub source: String,
    /// Wikilink targets written in the body, in document order.
    pub links: Vec<String>,
}

impl Note {
    fn parse(relative_path: String, source: String) -> Result<Self> {
        let split = split_frontmatter(&source)?;
        let (metadata, frontmatter, links) = match &split {
            Some(split) => {
                let yaml = source[split.yaml.0..split.yaml.1].replace("\r\n", "\n");
                // The typed parse is the one the graph already reads: it keeps the modelled
                // fields exactly as they were, including the values it coerces to a string.
                let metadata =
                    serde_saphyr::from_str::<Option<Frontmatter>>(&yaml)?.unwrap_or_default();
                // A second parse of the same block collects every key in the shape the file
                // wrote it. The two parses agree on what is valid YAML, so a note the engine
                // accepts today is never rejected here, and only a changed file pays for it.
                let frontmatter = serde_saphyr::from_str::<Option<BTreeMap<String, Value>>>(&yaml)?
                    .unwrap_or_default();
                (metadata, frontmatter, body_links(&source[split.body..]))
            }
            None => (Frontmatter::default(), BTreeMap::new(), body_links(&source)),
        };
        let stem = Path::new(&relative_path)
            .file_stem()
            .unwrap()
            .to_string_lossy();
        let title = nonempty(metadata.title.as_deref())
            .unwrap_or(&stem)
            .to_owned();
        let kind = nonempty(metadata.kind.as_deref())
            .unwrap_or("Note")
            .to_owned();
        Ok(Self {
            metadata,
            frontmatter,
            relative_path,
            title,
            kind,
            source,
            links,
        })
    }

    pub fn matches(&self, query: &str, kind: Option<&str>) -> bool {
        matches_filter(&self.kind, kind)
            && (normalize(&self.title).contains(query)
                || normalize(&self.relative_path).contains(query)
                || normalize(&self.source).contains(query))
    }
}

#[derive(Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct Edge {
    pub source: usize,
    pub predicate: String,
    pub target: usize,
}

#[derive(Default)]
pub struct Graph {
    pub notes: Vec<Note>,
    pub edges: BTreeSet<Edge>,
    pub warnings: Vec<String>,
    ids: BTreeMap<String, BTreeSet<usize>>,
    references: BTreeMap<String, BTreeSet<usize>>,
}

impl Graph {
    /// Read every note under `workspace` and build the graph from scratch.
    pub fn load(workspace: &Path) -> Result<Self> {
        Self::load_at(workspace, Path::new("."))
    }

    /// Read every note under the `notes_root` subdirectory of `workspace`. Pass `.`
    /// for the default, where the workspace root is the notes root.
    pub fn load_at(workspace: &Path, notes_root: &Path) -> Result<Self> {
        let mut vault = Vault::at(workspace, notes_root);
        vault.refresh()?;
        Ok(vault.graph)
    }

    fn build(notes: Vec<Note>, warnings: Vec<String>) -> Self {
        let mut graph = Self {
            notes,
            edges: BTreeSet::new(),
            warnings,
            ids: BTreeMap::new(),
            references: BTreeMap::new(),
        };
        graph.index();
        graph
    }

    fn index(&mut self) {
        for (index, note) in self.notes.iter().enumerate() {
            if let Some(id) = nonempty(note.metadata.id.as_deref()) {
                self.ids.entry(normalize(id)).or_default().insert(index);
            }
            let path = Path::new(&note.relative_path);
            let stem = path.file_stem().unwrap().to_string_lossy();
            let without_extension = path.with_extension("");
            for key in [
                &note.title,
                stem.as_ref(),
                without_extension.to_str().unwrap(),
            ] {
                self.references
                    .entry(normalize(key))
                    .or_default()
                    .insert(index);
            }
            self.references
                .entry(normalize(&note.relative_path))
                .or_default()
                .insert(index);
        }
        for (id, matches) in &self.ids {
            if matches.len() > 1 {
                self.warnings
                    .push(format!("Duplicate ID {id:?}: {}", self.paths(matches)));
            }
        }
        for (source, note) in self.notes.iter().enumerate() {
            for relation in &note.metadata.relations {
                let predicate = relation.predicate.trim();
                if predicate.is_empty() {
                    self.warnings
                        .push(format!("{}: empty predicate", note.relative_path));
                    continue;
                }
                match self.resolve(&relation.target) {
                    Ok(target) => {
                        self.edges.insert(Edge {
                            source,
                            predicate: predicate.to_uppercase(),
                            target,
                        });
                    }
                    Err(error) => self
                        .warnings
                        .push(format!("{}: {error}", note.relative_path)),
                }
            }
        }
        for (source, note) in self.notes.iter().enumerate() {
            for name in &note.links {
                match self.resolve_body_link(name) {
                    Ok(target) => {
                        self.edges.insert(Edge {
                            source,
                            predicate: "LINKS".to_owned(),
                            target,
                        });
                    }
                    Err(error) => self
                        .warnings
                        .push(format!("{}: {error}", note.relative_path)),
                }
            }
        }
    }

    pub fn resolve(&self, reference: &str) -> Result<usize> {
        let reference = reference.trim();
        let wiki_target = reference
            .strip_prefix("[[")
            .and_then(|name| name.strip_suffix("]]"));
        let target = wiki_target
            .map(|name| name.split('|').next().unwrap())
            .unwrap_or(reference);
        let key = normalize(target);
        // Wikilinks refer to note names or paths. Bare references may use explicit IDs.
        let matches = if wiki_target.is_some() {
            self.references.get(&key)
        } else {
            self.ids.get(&key).or_else(|| self.references.get(&key))
        };
        match matches {
            Some(matches) if matches.len() == 1 => Ok(*matches.first().unwrap()),
            Some(matches) => {
                Err(format!("Ambiguous note {reference:?}: {}", self.paths(matches)).into())
            }
            None => Err(format!("Note not found: {reference:?}").into()),
        }
    }

    fn resolve_body_link(&self, name: &str) -> Result<usize> {
        match self.references.get(&normalize(name)) {
            Some(matches) if matches.len() == 1 => Ok(*matches.first().unwrap()),
            Some(matches) => {
                Err(format!("Ambiguous note {name:?}: {}", self.paths(matches)).into())
            }
            None => Err(format!("Note not found: {name:?}").into()),
        }
    }

    /// Notes that link to `target`, in sorted edge order.
    pub fn incoming(&self, target: usize) -> Vec<&Edge> {
        self.edges
            .iter()
            .filter(|edge| edge.target == target)
            .collect()
    }

    fn paths(&self, matches: &BTreeSet<usize>) -> String {
        matches
            .iter()
            .map(|&index| self.notes[index].relative_path.as_str())
            .collect::<Vec<_>>()
            .join(", ")
    }

    pub fn shared_targets(
        &self,
        left: usize,
        right: usize,
        predicate: Option<&str>,
    ) -> BTreeSet<usize> {
        let targets = |source| {
            self.edges
                .iter()
                .filter(|edge| edge.source == source && matches_filter(&edge.predicate, predicate))
                .map(|edge| edge.target)
                .collect::<BTreeSet<_>>()
        };
        let left_targets = targets(left);
        let right_targets = targets(right);
        left_targets.intersection(&right_targets).copied().collect()
    }
}

/// A parsed note file, kept with the stat stamp it was read at.
struct CachedNote {
    modified: Option<SystemTime>,
    len: u64,
    /// `Err` holds the parse error message, reported as a warning on every rebuild.
    parsed: std::result::Result<Note, String>,
}

/// A warm graph that revalidates the notes root by stat instead of re-parsing it.
///
/// `refresh` re-reads only new or changed files and rebuilds the derived indices
/// only when the set of notes actually changed. A file whose modification time and
/// length are unchanged is served from the cache, so an edit that preserves both is
/// not seen until the file changes again (documented in `README.md`).
pub struct Vault {
    root: PathBuf,
    /// The workspace and the notes root exactly as the session was opened with them, kept so a
    /// write can hand them back to [`create_note_at`] instead of reconstructing one from `root`.
    workspace: PathBuf,
    notes_root: PathBuf,
    cache: BTreeMap<String, CachedNote>,
    graph: Graph,
    /// Warnings produced before indexing, kept to detect a change without reindexing.
    warnings: Vec<String>,
    initialized: bool,
    /// Set by a write that changed the note set, so the next `refresh` rebuilds even when the
    /// stat stamps it walks look unchanged. A deleted note leaves no stamp to compare.
    dirty: bool,
}

impl Vault {
    pub fn new(workspace: &Path) -> Self {
        Self::at(workspace, Path::new("."))
    }

    pub fn at(workspace: &Path, notes_root: &Path) -> Self {
        Self {
            root: notes_path(workspace, notes_root),
            workspace: workspace.to_path_buf(),
            notes_root: notes_root.to_path_buf(),
            cache: BTreeMap::new(),
            graph: Graph::default(),
            warnings: Vec::new(),
            initialized: false,
            dirty: false,
        }
    }

    pub fn graph(&self) -> &Graph {
        &self.graph
    }

    /// The resolved notes root this vault reads from.
    pub fn root(&self) -> &Path {
        &self.root
    }

    /// The workspace this vault was opened over, as the session received it.
    pub fn workspace(&self) -> &Path {
        &self.workspace
    }

    /// The notes root relative to the workspace, as the session received it.
    pub fn notes_root(&self) -> &Path {
        &self.notes_root
    }

    /// Drop one note from the cache so the next `refresh` re-reads it even when its
    /// modification time and length look unchanged. Used after a write, so a save can
    /// never answer a later request with the content it just replaced.
    pub fn invalidate(&mut self, relative_path: &str) {
        self.cache.remove(relative_path);
        self.dirty = true;
    }

    /// Stat the notes root, re-read what changed, and rebuild the graph only if anything did.
    ///
    /// The notes root must exist and be a directory: a missing or non-directory root is an
    /// error that names its resolved path, never an empty vault. An existing directory that
    /// holds no Markdown is a valid, empty vault.
    pub fn refresh(&mut self) -> Result<()> {
        let root = self.root.clone();
        let mut order: Vec<String> = Vec::new();
        let mut warnings: Vec<String> = Vec::new();
        // A write the vault itself made moves the graph on even when the walk finds nothing new:
        // a note that was moved away leaves no changed stamp behind.
        let mut changed = !self.initialized || std::mem::take(&mut self.dirty);
        match root.symlink_metadata() {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Err(format!("Notes root does not exist: {}", root.display()).into());
            }
            Err(error) => return Err(error.into()),
            Ok(metadata) if metadata.is_dir() => {
                let entries = WalkDir::new(&root)
                    .sort_by_file_name()
                    .into_iter()
                    .filter_entry(|entry| {
                        entry.depth() == 0
                            || !entry.file_name().to_string_lossy().starts_with('.')
                    });
                for entry in entries {
                    let entry = entry?;
                    let path = entry.path();
                    let extension = path.extension().and_then(|value| value.to_str());
                    if !entry.file_type().is_file()
                        || !extension.is_some_and(|ext| ext.eq_ignore_ascii_case("md"))
                    {
                        continue;
                    }

                    let relative = path
                        .strip_prefix(&root)?
                        .components()
                        .map(|part| part.as_os_str().to_str())
                        .collect::<Option<Vec<_>>>();
                    let Some(relative) = relative else {
                        warnings.push(format!("{}: note path is not UTF-8", path.display()));
                        continue;
                    };
                    let relative = relative.join("/");

                    let metadata = entry.metadata().ok();
                    let modified = metadata
                        .as_ref()
                        .and_then(|metadata| metadata.modified().ok());
                    let len = metadata.as_ref().map_or(0, |metadata| metadata.len());
                    let cached = modified.is_some()
                        && self.cache.get(&relative).is_some_and(|cached| {
                            cached.modified == modified && cached.len == len
                        });
                    if !cached {
                        let parsed = fs::read_to_string(path)
                            .map_err(|error| error.to_string())
                            .and_then(|source| {
                                Note::parse(relative.clone(), source)
                                    .map_err(|error| error.to_string())
                            });
                        self.cache.insert(
                            relative.clone(),
                            CachedNote {
                                modified,
                                len,
                                parsed,
                            },
                        );
                        changed = true;
                    }
                    if let Err(message) = &self.cache[&relative].parsed {
                        warnings.push(format!("{relative}: {message}"));
                    }
                    order.push(relative);
                }
            }
            Ok(_) => {
                return Err(format!("Notes root is not a directory: {}", root.display()).into());
            }
        }

        // Every path in `order` is a cache key, so equal lengths mean equal key sets.
        if self.cache.len() > order.len() {
            let live: BTreeSet<&str> = order.iter().map(String::as_str).collect();
            self.cache.retain(|relative, _| live.contains(relative.as_str()));
            changed = true;
        }
        self.initialized = true;
        if !changed && warnings == self.warnings {
            return Ok(());
        }

        let mut notes = Vec::with_capacity(order.len());
        for relative in &order {
            if let Ok(note) = &self.cache[relative].parsed {
                notes.push(note.clone());
            }
        }
        self.warnings = warnings.clone();
        self.graph = Graph::build(notes, warnings);
        Ok(())
    }

    /// Change the `title` of one note and nothing else, and report the links that stopped working.
    ///
    /// The file keeps its name, its id and every other byte: only the `title` entry of the block is
    /// replaced (see [`set_title`]), so the keys the engine does not model survive the write. The
    /// notes that link to the old title are **not** rewritten — that is a larger feature with its
    /// own risks — so the answer counts the notes whose link resolved before this rename and does
    /// not now, which is what the window needs to say plainly that some links broke.
    pub fn rename(&mut self, reference: &str, title: &str) -> Result<Renamed> {
        let title = title.trim();
        if title.is_empty() {
            return Err("A note needs a title".into());
        }
        self.refresh()?;
        let (relative_path, resolved_before) = {
            let graph = self.graph();
            let index = graph.resolve(reference)?;
            // Every (note, link) pair that resolves now, so the count afterwards is the links this
            // rename broke rather than the ones the vault already had broken.
            let resolved_before = graph
                .notes
                .iter()
                .flat_map(|note| {
                    note.links
                        .iter()
                        .filter(|link| graph.resolve_body_link(link).is_ok())
                        .map(|link| (note.relative_path.clone(), link.clone()))
                })
                .collect::<BTreeSet<_>>();
            (graph.notes[index].relative_path.clone(), resolved_before)
        };

        set_title(&self.root.join(&relative_path), title)?;
        self.invalidate(&relative_path);
        self.refresh()?;

        let broken_links = {
            let graph = self.graph();
            graph
                .notes
                .iter()
                .filter(|note| {
                    note.links.iter().any(|link| {
                        resolved_before.contains(&(note.relative_path.clone(), link.clone()))
                            && graph.resolve_body_link(link).is_err()
                    })
                })
                .count()
        };
        Ok(Renamed {
            relative_path,
            broken_links,
        })
    }

    /// Move one note into `<vault>/.trash`, keeping its bytes and its relative folder.
    ///
    /// A delete never removes a note: the file is moved, with its contents untouched, to a path the
    /// indexer does not read, so the tree, the graph and the search stop seeing it at once. The
    /// trashed name starts with a timestamp and keeps the note's own relative path, so the same
    /// file name in two folders cannot collide. If the move cannot be made the original stays
    /// exactly where it was and the error explains why.
    pub fn delete(&mut self, reference: &str) -> Result<Trashed> {
        self.refresh()?;
        let path = {
            let graph = self.graph();
            let index = graph.resolve(reference)?;
            graph.notes[index].relative_path.clone()
        };
        let trashed = trash(self.workspace(), self.notes_root(), &path)?;
        self.invalidate(&path);
        self.refresh()?;
        Ok(Trashed {
            path,
            trashed: trashed.trashed,
        })
    }
}

/// What a [`Vault::rename`] changed, and what it left behind.
pub struct Renamed {
    /// The path the note keeps: a rename never touches the file name.
    pub relative_path: String,
    /// Notes that had a link resolve before the rename and do not now, each counted once.
    pub broken_links: usize,
}

/// What [`Vault::delete`] moved, and where it landed.
pub struct Trashed {
    /// The path the note had, relative to the notes root.
    pub path: String,
    /// Where the note now sits, relative to the vault, with `/` as the separator.
    pub trashed: String,
}

/// The one directory deletions write to: `<vault>/.trash`, which the indexer skips because it is a
/// dot-directory.
pub const TRASH_DIRECTORY: &str = ".trash";

/// Move the note at [relative] inside the vault's [root] to `<vault>/.trash/<stamp>-<relative>`.
///
/// The vault is the directory the session was opened over, not the notes root: a vault that keeps
/// its notes in a subdirectory still gets one trash, beside that subdirectory. A notes root that
/// is itself outside the vault is refused, because trashing one of its notes would move a file
/// into a vault it never came from.
fn trash(workspace: &Path, root: &Path, relative: &str) -> Result<Trashed> {
    let vault = resolved_path(workspace)?;
    let root = resolved_path(&notes_path(workspace, root))?;
    if !root.starts_with(&vault) {
        return Err(format!(
            "Cannot move {relative:?} to the trash: the notes root {} is outside the vault {}",
            root.display(),
            vault.display()
        )
        .into());
    }
    let source = note_below(&root, relative)?;
    let metadata = fs::symlink_metadata(&source)
        .map_err(|error| format!("Cannot move {relative:?} to the trash: {error}"))?;
    if !metadata.is_file() {
        return Err(format!("Cannot move {relative:?} to the trash: it is not a file").into());
    }

    // A timestamp keeps two deletions of the same path apart; the note's own relative path keeps
    // two notes that share a file name apart. The first free name wins, without ever replacing one.
    let stamp = trash_stamp(SystemTime::now());
    let mut attempt = 0;
    let (destination, trashed) = loop {
        let name = if attempt == 0 {
            stamp.clone()
        } else {
            format!("{stamp}-{attempt}")
        };
        let trashed = format!("{TRASH_DIRECTORY}/{name}-{relative}");
        let destination = vault.join(&trashed);
        if !destination.exists() {
            break (destination, trashed);
        }
        attempt += 1;
    };
    if let Some(parent) = destination.parent() {
        fs::create_dir_all(parent)
            .map_err(|error| format!("Cannot move {relative:?} to the trash: {error}"))?;
    }
    // A rename, never a copy: the bytes are not rewritten, and a failed move leaves them where
    // they were instead of half-way through a copy.
    fs::rename(&source, &destination)
        .map_err(|error| format!("Cannot move {relative:?} to the trash: {error}"))?;
    Ok(Trashed {
        path: relative.to_owned(),
        trashed,
    })
}

/// The absolute path [relative] names inside [root], or an error when it does not stay inside it.
///
/// The graph only produces a note path by walking the root, so this refuses a path that climbs out,
/// is absolute, or is the root itself — never a note the engine indexed.
fn note_below(root: &Path, relative: &str) -> Result<PathBuf> {
    let root = resolved_path(root)?;
    let candidate = resolved_path(&root.join(relative))?;
    if candidate == root || !candidate.starts_with(&root) {
        return Err(format!("{relative:?} is not a path inside the notes root").into());
    }
    Ok(candidate)
}

/// [path] made absolute against the current directory, with `.` and `..` collapsed lexically.
///
/// Symlinks are deliberately not resolved: this compares two paths the engine already holds, not a
/// path against what the filesystem will do with it.
fn resolved_path(path: &Path) -> Result<PathBuf> {
    let mut resolved = PathBuf::new();
    for component in std::path::absolute(path)?.components() {
        match component {
            Component::CurDir => {}
            Component::ParentDir => {
                resolved.pop();
            }
            other => resolved.push(other.as_os_str()),
        }
    }
    Ok(resolved)
}

/// A UTC, filesystem-safe stamp for a trashed note: `YYYY-MM-DDTHHMMSS`.
fn trash_stamp(at: SystemTime) -> String {
    let seconds = at
        .duration_since(UNIX_EPOCH)
        .map(|elapsed| elapsed.as_secs())
        .unwrap_or(0);
    let (year, month, day) = civil_date((seconds / 86_400) as i64);
    let remaining = seconds % 86_400;
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}{:02}{:02}",
        remaining / 3_600,
        remaining % 3_600 / 60,
        remaining % 60
    )
}

/// The civil date of [days] days since 1970-01-01, as `(year, month, day)`.
///
/// Howard Hinnant's `civil_from_days`, with the epoch shifted to 1970: no dependency, no month
/// table, and right for every date a file can carry.
fn civil_date(days: i64) -> (i64, u32, u32) {
    let shifted = days + 719_468;
    let era = shifted.div_euclid(146_097);
    let day_of_era = shifted.rem_euclid(146_097);
    let year_of_era =
        (day_of_era - day_of_era / 1_460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_position = (5 * day_of_year + 2) / 153;
    let day = day_of_year - (153 * month_position + 2) / 5 + 1;
    let month = if month_position < 10 {
        month_position + 3
    } else {
        month_position - 9
    };
    (
        if month <= 2 { year + 1 } else { year },
        month as u32,
        day as u32,
    )
}

/// The directory that holds the notes: `workspace` itself for `.`, otherwise the
/// subdirectory `notes_root` names inside it. Normalizing `.` here keeps a lone `./`
/// out of every reported path.
pub fn notes_path(workspace: &Path, notes_root: &Path) -> PathBuf {
    if notes_root == Path::new(".") {
        workspace.to_path_buf()
    } else {
        workspace.join(notes_root)
    }
}

pub fn create_note(workspace: &Path, metadata: Frontmatter, body: &str) -> Result<PathBuf> {
    create_note_at(workspace, Path::new("."), metadata, body)
}

pub fn create_note_at(
    workspace: &Path,
    notes_root: &Path,
    mut metadata: Frontmatter,
    body: &str,
) -> Result<PathBuf> {
    if nonempty(metadata.title.as_deref()).is_none() {
        return Err("A note needs a title".into());
    }
    if nonempty(metadata.kind.as_deref()).is_none() {
        return Err("A note needs a type".into());
    }

    let id = Uuid::new_v4().to_string();
    metadata.id = Some(id.clone());
    let root = notes_path(workspace, notes_root);
    fs::create_dir_all(&root)?;
    if !root.symlink_metadata()?.is_dir() {
        return Err(format!("{} must be a directory", root.display()).into());
    }
    let path = root.join(format!("{id}.md"));
    let mut temporary = NamedTempFile::new_in(&root)?;
    let yaml = serde_saphyr::to_string(&metadata)?;
    writeln!(
        temporary,
        "---\n{}\n---\n\n{body}",
        yaml.trim_end_matches('\n')
    )?;
    temporary.as_file().sync_all()?;
    temporary.persist_noclobber(&path)?;
    Ok(path)
}

pub fn normalize(text: &str) -> String {
    text.trim().to_lowercase()
}

pub fn matches_filter(value: &str, filter: Option<&str>) -> bool {
    filter.is_none_or(|filter| normalize(value) == normalize(filter))
}

fn nonempty(value: Option<&str>) -> Option<&str> {
    value.map(str::trim).filter(|text| !text.is_empty())
}

struct Split {
    /// Byte end of the frontmatter block, including the closing delimiter line.
    header: usize,
    /// Byte offset where the body starts, after any blank separator lines.
    body: usize,
    /// Byte range of the YAML text between the delimiters.
    yaml: (usize, usize),
}

fn split_frontmatter(source: &str) -> Result<Option<Split>> {
    let bom = if source.starts_with('\u{feff}') {
        '\u{feff}'.len_utf8()
    } else {
        0
    };
    let rest = &source[bom..];
    let mut lines = rest.split_inclusive('\n');
    let Some(opening) = lines.next() else {
        return Ok(None);
    };
    if opening.trim_end_matches(['\r', '\n']) != "---" {
        return Ok(None);
    }
    let yaml_start = bom + opening.len();
    let mut cursor = yaml_start;
    for line in lines {
        if line.trim_end_matches(['\r', '\n']) == "---" {
            let header = cursor + line.len();
            let mut body = header;
            for trailing in source[header..].split_inclusive('\n') {
                if !trailing.trim_end_matches(['\r', '\n']).is_empty() {
                    break;
                }
                body += trailing.len();
            }
            return Ok(Some(Split {
                header,
                body,
                yaml: (yaml_start, cursor),
            }));
        }
        cursor += line.len();
    }
    Err("frontmatter is missing its closing ---".into())
}

fn body_links(body: &str) -> Vec<String> {
    let mut links = Vec::new();
    let mut fenced = false;
    for line in body.lines() {
        let trimmed = line.trim_start();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            fenced = !fenced;
            continue;
        }
        if fenced {
            continue;
        }
        let text: String = line
            .split('`')
            .enumerate()
            .map(|(index, part)| if index % 2 == 0 { part } else { "" })
            .collect();
        let mut rest = text.as_str();
        while let Some(start) = rest.find("[[") {
            let after = &rest[start + 2..];
            let Some(end) = after.find("]]") else { break };
            let target = after[..end].split('|').next().unwrap_or("").trim();
            if !target.is_empty() && !target.contains(['[', ']']) {
                links.push(target.to_owned());
            }
            rest = &after[end + 2..];
        }
    }
    links
}

/// Replace the body of an existing note, preserving its frontmatter block byte-for-byte.
pub fn set_body(note_path: &Path, body: &str) -> Result<()> {
    let original = fs::read_to_string(note_path)?;
    let mut rewritten = String::with_capacity(original.len() + body.len());
    match split_frontmatter(&original)? {
        Some(split) => {
            rewritten.push_str(&original[..split.header]);
            rewritten.push_str(&original[split.header..split.body]);
            rewritten.push_str(body);
        }
        None => rewritten.push_str(body),
    }
    write_atomically(note_path, &rewritten)
}

/// Replace the `title` of an existing note, preserving every other byte of the file.
///
/// The block is edited as text instead of being rebuilt from the model: the keys the engine does
/// not model keep their order and their spelling, and so does the line ending the file was written
/// with. A note without a `title` entry gains one at the end of its block; a note without a block
/// gains the smallest one that can hold the title, and its text follows untouched.
pub fn set_title(note_path: &Path, title: &str) -> Result<()> {
    let original = fs::read_to_string(note_path)?;
    let entry = yaml_title(title)?;
    let rewritten = match split_frontmatter(&original)? {
        Some(split) => {
            let block = &original[split.yaml.0..split.yaml.1];
            let line_ending = if block.contains("\r\n") { "\r\n" } else { "\n" };
            let entry = entry.replace('\n', line_ending);
            let mut rewritten = String::with_capacity(original.len() + entry.len());
            rewritten.push_str(&original[..split.yaml.0]);
            rewritten.push_str(&replace_title_entry(block, &entry, line_ending));
            rewritten.push_str(&original[split.yaml.1..]);
            rewritten
        }
        None => {
            let line_ending = if original.contains("\r\n") {
                "\r\n"
            } else {
                "\n"
            };
            let entry = entry.replace('\n', line_ending);
            format!("---{line_ending}{entry}{line_ending}---{line_ending}{line_ending}{original}")
        }
    };
    write_atomically(note_path, &rewritten)
}

/// The `title: ...` entry for [title], as YAML writes it, without its final line ending.
///
/// Serializing one key through the same library the rest of the engine reads and writes YAML with
/// is what makes an awkward title — one with a colon, a `#`, a leading space — land in the block as
/// a value the next parse reads back unchanged.
fn yaml_title(title: &str) -> Result<String> {
    let mut entry = BTreeMap::new();
    entry.insert("title", title);
    let yaml = serde_saphyr::to_string(&entry)?;
    Ok(yaml.trim_end_matches('\n').to_owned())
}

/// [block] with its top-level `title` entry replaced by [entry], or [entry] appended when it has
/// none, keeping every other line exactly as it was.
///
/// A top-level entry starts at a line with no indentation and runs until the next such line, so a
/// block scalar or a list under any other key belongs to that key and is never cut in half.
fn replace_title_entry(block: &str, entry: &str, line_ending: &str) -> String {
    let mut offset = 0;
    let mut start = None;
    let mut end = None;
    // The first blank line after the entry begins, so the blank lines before the next key stay.
    let mut trailing_blank = None;
    for line in block.split_inclusive('\n') {
        let text = line.trim_end_matches(['\r', '\n']);
        let blank = text.trim().is_empty();
        let top_level = !blank && !text.starts_with(' ') && !text.starts_with('\t');
        if start.is_some() {
            if blank {
                trailing_blank.get_or_insert(offset);
            } else if top_level {
                end = Some(trailing_blank.unwrap_or(offset));
                break;
            } else {
                // An indented line is the value of the entry being replaced, however many lines.
                trailing_blank = None;
            }
        } else if top_level && is_title_key(text) {
            start = Some(offset);
        }
        offset += line.len();
    }
    let end = end.or_else(|| start.map(|_| trailing_blank.unwrap_or(block.len())));
    match (start, end) {
        (Some(start), Some(end)) => {
            let mut replaced = String::with_capacity(block.len() + entry.len());
            replaced.push_str(&block[..start]);
            replaced.push_str(entry);
            replaced.push_str(line_ending);
            replaced.push_str(&block[end..]);
            replaced
        }
        _ => {
            let mut appended = String::with_capacity(block.len() + entry.len() + line_ending.len());
            appended.push_str(block);
            appended.push_str(entry);
            appended.push_str(line_ending);
            appended
        }
    }
}

/// Whether [line] is the top-level `title` key of a block, quoted or not.
fn is_title_key(line: &str) -> bool {
    let Some((key, _)) = line.split_once(':') else {
        return false;
    };
    matches!(key.trim(), "title" | "'title'" | "\"title\"")
}

/// Write [contents] over [note_path] atomically, keeping the permissions the file had.
fn write_atomically(note_path: &Path, contents: &str) -> Result<()> {
    let parent = note_path
        .parent()
        .ok_or("note path has no parent directory")?;
    let permissions = fs::metadata(note_path)?.permissions();
    let mut temporary = NamedTempFile::new_in(parent)?;
    temporary.write_all(contents.as_bytes())?;
    temporary.as_file().set_permissions(permissions)?;
    temporary.as_file().sync_all()?;
    temporary.persist(note_path)?;
    Ok(())
}

/// The payload of a `rename`: the note as it now reads, with the count of links the rename broke.
pub fn rename_payload<'a>(graph: &'a Graph, note: &'a Note, broken_links: usize) -> Payload<'a> {
    Payload::Rename(RenameResponse {
        note: NoteJson::of(note),
        source: &note.source,
        links: &note.links,
        frontmatter: &note.frontmatter,
        broken_links,
        warnings: &graph.warnings,
    })
}

/// The payload of a `delete`: the path the note had and the vault-relative path it now sits at.
pub fn delete_payload<'a>(graph: &'a Graph, trashed: &'a Trashed) -> Payload<'a> {
    Payload::Delete(DeleteResponse {
        path: &trashed.path,
        trashed: &trashed.trashed,
        warnings: &graph.warnings,
    })
}

/// The one sentence about the links a rename left behind, so no surface has to phrase it twice.
pub fn broken_links_note(count: usize) -> String {
    if count == 1 {
        "1 note now has a link that does not resolve.".to_owned()
    } else {
        format!("{count} notes now have a link that does not resolve.")
    }
}

/// A direction filter for `graph`.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Direction {
    Incoming,
    Outgoing,
    Both,
}

impl Direction {
    /// Read the spelling the protocol and the CLI accept, ignoring case.
    pub fn parse(value: &str) -> Result<Self> {
        match value.to_lowercase().as_str() {
            "incoming" => Ok(Self::Incoming),
            "outgoing" => Ok(Self::Outgoing),
            "both" => Ok(Self::Both),
            other => Err(format!("unknown direction {other:?}").into()),
        }
    }
}

/// A query whose answer does not depend on how it was asked for.
pub enum Query {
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
pub enum Selection<'a> {
    Check,
    Notes(Vec<&'a Note>),
    Show(&'a Note),
    Edges(Vec<&'a Edge>),
    Backlinks(Vec<&'a Edge>),
}

/// The single place that decides which part of the graph a query selects.
pub fn select<'a>(graph: &'a Graph, query: &Query) -> Result<Selection<'a>> {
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
pub struct NoteJson<'a> {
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
pub struct NotesResponse<'a> {
    notes: Vec<NoteJson<'a>>,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct CheckResponse<'a> {
    notes: usize,
    relationships: usize,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct ShowResponse<'a> {
    #[serde(flatten)]
    note: NoteJson<'a>,
    source: &'a str,
    links: &'a [String],
    /// The complete frontmatter, including the keys the engine does not model, so a
    /// properties panel can show them. An object, empty for a note without frontmatter.
    frontmatter: &'a BTreeMap<String, Value>,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct EdgeJson<'a> {
    source: NoteJson<'a>,
    predicate: &'a str,
    target: NoteJson<'a>,
}

#[derive(Serialize)]
pub struct GraphResponse<'a> {
    edges: Vec<EdgeJson<'a>>,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct BacklinkJson<'a> {
    source: NoteJson<'a>,
    predicate: &'a str,
}

#[derive(Serialize)]
pub struct BacklinksResponse<'a> {
    backlinks: Vec<BacklinkJson<'a>>,
    warnings: &'a [String],
}

/// The answer to `rename`: the note as it now reads, in the `show` shape, plus the count of notes
/// whose links this rename stopped resolving.
#[derive(Serialize)]
pub struct RenameResponse<'a> {
    #[serde(flatten)]
    note: NoteJson<'a>,
    source: &'a str,
    links: &'a [String],
    frontmatter: &'a BTreeMap<String, Value>,
    broken_links: usize,
    warnings: &'a [String],
}

/// The answer to `delete`: what moved, and where it landed, relative to the vault.
#[derive(Serialize)]
pub struct DeleteResponse<'a> {
    path: &'a str,
    trashed: &'a str,
    warnings: &'a [String],
}

/// Every JSON payload the CLI and the serve protocol can publish.
#[derive(Serialize)]
#[serde(untagged)]
pub enum Payload<'a> {
    Check(CheckResponse<'a>),
    Notes(NotesResponse<'a>),
    Show(ShowResponse<'a>),
    Graph(GraphResponse<'a>),
    Backlinks(BacklinksResponse<'a>),
    Rename(RenameResponse<'a>),
    Delete(DeleteResponse<'a>),
}

/// Turn a selection into its JSON payload, so both surfaces cannot drift apart.
pub fn payload<'a>(graph: &'a Graph, selection: Selection<'a>) -> Payload<'a> {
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
            frontmatter: &note.frontmatter,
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

/// A warm vault behind the line protocol `onyx serve` speaks.
///
/// The desktop client reaches the engine through `serve` over pipes. A host that cannot
/// spawn a process, like a mobile app, opens a `Session` instead and gets the very same
/// dispatcher in-process: [`Session::exchange`] takes one request line and returns the
/// one response line `serve` would have written to its stdout.
pub struct Session {
    vault: Vault,
}

impl Session {
    /// Open a session over `workspace`, indexing the `notes_root` inside it.
    ///
    /// The notes root is validated here, before the first request, exactly as `serve`
    /// validates it at startup: a root that is missing or is not a directory is an error
    /// that names its resolved path, never an empty vault. An existing directory that
    /// holds no Markdown is a valid, empty vault.
    pub fn open(workspace: &Path, notes_root: &Path) -> Result<Self> {
        let mut vault = Vault::at(workspace, notes_root);
        vault.refresh()?;
        Ok(Self { vault })
    }

    /// The resolved notes root this session reads from.
    pub fn root(&self) -> &Path {
        self.vault.root()
    }

    /// Answer exactly one request line with exactly one response line.
    ///
    /// Surrounding whitespace, including the newline a reader keeps, is ignored, and a
    /// request that cannot be answered is reported as an `ok: false` line instead of an
    /// error: the session stays usable for the next line.
    pub fn exchange(&mut self, line: &str) -> String {
        respond(&mut self.vault, line.trim())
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
    match request.get("cmd").and_then(Value::as_str) {
        Some("set-body") => return write_body(vault, request, id),
        Some("create") => return create(vault, request, id),
        Some("rename") => return rename(vault, request, id),
        Some("delete") => return delete(vault, request, id),
        _ => {}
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
    let index = vault.graph().resolve(&note)?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// Create one note through the same path the CLI uses and answer with it in the `show` shape,
/// so a client needs no follow-up request after it creates.
///
/// The note lands in the notes root named by its id, exactly where `onyx new` would put it. The
/// vault is re-read before answering, so the payload describes the file that was just written
/// instead of a guess at what it will hold.
fn create(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let title = required(request, "create", "title")?;
    let body = text(request, "body")?.unwrap_or_default();
    // An absent type is the same default the CLI spells out for `new`: a plain note.
    let kind = text(request, "type")?.unwrap_or_else(|| "Note".to_owned());
    let metadata = Frontmatter {
        title: Some(title),
        kind: Some(kind),
        tags: tags_of(request)?,
        ..Default::default()
    };
    let path = create_note_at(vault.workspace(), vault.notes_root(), metadata, &body)?;
    // The file name is the relative path the rest of the protocol speaks: a created note is
    // written directly under the notes root, so its path from there is just its name.
    let relative = path
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or("the created note has no UTF-8 file name")?
        .to_owned();
    vault.refresh()?;
    // The note is found by its path rather than by its title: a vault may already hold another
    // note with the same title, and creating a duplicate must still answer with the new one.
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the created note {relative} is missing from the vault"))?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// Rename one note through the same path the CLI uses and answer with the note as it now reads,
/// in the `show` shape plus the count of notes whose links the rename stopped resolving.
fn rename(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "rename", "note")?;
    let title = required(request, "rename", "title")?;
    let renamed = vault.rename(&note, &title)?;
    // Found by its path rather than by its title: the title just changed, and another note in the
    // vault may already answer to the new one.
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == renamed.relative_path)
        .ok_or_else(|| format!("the renamed note {} is missing from the vault", renamed.relative_path))?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(rename_payload(
            vault.graph(),
            &vault.graph().notes[index],
            renamed.broken_links,
        )),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// Move one note into the vault's trash and answer with what moved and where it landed.
fn delete(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "delete", "note")?;
    let trashed = vault.delete(&note)?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(delete_payload(vault.graph(), &trashed)),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// One successful response carrying a note, in the same shape `show` produces.
fn show_line(graph: &Graph, note: &Note, id: &Value) -> Result<String> {
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(payload(graph, Selection::Show(note))),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// The `tags` of a `create` request: an array of strings, absent when the request omits it.
fn tags_of(request: &Value) -> Result<Vec<String>> {
    match request.get("tags") {
        None | Some(Value::Null) => Ok(Vec::new()),
        Some(Value::Array(values)) => values
            .iter()
            .map(|value| match value {
                Value::String(tag) => Ok(tag.clone()),
                _ => Err("\"tags\" must be an array of strings".into()),
            })
            .collect(),
        Some(_) => Err("\"tags\" must be an array of strings".into()),
    }
}

/// One `ok: false` response line for a request that has no usable id.
///
/// Hosts that own the transport but not the session (the C ABI and JNI) use it to report
/// a failure that happened before a request could be read.
pub fn failure_line(message: &str) -> String {
    failure(&Value::Null, message)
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
    Direction::parse(&direction).map(Some)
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

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    fn note(dir: &Path, name: &str, contents: &str) -> PathBuf {
        let path = dir.join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, contents).unwrap();
        path
    }

    #[test]
    fn set_body_preserves_frontmatter_keys_the_engine_does_not_model() {
        let dir = tempdir().unwrap();
        let path = note(
            dir.path(),
            "profile-tailors.md",
            "---
id: profile-tailors
title: Profile Tailors
status: active
tags: [saas, backend]
---

Proyecto SaaS.
",
        );
        set_body(&path, "Proyecto SaaS renovado.\n").unwrap();
        assert_eq!(
            fs::read_to_string(&path).unwrap(),
            "---
id: profile-tailors
title: Profile Tailors
status: active
tags: [saas, backend]
---

Proyecto SaaS renovado.
"
        );
    }

    #[test]
    fn set_body_preserves_crlf_frontmatter_byte_for_byte() {
        let dir = tempdir().unwrap();
        let path = note(
            dir.path(),
            "kotlin.md",
            "---\r\ntitle: Kotlin\r\ntype: Technology\r\n---\r\n\r\nLenguaje.\r\n",
        );
        set_body(&path, "Lenguaje tipado.\n").unwrap();
        assert_eq!(
            fs::read_to_string(&path).unwrap(),
            "---\r\ntitle: Kotlin\r\ntype: Technology\r\n---\r\n\r\nLenguaje tipado.\n"
        );
    }

    #[test]
    fn set_body_replaces_the_whole_file_when_there_is_no_frontmatter() {
        let dir = tempdir().unwrap();
        let path = note(dir.path(), "loose.md", "# Suelto\n");
        set_body(&path, "Sin frontmatter.\n").unwrap();
        assert_eq!(fs::read_to_string(&path).unwrap(), "Sin frontmatter.\n");
    }

    #[test]
    fn refresh_reports_a_notes_root_that_is_missing_or_not_a_directory() {
        let dir = tempdir().unwrap();
        let missing = dir.path().join("absent");
        assert_eq!(
            Graph::load(&missing).err().unwrap().to_string(),
            format!("Notes root does not exist: {}", missing.display())
        );
        assert_eq!(
            Graph::load_at(dir.path(), Path::new("absent"))
                .err()
                .unwrap()
                .to_string(),
            format!("Notes root does not exist: {}", missing.display())
        );

        let file = note(dir.path(), "loose.md", "# No es un vault\n");
        assert_eq!(
            Graph::load_at(dir.path(), Path::new("loose.md"))
                .err()
                .unwrap()
                .to_string(),
            format!("Notes root is not a directory: {}", file.display())
        );
        assert_eq!(
            Graph::load(&file).err().unwrap().to_string(),
            format!("Notes root is not a directory: {}", file.display())
        );

        // An existing empty directory is a valid, empty vault.
        let empty = dir.path().join("empty");
        fs::create_dir_all(&empty).unwrap();
        let graph = Graph::load(&empty).unwrap();
        assert!(graph.notes.is_empty());
        assert!(graph.warnings.is_empty());
    }

    #[test]
    fn bom_prefixed_frontmatter_survives_parse_and_save() {
        let dir = tempdir().unwrap();
        let path = note(
            dir.path(),
            "bom.md",
            "\u{feff}---\ntitle: Con BOM\n---\n\nCuerpo.\n",
        );
        let graph = Graph::load(dir.path()).unwrap();
        assert_eq!(graph.notes[0].title, "Con BOM");
        assert!(graph.warnings.is_empty());
        set_body(&path, "Nuevo.\n").unwrap();
        assert_eq!(
            fs::read_to_string(&path).unwrap(),
            "\u{feff}---\ntitle: Con BOM\n---\n\nNuevo.\n"
        );
    }

    #[test]
    fn a_note_path_may_not_climb_out_of_the_notes_root() {
        let root = Path::new("/vault/notes");
        assert!(note_below(root, "a.md").is_ok());
        assert!(note_below(root, "a/b.md").is_ok());
        for escape in ["../outside.md", "a/../../outside.md", "/etc/passwd", "", "."] {
            assert!(
                note_below(root, escape).is_err(),
                "{escape:?} must be refused"
            );
        }
    }

    #[test]
    fn a_trash_stamp_is_a_sortable_utc_timestamp() {
        assert_eq!(trash_stamp(UNIX_EPOCH), "1970-01-01T000000");
        assert_eq!(
            trash_stamp(UNIX_EPOCH + std::time::Duration::from_secs(1_700_000_000)),
            "2023-11-14T221320"
        );
    }

    #[test]
    fn body_links_ignore_fenced_blocks_and_inline_code() {
        let body = "Enlaza [[Kotlin]] y [[Spring Boot|el framework]].\n\n\
                    Deja fuera \u{60}[[PostgreSQL]]\u{60}.\n\n\
                    \u{60}\u{60}\u{60}md\n[[Cortex]]\n\u{60}\u{60}\u{60}\n\n\
                    Cierra con [[kotlin]].\n";
        assert_eq!(
            body_links(body),
            vec!["Kotlin", "Spring Boot", "kotlin"]
        );
    }
}
