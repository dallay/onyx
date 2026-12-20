mod ffi;
pub mod layout;

pub use layout::{LayoutOptions, LayoutReport, layout};

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::cell::Cell;
use std::collections::{BTreeMap, BTreeSet, HashSet, VecDeque};
use std::error::Error;
use std::fs;
use std::io::{Read, Write};
use std::ops::Range;
use std::path::{Component, Path, PathBuf};
use std::sync::LazyLock;
use std::time::{Instant, SystemTime, UNIX_EPOCH};
use tempfile::NamedTempFile;
use uuid::Uuid;
use walkdir::WalkDir;
use zip::ZipArchive;

pub type Result<T> = std::result::Result<T, Box<dyn Error>>;

const DEFAULT_TEMPLATE_FOLDER: &str = "Templates";
const DEFAULT_TEMPLATE_DATE_FORMAT: &str = "YYYY-MM-DD";
const DEFAULT_TEMPLATE_TIME_FORMAT: &str = "HH:mm";
const TEMPLATES_CONFIG_PATH: &str = ".onyx/templates.json";
const DAILY_NOTES_CONFIG_PATH: &str = ".onyx/daily-notes.json";
const STARRED_CONFIG_PATH: &str = ".onyx/starred.json";
const ZK_PREFIXER_CONFIG_PATH: &str = ".onyx/zk-prefixer.json";
const DEFAULT_ZK_ID_FORMAT: &str = "YYYYMMDDHHmm";
const MAX_MARKDOWN_IMPORT_FILES: usize = 20_000;
const MAX_MARKDOWN_IMPORT_FILE_BYTES: u64 = 32 * 1024 * 1024;
const MAX_MARKDOWN_IMPORT_TOTAL_BYTES: u64 = 256 * 1024 * 1024;

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct TemplatesConfig {
    pub folder: String,
    pub date_format: String,
    pub time_format: String,
}

impl Default for TemplatesConfig {
    fn default() -> Self {
        Self {
            folder: DEFAULT_TEMPLATE_FOLDER.to_owned(),
            date_format: DEFAULT_TEMPLATE_DATE_FORMAT.to_owned(),
            time_format: DEFAULT_TEMPLATE_TIME_FORMAT.to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct DailyNotesConfig {
    pub folder: String,
    pub date_format: String,
    #[serde(default)]
    pub template: Option<String>,
}

impl Default for DailyNotesConfig {
    fn default() -> Self {
        Self {
            folder: String::new(),
            date_format: DEFAULT_TEMPLATE_DATE_FORMAT.to_owned(),
            template: None,
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct ZkPrefixerConfig {
    pub format: String,
    #[serde(default)]
    pub template: Option<String>,
}

impl Default for ZkPrefixerConfig {
    fn default() -> Self {
        Self {
            format: DEFAULT_ZK_ID_FORMAT.to_owned(),
            template: None,
        }
    }
}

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
    pub starred: bool,
    pub source: String,
    body_range: Range<usize>,
    pub created_at: Option<i64>,
    pub modified_at: Option<i64>,
    /// Wikilink targets written in the body, in document order.
    pub links: Vec<String>,
}

impl Note {
    fn parse(relative_path: String, source: String) -> Result<Self> {
        let split = split_frontmatter(&source)?;
        let body_range = split
            .as_ref()
            .map_or(0..source.len(), |split| split.body..source.len());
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
                (
                    metadata,
                    frontmatter,
                    body_links(&source[body_range.clone()]),
                )
            }
            None => (
                Frontmatter::default(),
                BTreeMap::new(),
                body_links(&source[body_range.clone()]),
            ),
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
            starred: false,
            source,
            body_range,
            created_at: None,
            modified_at: None,
            links,
        })
    }

    fn body(&self) -> &str {
        &self.source[self.body_range.clone()]
    }

    pub fn matches(&self, query: &str, kind: Option<&str>) -> bool {
        matches_filter(&self.kind, kind)
            && (normalize(&self.title).contains(query)
                || normalize(&self.relative_path).contains(query)
                || normalize(&self.source).contains(query))
    }
}

#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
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
    pub attachments: Vec<String>,
    ids: BTreeMap<String, BTreeSet<usize>>,
    references: BTreeMap<String, BTreeSet<usize>>,
    outgoing: Vec<Vec<usize>>,
    incoming: Vec<Vec<usize>>,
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

    fn build(notes: Vec<Note>, warnings: Vec<String>, attachments: Vec<String>) -> Self {
        let mut graph = Self {
            notes,
            edges: BTreeSet::new(),
            warnings,
            attachments,
            ids: BTreeMap::new(),
            references: BTreeMap::new(),
            outgoing: Vec::new(),
            incoming: Vec::new(),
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
                    Err(_) if self.attachment_index(name).is_some() => {}
                    Err(error) => self
                        .warnings
                        .push(format!("{}: {error}", note.relative_path)),
                }
            }
        }
        self.outgoing = vec![Vec::new(); self.notes.len()];
        self.incoming = vec![Vec::new(); self.notes.len()];
        for edge in &self.edges {
            self.outgoing[edge.source].push(edge.target);
            self.incoming[edge.target].push(edge.source);
        }
    }

    fn local_neighborhood(
        &self,
        focus: usize,
        depth: usize,
        outgoing: bool,
        backlinks: bool,
        internal_links: bool,
    ) -> (Vec<(usize, usize, f32)>, Vec<&Edge>) {
        let mut hops = vec![None; self.notes.len()];
        let mut node_order = Vec::new();
        let mut traversal_edges = HashSet::new();
        let mut frontier = VecDeque::new();
        hops[focus] = Some(0usize);
        node_order.push(focus);
        frontier.push_back(focus);

        while let Some(current) = frontier.pop_front() {
            let current_hop = hops[current].unwrap();
            if current_hop == depth {
                continue;
            }
            if outgoing {
                for &target in &self.outgoing[current] {
                    if hops[target].is_none() {
                        hops[target] = Some(current_hop + 1);
                        node_order.push(target);
                        frontier.push_back(target);
                        traversal_edges.insert((current, target));
                    }
                }
            }
            if backlinks {
                for &source in &self.incoming[current] {
                    if hops[source].is_none() {
                        hops[source] = Some(current_hop + 1);
                        node_order.push(source);
                        frontier.push_back(source);
                        traversal_edges.insert((source, current));
                    }
                }
            }
        }

        let nodes = node_order
            .into_iter()
            .map(|index| {
                let hop = hops[index].unwrap();
                let weight = 30.0 - (30.0 / depth as f32) * hop as f32;
                (index, hop, weight)
            })
            .collect();
        let edges = self
            .edges
            .iter()
            .filter(|edge| {
                let source_included = hops[edge.source].is_some();
                let target_included = hops[edge.target].is_some();
                let traversal = traversal_edges.contains(&(edge.source, edge.target));
                let focus_loop =
                    edge.source == focus && edge.target == focus && (outgoing || backlinks);
                traversal || focus_loop || (internal_links && source_included && target_included)
            })
            .collect();
        (nodes, edges)
    }

    pub fn resolve(&self, reference: &str) -> Result<usize> {
        let reference = reference.trim();
        let wiki_target = reference
            .strip_prefix("[[")
            .and_then(|name| name.strip_suffix("]]"));
        let target = wiki_target
            .map(|name| name.split('|').next().unwrap())
            .unwrap_or(reference);
        // A wikilink may carry a heading or a block after `#` or `^`, and still names this note.
        let target = match wiki_target {
            Some(_) => link_name(target),
            None => target,
        };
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
        match self.references.get(&normalize(link_name(name))) {
            Some(matches) if matches.len() == 1 => Ok(*matches.first().unwrap()),
            Some(matches) => {
                Err(format!("Ambiguous note {name:?}: {}", self.paths(matches)).into())
            }
            None => Err(format!("Note not found: {name:?}").into()),
        }
    }

    fn attachment_index(&self, name: &str) -> Option<usize> {
        let target = normalize(link_name(name));
        if target.is_empty() {
            return None;
        }
        let matches: Vec<usize> = self
            .attachments
            .iter()
            .enumerate()
            .filter(|(_, path)| {
                normalize(path) == target
                    || Path::new(path)
                        .with_extension("")
                        .to_str()
                        .is_some_and(|path| normalize(path) == target)
                    || Path::new(path)
                        .file_stem()
                        .and_then(|stem| stem.to_str())
                        .is_some_and(|stem| normalize(stem) == target)
            })
            .map(|(index, _)| index)
            .collect();
        match matches.as_slice() {
            [index] => Some(*index),
            _ => None,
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
    created: Option<SystemTime>,
    modified: Option<SystemTime>,
    len: u64,
    /// `Err` holds the parse error message, reported as a warning on every rebuild.
    parsed: std::result::Result<Note, String>,
}

fn epoch_millis(time: SystemTime) -> Option<i64> {
    match time.duration_since(UNIX_EPOCH) {
        Ok(duration) => i64::try_from(duration.as_millis()).ok(),
        Err(error) => i64::try_from(error.duration().as_millis())
            .ok()
            .and_then(i64::checked_neg),
    }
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
    starred_paths: BTreeSet<String>,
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
            starred_paths: BTreeSet::new(),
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

    fn templates_config(&self) -> Result<TemplatesConfig> {
        let path = templates_config_path(&self.root)?;
        let config = match fs::read_to_string(path) {
            Ok(contents) => serde_json::from_str(&contents)?,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                TemplatesConfig::default()
            }
            Err(error) => return Err(error.into()),
        };
        validate_templates_config(&config)?;
        Ok(config)
    }

    fn set_templates_config(&self, config: TemplatesConfig) -> Result<()> {
        validate_templates_config(&config)?;
        let path = templates_config_path(&self.root)?;
        let directory = path
            .parent()
            .ok_or("templates config has no parent directory")?;
        match fs::symlink_metadata(directory) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                fs::create_dir(directory)?;
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }

        let path = templates_config_path(&self.root)?;
        write_templates_config(directory, path, &config)
    }

    fn daily_notes_config(&self) -> Result<DailyNotesConfig> {
        let path = daily_notes_config_path(&self.root)?;
        let config = match fs::read_to_string(path) {
            Ok(contents) => serde_json::from_str(&contents)?,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                DailyNotesConfig::default()
            }
            Err(error) => return Err(error.into()),
        };
        validate_daily_notes_config(&config, &self.templates_config()?.folder)?;
        Ok(config)
    }

    fn set_daily_notes_config(&self, config: DailyNotesConfig) -> Result<()> {
        validate_daily_notes_config(&config, &self.templates_config()?.folder)?;
        let path = daily_notes_config_path(&self.root)?;
        let directory = path
            .parent()
            .ok_or("daily notes config has no parent directory")?;
        match fs::symlink_metadata(directory) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                fs::create_dir(directory)?;
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
        let path = daily_notes_config_path(&self.root)?;
        write_daily_notes_config(directory, path, &config)
    }

    pub fn zk_prefixer_config(&self) -> Result<ZkPrefixerConfig> {
        let path = zk_prefixer_config_path(&self.root)?;
        let config = match fs::read_to_string(path) {
            Ok(contents) => serde_json::from_str(&contents)?,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                ZkPrefixerConfig::default()
            }
            Err(error) => return Err(error.into()),
        };
        validate_zk_prefixer_config(&config)?;
        Ok(config)
    }

    pub fn set_zk_prefixer_config(&self, config: ZkPrefixerConfig) -> Result<()> {
        validate_zk_prefixer_config(&config)?;
        let path = zk_prefixer_config_path(&self.root)?;
        let directory = path
            .parent()
            .ok_or("ZK Prefixer config has no parent directory")?;
        match fs::symlink_metadata(directory) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                fs::create_dir(directory)?;
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
        let path = zk_prefixer_config_path(&self.root)?;
        write_zk_prefixer_config(directory, path, &config)
    }

    fn templates(&self) -> Result<Vec<String>> {
        let config = self.templates_config()?;
        let components = templates_path_components(&config.folder)?;
        let Some(folder) = existing_template_folder(&self.root, &components)? else {
            return Ok(Vec::new());
        };
        let mut pending = vec![(folder, config.folder)];
        let mut templates = Vec::new();
        while let Some((directory, relative_directory)) = pending.pop() {
            for entry in fs::read_dir(directory)? {
                let entry = entry?;
                let name = entry.file_name();
                let Some(name) = name.to_str() else {
                    continue;
                };
                if name.starts_with('.') {
                    continue;
                }
                let file_type = entry.file_type()?;
                if file_type.is_symlink() {
                    continue;
                }
                let relative = format!("{relative_directory}/{name}");
                if file_type.is_dir() {
                    pending.push((entry.path(), relative));
                } else if file_type.is_file() && is_template_markdown_path(&relative) {
                    templates.push(relative);
                }
            }
        }
        templates.sort();
        Ok(templates)
    }

    fn read_template(&self, relative_path: &str) -> Result<TemplateResponse> {
        let config = self.templates_config()?;
        let components = selected_template_components(&config.folder, relative_path)?;
        let path = checked_template_file(&self.root, &components)?;
        let source = fs::read_to_string(path)?;
        Ok(TemplateResponse {
            path: components.join("/"),
            source,
        })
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
        let mut attachments: Vec<String> = Vec::new();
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
                        entry.depth() == 0 || !entry.file_name().to_string_lossy().starts_with('.')
                    });
                for entry in entries {
                    let entry = entry?;
                    let path = entry.path();
                    if !entry.file_type().is_file() {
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
                    let markdown = path
                        .extension()
                        .and_then(|value| value.to_str())
                        .is_some_and(|extension| extension.eq_ignore_ascii_case("md"));
                    if !markdown {
                        attachments.push(relative);
                        continue;
                    }

                    let metadata = entry.metadata().ok();
                    let created = metadata
                        .as_ref()
                        .and_then(|metadata| metadata.created().ok());
                    let modified = metadata
                        .as_ref()
                        .and_then(|metadata| metadata.modified().ok());
                    let len = metadata.as_ref().map_or(0, |metadata| metadata.len());
                    let cached = modified.is_some()
                        && self.cache.get(&relative).is_some_and(|cached| {
                            cached.created == created
                                && cached.modified == modified
                                && cached.len == len
                        });
                    if !cached {
                        let parsed = fs::read_to_string(path)
                            .map_err(|error| error.to_string())
                            .and_then(|source| {
                                Note::parse(relative.clone(), source)
                                    .map_err(|error| error.to_string())
                            })
                            .map(|mut note| {
                                note.created_at = created.and_then(epoch_millis);
                                note.modified_at = modified.and_then(epoch_millis);
                                note
                            });
                        self.cache.insert(
                            relative.clone(),
                            CachedNote {
                                created,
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

        let starred_paths = read_starred_paths(&root)?;
        if starred_paths != self.starred_paths {
            self.starred_paths = starred_paths;
            changed = true;
        }
        if attachments != self.graph.attachments {
            changed = true;
        }
        // Every path in `order` is a cache key, so equal lengths mean equal key sets.
        if self.cache.len() > order.len() {
            let live: BTreeSet<&str> = order.iter().map(String::as_str).collect();
            self.cache
                .retain(|relative, _| live.contains(relative.as_str()));
            changed = true;
        }
        self.initialized = true;
        if !changed && warnings == self.warnings {
            return Ok(());
        }

        let mut notes = Vec::with_capacity(order.len());
        for relative in &order {
            if let Ok(cached) = &self.cache[relative].parsed {
                let mut note = cached.clone();
                note.starred = self.starred_paths.contains(relative);
                notes.push(note);
            }
        }
        self.warnings = warnings.clone();
        self.graph = Graph::build(notes, warnings, attachments);
        Ok(())
    }

    /// Rename one note the way Obsidian does: the file takes the new title's name, the `title` key
    /// follows it, and every reference that resolved to the note is rewritten to the new name.
    ///
    /// The references are edited as text, never by re-serialising a document, so the keys the engine
    /// does not model, the line endings and every other byte of the files it touches survive. Only a
    /// reference that **resolved to this note before the rename** changes: one that pointed at
    /// another note, or at nothing, is left exactly as it was. The note's `title` entry is updated
    /// only when it has one — a note without one is named by its file name, which is what moved.
    ///
    /// A write that fails stops the rename and answers with the files already changed and the ones
    /// that were not, so a partial rename is never silent.
    pub fn rename(&mut self, reference: &str, title: &str) -> Result<Renamed> {
        let title = title.trim();
        if title.is_empty() {
            return Err("A note needs a title".into());
        }
        let file_name = note_file_name(title)?;
        self.refresh()?;

        // Everything the rename needs from the vault before it writes anything: which note it is,
        // where its file goes, and the new text of every file whose references point at it.
        let (previous_path, new_path, pending) = {
            let graph = self.graph();
            let index = graph.resolve(reference)?;
            let previous_path = graph.notes[index].relative_path.clone();
            let new_path = free_note_path(&self.root, graph, &previous_path, &file_name)?;
            let new_stem = stem_of(&new_path);
            let mut pending: Vec<(String, String)> = Vec::new();
            for (position, note) in graph.notes.iter().enumerate() {
                let mut source = note.source.clone();
                if position == index {
                    if let Some(retitled) = retitle(&source, title)? {
                        source = retitled;
                    }
                }
                if let Some(rewritten) = rewrite_references(&source, |name| {
                    if !graph
                        .resolve_body_link(name)
                        .is_ok_and(|found| found == index)
                    {
                        // It pointed somewhere else, or nowhere: this rename did not name it.
                        return None;
                    }
                    let renamed = reference_after_rename(name, &new_stem);
                    (normalize(&renamed) != normalize(name)).then_some(renamed)
                }) {
                    source = rewritten;
                }
                if source != note.source {
                    pending.push((note.relative_path.clone(), source));
                }
            }
            (previous_path, new_path, pending)
        };

        let ours = pending
            .iter()
            .find(|(path, _)| path == &previous_path)
            .map(|(_, source)| source.clone());
        let others: Vec<(String, String)> = pending
            .into_iter()
            .filter(|(path, _)| path != &previous_path)
            .collect();

        // The file moves first, so the name the other notes are being rewritten to exists before
        // any of them says it. A failure from here on names what changed and what did not.
        let root = self.root.clone();
        let moved = previous_path != new_path;
        let mut changed: Vec<String> = Vec::new();
        let untouched = || -> Vec<String> { others.iter().map(|(path, _)| path.clone()).collect() };
        if moved {
            if let Err(error) = fs::rename(root.join(&previous_path), root.join(&new_path)) {
                return Err(stop_rename(
                    &error.to_string(),
                    &previous_path,
                    &new_path,
                    false,
                    &changed,
                    &untouched(),
                ));
            }
            let starred_paths = remap_starred_paths(&self.starred_paths, &previous_path, &new_path);
            if let Err(error) = self.persist_starred_paths(starred_paths) {
                let message = error.to_string();
                if let Err(rollback) = fs::rename(root.join(&new_path), root.join(&previous_path)) {
                    return Err(format!(
                        "Cannot update starred paths after renaming {previous_path:?}: {message}; moving the note back also failed: {rollback}"
                    )
                    .into());
                }
                return Err(message.into());
            }
            changed.push(new_path.clone());
        }
        // Snapshot the content the rename is about to replace: the note itself at the
        // path its file has now — after the move, if the file moved, because that is
        // where a client will look for the note's history — and every note whose
        // references are about to change, each with the bytes it still holds.
        let mut affected: BTreeSet<String> = BTreeSet::new();
        if ours.is_some() || moved {
            affected.insert(new_path.clone());
        }
        for (path, _) in &others {
            affected.insert(path.clone());
        }
        for path in &affected {
            self.snapshot(path, "rename")?;
        }
        if let Some(source) = &ours {
            if let Err(error) = write_atomically(&root.join(&new_path), source) {
                return Err(stop_rename(
                    &error.to_string(),
                    &previous_path,
                    &new_path,
                    moved,
                    &changed,
                    &untouched(),
                ));
            }
            if !moved {
                changed.push(new_path.clone());
            }
        }
        for (position, (path, source)) in others.iter().enumerate() {
            if let Err(error) = write_atomically(&root.join(path), source) {
                let untouched = others[position..]
                    .iter()
                    .map(|(path, _)| path.clone())
                    .collect::<Vec<_>>();
                return Err(stop_rename(
                    &error.to_string(),
                    &previous_path,
                    &new_path,
                    moved,
                    &changed,
                    &untouched,
                ));
            }
            changed.push(path.clone());
        }

        self.invalidate(&previous_path);
        self.invalidate(&new_path);
        self.refresh()?;
        let new_stem = stem_of(&new_path);
        let names = [
            normalize(title),
            normalize(&new_stem),
            normalize(&new_path),
            normalize(new_path.trim_end_matches(".md")),
        ];
        let broken_links = {
            let graph = self.graph();
            graph
                .notes
                .iter()
                .filter(|note| {
                    note.links.iter().any(|link| {
                        let name = link_name(link);
                        names.contains(&normalize(name)) && graph.resolve_body_link(name).is_err()
                    })
                })
                .count()
        };
        Ok(Renamed {
            rewritten: changed
                .iter()
                .filter(|path| *path != &new_path)
                .cloned()
                .collect(),
            relative_path: new_path,
            previous_path,
            title: title.to_owned(),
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
        // Snapshot the note before its file leaves the notes root: the content is read
        // while it is still in place, and the snapshot is written once the move answers.
        // A delete that is refused writes nothing, because nothing left the vault.
        let content = fs::read_to_string(self.root.join(&path))?;
        let trashed = trash(self.workspace(), self.notes_root(), &path)?;
        let starred_paths = remove_starred_subtree(&self.starred_paths, &path);
        if let Err(error) = self.persist_starred_paths(starred_paths) {
            let message = error.to_string();
            if let Err(rollback) =
                fs::rename(self.workspace.join(&trashed.trashed), self.root.join(&path))
            {
                return Err(format!(
                    "Cannot update starred paths after deleting {path:?}: {message}; restoring the note also failed: {rollback}"
                )
                .into());
            }
            return Err(message.into());
        }
        write_snapshot(self.workspace(), &path, &content, "delete")?;
        self.invalidate(&path);
        self.refresh()?;
        Ok(Trashed {
            path,
            trashed: trashed.trashed,
        })
    }

    /// Read the vault structure: every folder, Markdown note and attachment under the
    /// notes root, recursively, as a flat list of vault-relative paths sorted by path.
    ///
    /// Folders come ahead of their contents only because `/` sorts before any character
    /// a name after it can start with; the order is the sort itself, never the walk, so
    /// two trees over the same vault always answer the same list. Hidden entries —
    /// everything that begins with a dot, the `.trash` included — are not part of the
    /// structure, exactly as the indexer sees the vault. Every Markdown file is a note;
    /// every other file is an attachment, whatever its extension — or when it has none —
    /// and a symlink is neither listed nor followed. An empty folder is part of the
    /// structure: it is a folder a client can put a note into.
    pub fn tree(&mut self) -> Result<TreeListing> {
        self.refresh()?;
        let root = self.root.clone();
        let mut entries: Vec<TreeEntry> = Vec::new();
        let mut pending = vec![root.clone()];
        while let Some(directory) = pending.pop() {
            for entry in fs::read_dir(&directory)? {
                let entry = entry?;
                if entry.file_name().to_string_lossy().starts_with('.') {
                    continue;
                }
                let file_type = entry.file_type()?;
                let path = entry.path();
                let relative = path
                    .strip_prefix(&root)?
                    .components()
                    .map(|part| part.as_os_str().to_string_lossy().into_owned())
                    .collect::<Vec<_>>()
                    .join("/");
                if file_type.is_dir() {
                    entries.push(TreeEntry {
                        kind: TreeKind::Folder,
                        path: relative,
                    });
                    pending.push(path);
                } else if file_type.is_file() {
                    let markdown = path
                        .extension()
                        .and_then(|extension| extension.to_str())
                        .is_some_and(|extension| extension.eq_ignore_ascii_case("md"));
                    entries.push(TreeEntry {
                        kind: if markdown {
                            TreeKind::Note
                        } else {
                            TreeKind::File
                        },
                        path: relative,
                    });
                }
            }
        }
        entries.sort_by(|left, right| {
            left.path
                .cmp(&right.path)
                .then_with(|| left.kind.cmp(&right.kind))
        });
        Ok(TreeListing { entries })
    }

    /// Create an empty Markdown note at [path], creating the folders it needs on the way.
    ///
    /// A path something already occupies is refused: nothing is ever overwritten. A path
    /// that climbs out of the notes root, that holds a hidden component or that does not
    /// end in `.md` is refused before anything is written, so a note the indexer would
    /// never read back is never created. The note is an empty file: no byte of content,
    /// no title and no frontmatter are invented for it.
    pub fn new_note(&mut self, path: &str) -> Result<Created> {
        let relative = note_relative_path(path)?;
        let target = self.root.join(&relative);
        match target.symlink_metadata() {
            Ok(_) => return Err(format!("A file already exists at {path:?}").into()),
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => return Err(error.into()),
            Err(_) => {}
        }
        let parent = target
            .parent()
            .ok_or("note path has no parent directory")?
            .to_path_buf();
        fs::create_dir_all(&parent)?;
        // The note is written as a synced temporary file that only lands when the name
        // is still free, the same write a create makes: either it is on disk whole or a
        // refusal arrives instead.
        let temporary = NamedTempFile::new_in(&parent)?;
        temporary.as_file().sync_all()?;
        match temporary.persist_noclobber(&target) {
            Ok(_) => {}
            Err(error) if error.error.kind() == std::io::ErrorKind::AlreadyExists => {
                return Err(format!("A file already exists at {path:?}").into());
            }
            Err(error) => return Err(error.error.into()),
        }
        self.invalidate(&relative);
        self.refresh()?;
        // The new note is snapshotted in the state it was born in: the empty state.
        // There is no previous content to preserve — nothing was overwritten — so
        // this first snapshot is the note's own creation record.
        self.snapshot(&relative, "new-note")?;
        Ok(Created { path: relative })
    }

    /// Creates a uniquely titled Zettelkasten note and answers with its vault-relative path.
    pub fn create_zettel(&mut self, prefix: &str, body: &str) -> Result<String> {
        self.refresh()?;
        for suffix in 0..MAX_NAME_ATTEMPTS {
            let title = if suffix == 0 {
                prefix.to_owned()
            } else {
                format!("{prefix}-{suffix}")
            };
            let file_name = note_file_name(&title)?;
            let target = self.root.join(format!("{file_name}.md"));
            let metadata = Frontmatter {
                id: Some(Uuid::new_v4().to_string()),
                title: Some(title),
                kind: Some("Note".to_owned()),
                ..Frontmatter::default()
            };
            let yaml = serde_saphyr::to_string(&metadata)?;
            let mut temporary = NamedTempFile::new_in(&self.root)?;
            write!(
                temporary,
                "---\n{}\n---\n\n{body}",
                yaml.trim_end_matches('\n')
            )?;
            temporary.as_file().sync_all()?;
            match temporary.persist_noclobber(&target) {
                Ok(_) => {
                    let relative = target
                        .strip_prefix(&self.root)?
                        .to_str()
                        .ok_or("The created Zettelkasten path is not UTF-8")?
                        .replace('\\', "/");
                    self.invalidate(&relative);
                    self.refresh()?;
                    return Ok(relative);
                }
                Err(error) if error.error.kind() == std::io::ErrorKind::AlreadyExists => {}
                Err(error) => return Err(error.error.into()),
            }
        }
        Err(format!("Cannot find a free ZK Prefixer name for {prefix:?}").into())
    }

    /// Create the folder [path] names, creating the folders above it on the way.
    ///
    /// A path a file or a folder already occupies is refused, and the file that occupies
    /// it is left exactly as it was. Nothing is indexed by a folder on its own, so the
    /// graph does not need to be rebuilt for one.
    pub fn new_folder(&mut self, path: &str) -> Result<Created> {
        let components = vault_path_components(path)?;
        let target = self.root.join(&components.iter().collect::<PathBuf>());
        match target.symlink_metadata() {
            Ok(_) => return Err(format!("A file or folder already exists at {path:?}").into()),
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => return Err(error.into()),
            Err(_) => {}
        }
        fs::create_dir_all(&target)?;
        Ok(Created {
            path: components.join("/"),
        })
    }

    /// Copies Markdown files from a file, directory tree or ZIP archive into the notes root.
    ///
    /// The bytes are preserved, hidden paths are ignored, and any destination collision aborts
    /// the complete import before it writes. Imported paths are reported in stable path order.
    pub fn import_markdown(
        &mut self,
        source: &Path,
        destination: &str,
    ) -> Result<ImportMarkdownResult> {
        self.refresh()?;
        let root = fs::canonicalize(&self.root)?;
        let source = fs::canonicalize(source)?;
        if source.starts_with(&root) || root.starts_with(&source) {
            return Err("The import source cannot be inside or contain the vault".into());
        }
        let destination = import_destination(destination)?;
        validate_import_destination(&root, &destination)?;

        let metadata = fs::symlink_metadata(&source)?;
        let mut files = BTreeMap::new();
        let mut total_bytes = 0;
        if metadata.is_dir() {
            collect_markdown_directory(&source, &destination, &mut files, &mut total_bytes)?;
        } else if metadata.is_file() {
            if is_markdown_path(&source) {
                let name = source
                    .file_name()
                    .and_then(|name| name.to_str())
                    .ok_or("The Markdown import filename is not UTF-8")?;
                let relative = import_relative_path(&destination, name)?;
                collect_markdown_file(&source, &relative, &mut files, &mut total_bytes)?;
            } else if is_zip_path(&source) {
                collect_markdown_zip(&source, "", &destination, &mut files, &mut total_bytes)?;
            } else {
                return Err(
                    "The import source must be a Markdown file, directory or ZIP archive".into(),
                );
            }
        } else {
            return Err("The import source must be a regular file or directory".into());
        }
        if files.is_empty() {
            return Err("The import source contains no Markdown files".into());
        }

        let imported = files.keys().cloned().collect::<Vec<_>>();
        let mut conflicts = Vec::new();
        for path in &imported {
            validate_import_parent(&root, path)?;
            match fs::symlink_metadata(root.join(path)) {
                Ok(_) => conflicts.push(path.clone()),
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => return Err(error.into()),
            }
        }
        if !conflicts.is_empty() {
            return Err(format!(
                "Import conflicts with existing vault paths: {}",
                conflicts.join(", ")
            )
            .into());
        }

        let mut created_files = Vec::new();
        let mut created_directories = Vec::new();
        for (relative, contents) in files {
            if let Err(error) = create_import_parent(&root, &relative, &mut created_directories) {
                rollback_import(&created_files, &created_directories);
                return Err(error);
            }
            let target = root.join(&relative);
            let mut output = match fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(&target)
            {
                Ok(output) => output,
                Err(error) => {
                    rollback_import(&created_files, &created_directories);
                    return Err(format!("Cannot create imported note {relative:?}: {error}").into());
                }
            };
            created_files.push(target);
            let write_result = output.write_all(&contents).and_then(|()| output.sync_all());
            drop(output);
            if let Err(error) = write_result {
                rollback_import(&created_files, &created_directories);
                return Err(error.into());
            }
            self.invalidate(&relative);
        }
        if let Err(error) = self.refresh() {
            for path in &imported {
                self.invalidate(path);
            }
            rollback_import(&created_files, &created_directories);
            let _ = self.refresh();
            return Err(error);
        }
        Ok(ImportMarkdownResult {
            count: imported.len(),
            imported,
        })
    }

    /// Move a note or a folder — with everything under it — to a new vault-relative path.
    ///
    /// The move is one rename of the filesystem, so the bytes of every file that moves
    /// are exactly what they were, frontmatter included. A destination anything already
    /// occupies is refused, and so is a destination outside the notes root; a move that
    /// cannot be made leaves the source exactly where it was. A move onto the path the
    /// entry already has is answered as a success without touching anything.
    ///
    /// Every `[[wikilink]]` that resolved to a note the move relocated is rewritten in
    /// the note that holds it, so the links keep pointing at the note after the change —
    /// the same text edit a rename makes: only the name inside the brackets changes, the
    /// code fences and the inline code are skipped, and every other byte of the
    /// referencing note, frontmatter included, stays exactly as it was. A reference that
    /// still names its note without a rewrite — one spelling the title, or the stem of a
    /// file that keeps its name — is left alone, and so is one that pointed somewhere
    /// else, or nowhere.
    pub fn move_path(&mut self, path: &str, new_path: &str) -> Result<Moved> {
        let previous_components = vault_path_components(path)?;
        let new_components = vault_path_components(new_path)?;
        let previous_relative = previous_components.join("/");
        let new_relative = new_components.join("/");
        if previous_relative == new_relative {
            self.refresh()?;
            return Ok(Moved {
                path: new_relative,
                previous_path: previous_relative,
                links_updated: 0,
                updated_paths: Vec::new(),
            });
        }
        let source = self
            .root
            .join(&previous_components.iter().collect::<PathBuf>());
        let destination = self.root.join(&new_components.iter().collect::<PathBuf>());
        match fs::symlink_metadata(&source) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Err(format!("{path:?} does not exist in the vault").into());
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
        match fs::symlink_metadata(&destination) {
            Ok(_) => {
                return Err(format!(
                    "Cannot move {path:?} to {new_path:?}: the destination already exists"
                )
                .into());
            }
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => return Err(error.into()),
            Err(_) => {}
        }
        self.refresh()?;

        // Everything the rewrites need before anything moves: which notes the subtree
        // carries, and the new text of every note whose references point at one of them.
        let (pending, links_updated, moved_paths) = {
            let graph = self.graph();
            let moved: BTreeSet<usize> = graph
                .notes
                .iter()
                .enumerate()
                .filter(|(_, note)| {
                    note.relative_path == previous_relative
                        || note
                            .relative_path
                            .starts_with(&format!("{previous_relative}/"))
                })
                .map(|(index, _)| index)
                .collect();
            // Where each moved note lands: the entry itself, or the same tail below the
            // new folder the subtree is moving to.
            let path_after = |relative: &str| {
                if relative == previous_relative {
                    new_relative.clone()
                } else {
                    format!("{new_relative}{}", &relative[previous_relative.len()..])
                }
            };
            // The graph the vault answers with after the move, the subtree's notes at
            // their new paths and every other note where it is. A reference that still
            // names its note there — one spelling the title, or the stem of a file that
            // keeps its name — needs no rewrite at all.
            let mut hypothetical = graph.notes.clone();
            for index in &moved {
                hypothetical[*index].relative_path =
                    path_after(&hypothetical[*index].relative_path);
            }
            let after = Graph::build(
                hypothetical.clone(),
                Vec::new(),
                self.graph.attachments.clone(),
            );
            let updated = Cell::new(0usize);
            let mut pending: Vec<(String, String)> = Vec::new();
            for (position, note) in graph.notes.iter().enumerate() {
                if let Some(rewritten) = rewrite_references(&note.source, |name| {
                    let Ok(index) = graph.resolve_body_link(name) else {
                        return None;
                    };
                    if !moved.contains(&index) {
                        // It pointed somewhere else, or nowhere: this move did not name it.
                        return None;
                    }
                    if after
                        .resolve_body_link(name)
                        .is_ok_and(|found| found == index)
                    {
                        // It still names the note from where it now sits: no byte changes.
                        return None;
                    }
                    let renamed = reference_after_move(
                        name,
                        &graph.notes[index].relative_path,
                        &hypothetical[index].relative_path,
                    )?;
                    updated.set(updated.get() + 1);
                    Some(renamed)
                }) {
                    // A note inside the subtree is rewritten where it arrived at, not
                    // where it was: the move already carried it there.
                    let path = if moved.contains(&position) {
                        path_after(&note.relative_path)
                    } else {
                        note.relative_path.clone()
                    };
                    pending.push((path, rewritten));
                }
            }
            let moved_paths: Vec<String> = moved
                .iter()
                .map(|&index| hypothetical[index].relative_path.clone())
                .collect();
            (pending, updated.into_inner(), moved_paths)
        };

        if let Some(parent) = destination.parent() {
            fs::create_dir_all(parent)?;
        }
        // A rename, never a copy: the bytes are not rewritten, and a failed move leaves
        // them where they were instead of half-way through a copy.
        fs::rename(&source, &destination)?;
        let starred_paths =
            remap_starred_paths(&self.starred_paths, &previous_relative, &new_relative);
        if let Err(error) = self.persist_starred_paths(starred_paths) {
            let message = error.to_string();
            if let Err(rollback) = fs::rename(&destination, &source) {
                return Err(format!(
                    "Cannot update starred paths after moving {previous_relative:?}: {message}; moving the entry back also failed: {rollback}"
                )
                .into());
            }
            return Err(message.into());
        }

        // Snapshot, before any rewrite changes a byte: every note the move relocated,
        // keyed to the path it arrived at, and every note whose references are about to
        // be rewritten, keyed to its own — each affected note once, even when it is in
        // both groups, because a rewrite never changes the content it snapshots.
        let mut affected: BTreeSet<String> = BTreeSet::new();
        for path in moved_paths
            .iter()
            .chain(pending.iter().map(|(path, _)| path))
        {
            affected.insert(path.clone());
        }
        for path in &affected {
            self.snapshot(path, "move")?;
        }

        // The subtree is where the move put it. Now the references that pointed at it: a
        // failure from here on names what changed and what did not.
        let root = self.root.clone();
        let mut changed: Vec<String> = Vec::new();
        for (position, (path, rewritten)) in pending.iter().enumerate() {
            if let Err(error) = write_atomically(&root.join(path), rewritten) {
                let untouched = pending[position..]
                    .iter()
                    .map(|(path, _)| path.clone())
                    .collect::<Vec<_>>();
                return Err(stop_move(
                    &error.to_string(),
                    &previous_relative,
                    &new_relative,
                    &changed,
                    &untouched,
                ));
            }
            changed.push(path.clone());
        }
        changed.sort();

        self.invalidate_subtree(&previous_relative);
        self.invalidate_subtree(&new_relative);
        self.refresh()?;
        Ok(Moved {
            path: new_relative,
            previous_path: previous_relative,
            links_updated,
            updated_paths: changed,
        })
    }

    /// Send a note or a folder — with everything under it — to the operating system's
    /// trash, and answer where it landed.
    ///
    /// On macOS the file is trashed in process, through `NSFileManager
    /// trashItemAtURL:resultingURL:error:`. On a platform without an OS trash the request
    /// is refused and the file stays exactly where it was: Onyx never deletes a note
    /// permanently, not even by accident.
    pub fn trash_path(&mut self, path: &str) -> Result<Trashed> {
        let components = vault_path_components(path)?;
        let relative = components.join("/");
        let target = self.root.join(&components.iter().collect::<PathBuf>());
        match fs::symlink_metadata(&target) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Err(format!("{path:?} does not exist in the vault").into());
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
        self.refresh()?;
        // Snapshot every note the trash is about to take: the entry itself and, when it
        // is a folder, every note under it. The content is read while the files are
        // still in the vault, and the snapshots are written once the OS trash answers,
        // so a refused trash — no OS trash — snapshots nothing, because nothing left.
        let contents: Vec<(String, String)> = {
            let graph = self.graph();
            let prefix = format!("{relative}/");
            graph
                .notes
                .iter()
                .filter(|note| {
                    note.relative_path == relative || note.relative_path.starts_with(&prefix)
                })
                .map(|note| {
                    fs::read_to_string(self.root.join(&note.relative_path))
                        .map(|content| (note.relative_path.clone(), content))
                        .map_err(Box::<dyn Error>::from)
                })
                .collect::<Result<Vec<_>>>()?
        };
        let previous_starred_paths = self.starred_paths.clone();
        let starred_paths = remove_starred_subtree(&previous_starred_paths, &relative);
        self.persist_starred_paths(starred_paths)?;
        let trashed = match os_trash(&target) {
            Ok(trashed) => trashed,
            Err(cause) => {
                if let Err(rollback) = self.persist_starred_paths(previous_starred_paths) {
                    return Err(format!(
                        "Cannot move {path:?} to the OS trash: {cause}; restoring its starred paths also failed: {rollback}"
                    )
                    .into());
                }
                return Err(format!("Cannot move {path:?} to the OS trash: {cause}").into());
            }
        };
        for (note, content) in &contents {
            write_snapshot(self.workspace(), note, content, "trash")?;
        }
        self.invalidate_subtree(&relative);
        self.refresh()?;
        Ok(Trashed {
            path: relative,
            trashed,
        })
    }

    /// Append one snapshot of the note at [relative], recording [op] as the origin.
    ///
    /// The snapshot holds the content the note has now — the content the operation is
    /// about to replace — read from the note's own file, so a snapshot can never
    /// describe anything the vault would not have served a moment before.
    fn snapshot(&self, relative: &str, op: &str) -> Result<()> {
        let content = fs::read_to_string(self.root.join(relative))?;
        write_snapshot(&self.workspace, relative, &content, op)
    }

    /// Replace the body of the note at [relative], snapshotting the content it
    /// replaces first, and settle the vault on the file that was written.
    pub fn write_body(&mut self, relative: &str, body: &str) -> Result<()> {
        self.snapshot(relative, "set-body")?;
        set_body(&self.root.join(relative), body)?;
        self.invalidate(relative);
        self.refresh()
    }

    /// Set or remove one frontmatter key of the note at [relative], snapshotting the
    /// content it replaces first.
    ///
    /// A rewrite that changes nothing is neither written nor snapshotted, exactly as
    /// the property write leaves the file — its modification time included — untouched.
    pub fn write_property(
        &mut self,
        relative: &str,
        key: &str,
        value: Option<&Value>,
    ) -> Result<()> {
        let path = self.root.join(relative);
        let original = fs::read_to_string(&path)?;
        let rewritten = set_property_source(&original, key, value)?;
        if rewritten != original {
            self.snapshot(relative, "set-property")?;
            write_atomically(&path, &rewritten)?;
            self.invalidate(relative);
        }
        self.refresh()
    }

    /// Apply a batch of frontmatter operations to the note at [relative], snapshotting
    /// the content it replaces first.
    ///
    /// A batch that changes nothing is neither written nor snapshotted.
    pub fn write_properties(&mut self, relative: &str, ops: &[PropertyOp]) -> Result<()> {
        let path = self.root.join(relative);
        let original = fs::read_to_string(&path)?;
        let rewritten = set_properties_source(&original, ops)?;
        if rewritten == original {
            self.refresh()?;
            return Ok(());
        }
        self.snapshot(relative, "set-properties")?;
        write_atomically(&path, &rewritten)?;
        self.invalidate(relative);
        self.refresh()
    }

    /// Marks [reference] as starred in the vault sidecar, leaving its Markdown unchanged.
    pub fn set_starred(&mut self, reference: &str, starred: bool) -> Result<()> {
        self.refresh()?;
        let relative = {
            let graph = self.graph();
            graph.notes[graph.resolve(reference)?].relative_path.clone()
        };
        let mut paths = self.starred_paths.clone();
        if starred {
            paths.insert(relative);
        } else {
            paths.remove(&relative);
        }
        self.persist_starred_paths(paths)?;
        self.refresh()
    }

    fn persist_starred_paths(&mut self, paths: BTreeSet<String>) -> Result<()> {
        if paths == self.starred_paths {
            return Ok(());
        }
        write_starred_manifest(&self.root, &paths)?;
        self.starred_paths = paths;
        self.dirty = true;
        Ok(())
    }

    /// The snapshots the store keeps for one note, newest first.
    ///
    /// Each entry carries its index — 0 is the newest, the position
    /// [`Vault::restore_snapshot`] restores — the instant it was taken, and the
    /// operation that produced it.
    pub fn snapshots(&mut self, reference: &str) -> Result<SnapshotListing> {
        self.refresh()?;
        let relative = {
            let graph = self.graph();
            let index = graph.resolve(reference)?;
            graph.notes[index].relative_path.clone()
        };
        let directory = snapshot_dir(&self.workspace, &relative);
        let mut snapshots = Vec::new();
        for (index, name) in snapshot_names(&directory)?.iter().rev().enumerate() {
            let (stamp, op) = snapshot_of_name(name)
                .unwrap_or_else(|| unreachable!("snapshot_names only lists readable names"));
            snapshots.push(SnapshotInfo {
                index,
                timestamp: snapshot_timestamp(stamp),
                op,
            });
        }
        Ok(SnapshotListing {
            path: relative,
            snapshots,
        })
    }

    /// Restore one snapshot of a note by its index in [`Vault::snapshots`], 0 being the
    /// newest, and answer the path the note has now.
    ///
    /// The restore goes through the normal write path: the content it replaces is
    /// snapshotted first, exactly like a body edit. Unlike set-body, which preserves
    /// the frontmatter the note has now, the whole file is rewritten with the
    /// snapshot's bytes — frontmatter included, because a snapshot holds the full
    /// content the note had when it was taken.
    pub fn restore_snapshot(&mut self, reference: &str, index: usize) -> Result<Restored> {
        self.refresh()?;
        let relative = {
            let graph = self.graph();
            let resolved = graph.resolve(reference)?;
            graph.notes[resolved].relative_path.clone()
        };
        let directory = snapshot_dir(&self.workspace, &relative);
        let names = snapshot_names(&directory)?;
        let name = names
            .iter()
            .rev()
            .nth(index)
            .ok_or_else(|| {
                format!(
                    "No snapshot {index} for {relative:?}: the note has {} snapshots",
                    names.len()
                )
            })?
            .clone();
        let content = fs::read_to_string(directory.join(&name))?;
        self.snapshot(&relative, "restore-snapshot")?;
        write_atomically(&self.root.join(&relative), &content)?;
        self.invalidate(&relative);
        self.refresh()?;
        Ok(Restored { path: relative })
    }

    /// Drop every cached note under [root], the path itself included, so the next
    /// `refresh` re-reads the subtree a move or a trash just disturbed.
    ///
    /// The walk finds a note that left its old path and the one it arrived at, but the
    /// stat stamps it kept for both would still look valid, so they are dropped instead
    /// of trusted.
    fn invalidate_subtree(&mut self, root: &str) {
        let prefix = format!("{root}/");
        let keys: Vec<String> = self
            .cache
            .keys()
            .filter(|key| key.as_str() == root || key.starts_with(&prefix))
            .cloned()
            .collect();
        for key in keys {
            self.invalidate(&key);
        }
    }
}

/// What a [`Vault::rename`] changed.
pub struct Renamed {
    /// The path the note has now, relative to the notes root.
    pub relative_path: String,
    /// The path it had before, which is what a tab or an editor used to name.
    pub previous_path: String,
    /// The title the note answers to now.
    pub title: String,
    /// Every other note whose references were rewritten, sorted, relative to the notes root.
    pub rewritten: Vec<String>,
    /// Notes that have a reference to the new name that still does not resolve, each counted once.
    pub broken_links: usize,
}

/// Where a note's file goes when it is renamed after [name], and what an existing name wins.
///
/// The new name sits beside the old one, so a renamed note never changes folder. A name another
/// note or another file already holds is not taken: the same ` 1`, ` 2` … numbering a create uses
/// asks for the next free one, and a name that is already the note's own is left alone.
fn free_note_path(root: &Path, graph: &Graph, previous_path: &str, name: &str) -> Result<String> {
    let directory = match previous_path.rfind('/') {
        Some(slash) => &previous_path[..=slash],
        None => "",
    };
    for attempt in 0..MAX_NAME_ATTEMPTS {
        let candidate = format!("{directory}{}", file_with_number(name, attempt));
        if normalize(&candidate) == normalize(previous_path) {
            return Ok(candidate);
        }
        let normalized_candidate = normalize(&candidate);
        let taken = graph
            .notes
            .iter()
            .any(|note| normalize(&note.relative_path) == normalized_candidate)
            || root.join(&candidate).exists();
        if !taken {
            return Ok(candidate);
        }
    }
    Err(format!("Cannot find a free file name for {name:?}").into())
}

/// The name [name] becomes after a note's file is renamed to [new_stem].
///
/// The reference keeps the shape it was written in: a bare name becomes the new stem, which is the
/// shortest name that resolves, and a path keeps its folder and its `.md`.
fn reference_after_rename(name: &str, new_stem: &str) -> String {
    let Some(slash) = name.rfind('/') else {
        return new_stem.to_owned();
    };
    let file = &name[slash + 1..];
    let extension = if file.to_lowercase().ends_with(".md") {
        ".md"
    } else {
        ""
    };
    format!("{}{new_stem}{extension}", &name[..=slash])
}

/// The failure of a write half-way through a rename, naming every file on both sides of it.
fn stop_rename(
    cause: &str,
    previous_path: &str,
    new_path: &str,
    moved: bool,
    changed: &[String],
    untouched: &[String],
) -> Box<dyn Error> {
    let describe = |paths: &[String]| {
        if paths.is_empty() {
            "none".to_owned()
        } else {
            paths.join(", ")
        }
    };
    let note = if moved {
        format!("The note is {new_path} (was {previous_path}).")
    } else {
        format!("The note is still {previous_path}.")
    };
    format!(
        "Rename stopped: {cause}. {note} Changed: {}; not changed: {}",
        describe(changed),
        describe(untouched)
    )
    .into()
}

/// The name a reference to the note at [previous_path] takes so it names the same note
/// at [new_path], and `None` when it does not name it by something that moved.
///
/// The reference keeps the shape it was written in: a full path becomes the new full
/// path, a path without its `.md` becomes the new one without it, and a bare stem becomes
/// the new stem. A name that matches none of the three — a title, say, which a move does
/// not change — has no reason to be rewritten, and a reference whose text the move does
/// not change answers `None` so an untouched note is never rewritten.
fn reference_after_move(name: &str, previous_path: &str, new_path: &str) -> Option<String> {
    let key = normalize(name);
    let candidate = if key == normalize(previous_path) {
        new_path.to_owned()
    } else if key == normalize(&without_extension(previous_path)) {
        without_extension(new_path)
    } else if key == normalize(&stem_of(previous_path)) {
        stem_of(new_path)
    } else {
        return None;
    };
    (candidate != name).then_some(candidate)
}

/// A relative path without its extension: `langs/kotlin.md` is `langs/kotlin`.
fn without_extension(relative_path: &str) -> String {
    Path::new(relative_path)
        .with_extension("")
        .to_string_lossy()
        .into_owned()
}

/// The failure of a write half-way through a move, naming every file on both sides of it.
fn stop_move(
    cause: &str,
    previous_path: &str,
    new_path: &str,
    changed: &[String],
    untouched: &[String],
) -> Box<dyn Error> {
    let describe = |paths: &[String]| {
        if paths.is_empty() {
            "none".to_owned()
        } else {
            paths.join(", ")
        }
    };
    format!(
        "Move stopped: {cause}. The entry is {new_path} (was {previous_path}). Changed: {}; not changed: {}",
        describe(changed),
        describe(untouched)
    )
    .into()
}

/// What [`Vault::delete`] moved, and where it landed.
pub struct Trashed {
    /// The path the note had, relative to the notes root.
    pub path: String,
    /// Where the note now sits, relative to the vault, with `/` as the separator.
    pub trashed: String,
}

/// What [`Vault::new_note`] and [`Vault::new_folder`] created, relative to the notes root.
pub struct Created {
    /// The path the new entry has, with `/` as the separator.
    pub path: String,
}

/// What [`Vault::move_path`] moved.
pub struct Moved {
    /// The path the entry has now, relative to the notes root.
    pub path: String,
    /// The path it had before, relative to the notes root.
    pub previous_path: String,
    /// How many `[[wikilink]]` references were rewritten so they still resolve to the
    /// notes the move relocated.
    pub links_updated: usize,
    /// The paths — relative to the notes root — of the notes whose references were
    /// rewritten, sorted. A note inside the moved subtree appears at the path it has now.
    pub updated_paths: Vec<String>,
}

/// Whether one tree entry is a folder, a Markdown note or an attachment.
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum TreeKind {
    Folder,
    Note,
    File,
}

/// One entry of the vault structure: what it is and its vault-relative path.
pub struct TreeEntry {
    pub kind: TreeKind,
    pub path: String,
}

/// The vault structure one [`Vault::tree`] answer lists.
pub struct TreeListing {
    pub entries: Vec<TreeEntry>,
}

/// The Markdown paths copied by one import operation.
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct ImportMarkdownResult {
    pub count: usize,
    pub imported: Vec<String>,
}

/// The one directory deletions write to: `<vault>/.trash`, which the indexer skips because it is a
/// dot-directory.
pub const TRASH_DIRECTORY: &str = ".trash";

/// The hidden directory inside the vault that holds the file-recovery snapshots:
/// `<vault>/.onyx/snapshots`, a dot-directory the indexer never reads. Like the trash,
/// it lives in the vault rather than in the notes root, so it survives wherever the
/// vault is synced and is never listed, searched or indexed as notes.
pub const SNAPSHOTS_DIRECTORY: &str = ".onyx/snapshots";

/// The most snapshots kept for one note. Every write beyond this prunes the oldest
/// snapshot of that note first, so the store grows only to this bound.
pub const MAX_SNAPSHOTS_PER_NOTE: usize = 50;

/// Send the file or folder at [target] to the operating system's trash, answering where it
/// landed, or the cause the OS gave for the refusal.
fn os_trash(target: &Path) -> std::result::Result<String, String> {
    #[cfg(target_os = "macos")]
    {
        macos_trash::trash(target)
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = target;
        Err("this platform has no OS trash, and Onyx never deletes a note permanently".to_owned())
    }
}

/// The one place Onyx talks to the macOS trash: `NSFileManager
/// trashItemAtURL:resultingURL:error:`, in process, over libobjc, with no dependency.
///
/// Each selector is answered through `objc_msgSend` with the signature that selector
/// answers; the file never changes its bytes, so nothing here can delete or rewrite a
/// note — the framework only moves the file out of the vault.
#[cfg(target_os = "macos")]
mod macos_trash {
    use std::ffi::{CStr, CString};
    use std::os::raw::c_char;
    use std::os::unix::ffi::OsStrExt;
    use std::path::Path;

    type Id = *mut std::ffi::c_void;
    type Sel = *const std::ffi::c_void;

    // Foundation is linked in so the classes below are registered before the first lookup.
    #[link(name = "Foundation", kind = "framework")]
    unsafe extern "C" {}

    #[link(name = "objc")]
    // objc_msgSend is variadic in the C headers, so every typed wrapper below "clashes"
    // with it by design: spelling the signature each selector answers is how variadic
    // Objective-C methods are called safely from Rust.
    #[allow(clashing_extern_declarations)]
    unsafe extern "C" {
        fn objc_getClass(name: *const c_char) -> Id;
        fn sel_registerName(name: *const c_char) -> Sel;

        // objc_msgSend is one symbol for every signature; each wrapper below spells the
        // types the selector it carries answers.
        #[link_name = "objc_msgSend"]
        fn send_class_message(receiver: Id, sel: Sel) -> Id;
        #[link_name = "objc_msgSend"]
        fn send_object_message(receiver: Id, sel: Sel, objc: Id) -> Id;
        #[link_name = "objc_msgSend"]
        fn send_string_message(receiver: Id, sel: Sel, objc: *const c_char) -> Id;
        #[link_name = "objc_msgSend"]
        fn read_string_message(receiver: Id, sel: Sel) -> *const c_char;
        #[link_name = "objc_msgSend"]
        fn send_trash_message(
            receiver: Id,
            sel: Sel,
            objc: Id,
            resulting: *mut Id,
            error: *mut Id,
        ) -> bool;
    }

    /// The class [name] answers with, or the panic that says the framework is not loaded.
    fn class(name: &str) -> Id {
        let name = CString::new(name).expect("class names hold no NUL");
        let class = unsafe { objc_getClass(name.as_ptr()) };
        assert!(
            !class.is_null(),
            "{name:?} must be registered: Foundation is linked in"
        );
        class
    }

    fn selector(name: &str) -> Sel {
        let name = CString::new(name).expect("selector names hold no NUL");
        unsafe { sel_registerName(name.as_ptr()) }
    }

    /// The UTF-8 text of one NSString, for the descriptions the framework answers with.
    fn utf8(native: Id) -> String {
        unsafe { CStr::from_ptr(read_string_message(native, selector("UTF8String"))) }
            .to_string_lossy()
            .into_owned()
    }

    /// Trash [path], answering the absolute path the file or folder landed at.
    pub(super) fn trash(path: &Path) -> std::result::Result<String, String> {
        let bytes = CString::new(path.as_os_str().as_bytes())
            .map_err(|_| "the path holds a NUL byte".to_owned())?;
        unsafe {
            let native = send_string_message(
                class("NSString"),
                selector("stringWithUTF8String:"),
                bytes.as_ptr(),
            );
            let url = send_object_message(class("NSURL"), selector("fileURLWithPath:"), native);
            let manager = send_class_message(class("NSFileManager"), selector("defaultManager"));
            let mut resulting: Id = std::ptr::null_mut();
            let mut error: Id = std::ptr::null_mut();
            if send_trash_message(
                manager,
                selector("trashItemAtURL:resultingItemURL:error:"),
                url,
                &mut resulting,
                &mut error,
            ) {
                let trashed = if resulting.is_null() {
                    String::new()
                } else {
                    utf8(send_class_message(resulting, selector("path")))
                };
                return Ok(trashed);
            }
            let description = if error.is_null() {
                "the system gave no reason".to_owned()
            } else {
                utf8(send_class_message(error, selector("localizedDescription")))
            };
            Err(description)
        }
    }
}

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

/// The directory the snapshots of the note at [relative] live in: one directory per
/// note, mirroring the note's own relative path under `<vault>/.onyx/snapshots`.
fn snapshot_dir(workspace: &Path, relative: &str) -> PathBuf {
    workspace.join(SNAPSHOTS_DIRECTORY).join(relative)
}

/// One snapshot's sidecar manifest: the note the content belongs to, the instant it
/// was taken, and the operation that produced it.
#[derive(Serialize)]
struct SnapshotManifest<'a> {
    path: &'a str,
    timestamp: String,
    op: &'a str,
}

/// Append one snapshot of [content], keyed to the note at [relative], recording [op]
/// as the operation that produced it.
///
/// A snapshot is two files in the note's own directory: `<stamp>-<op>.md` holds the
/// full note content — frontmatter included — exactly as it was, and the same name
/// with `.json` holds the manifest. The stamp is epoch milliseconds, zero-padded and
/// moved forward one millisecond at a time until the name is free, so file names sort
/// in exactly the order the snapshots were taken. Nothing here is ever rewritten: a
/// snapshot is appended, and pruning removes whole snapshots, oldest first.
fn write_snapshot(workspace: &Path, relative: &str, content: &str, op: &str) -> Result<()> {
    let directory = snapshot_dir(workspace, relative);
    fs::create_dir_all(&directory)?;
    let stamp = next_snapshot_stamp(&directory, op);
    let base = format!("{stamp:015}-{op}");
    fs::write(directory.join(format!("{base}.md")), content)?;
    let manifest = SnapshotManifest {
        path: relative,
        timestamp: snapshot_timestamp(stamp),
        op,
    };
    fs::write(
        directory.join(format!("{base}.json")),
        serde_json::to_string(&manifest)?,
    )?;
    prune_snapshots(&directory)
}

/// The next free snapshot stamp in [directory] for [op]: epoch milliseconds, moved
/// forward one millisecond at a time until the name is free, so two snapshots taken
/// within the same millisecond never collide.
fn next_snapshot_stamp(directory: &Path, op: &str) -> u64 {
    let mut stamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|since| since.as_millis() as u64)
        .unwrap_or(0);
    while directory.join(format!("{stamp:015}-{op}.md")).exists() {
        stamp += 1;
    }
    stamp
}

/// The UTC instant [stamp] (epoch milliseconds) names, as `YYYY-MM-DDTHH:MM:SS.mmmZ`.
fn snapshot_timestamp(stamp: u64) -> String {
    let seconds = (stamp / 1_000) as i64;
    let (year, month, day) = civil_date(seconds / 86_400);
    let remaining = seconds % 86_400;
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}.{:03}Z",
        remaining / 3_600,
        remaining % 3_600 / 60,
        remaining % 60,
        stamp % 1_000
    )
}

/// The snapshot content files of [directory], oldest first, or an empty list when the
/// note has none. Only names this store could have written are listed, so a file a
/// user dropped into the directory is never read back as a snapshot.
fn snapshot_names(directory: &Path) -> Result<Vec<String>> {
    let mut names = Vec::new();
    match fs::read_dir(directory) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(names),
        Err(error) => return Err(error.into()),
        Ok(entries) => {
            for entry in entries {
                let entry = entry?;
                let name = entry.file_name().to_string_lossy().into_owned();
                if snapshot_of_name(&name).is_some() {
                    names.push(name);
                }
            }
        }
    }
    names.sort();
    Ok(names)
}

/// The `(stamp, op)` a snapshot file's name carries, or `None` when the name is not
/// one of this store's: a zero-padded stamp, a dash and the operation that produced it.
fn snapshot_of_name(name: &str) -> Option<(u64, String)> {
    let stem = name.strip_suffix(".md")?;
    let (stamp, op) = stem.split_once('-')?;
    let stamp = stamp.parse::<u64>().ok()?;
    Some((stamp, op.to_owned()))
}

/// Keep at most [`MAX_SNAPSHOTS_PER_NOTE`] snapshots in [directory], pruning the
/// oldest ones, each with its manifest.
fn prune_snapshots(directory: &Path) -> Result<()> {
    let mut names = snapshot_names(directory)?;
    while names.len() > MAX_SNAPSHOTS_PER_NOTE {
        let oldest = names.remove(0);
        fs::remove_file(directory.join(&oldest))?;
        let manifest = directory.join(format!("{}.json", &oldest[..oldest.len() - 3]));
        match fs::remove_file(&manifest) {
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
    }
    Ok(())
}

/// The components [path] names under the notes root, refused when it holds none, when one
/// is empty, climbs out with `.` or `..`, hides under a dot, or carries a control character.
///
/// The indexer skips every entry whose name begins with a dot, so an entry written into a
/// hidden component would be a file the vault writes and can never read again: the same
/// rule that refuses a title beginning with a dot refuses a component here.
fn vault_path_components(path: &str) -> Result<Vec<String>> {
    if path.is_empty() {
        return Err("A vault path cannot be empty".into());
    }
    let mut components = Vec::new();
    for component in path.split('/') {
        if component.is_empty() {
            return Err(format!("A vault path cannot hold an empty component: {path:?}").into());
        }
        if component == "." || component == ".." {
            return Err(format!(
                "A vault path cannot climb out of the notes root with . or ..: {path:?}"
            )
            .into());
        }
        if component.starts_with('.') {
            return Err(format!(
                "A vault path cannot hold a hidden component, which the notes root does not index: {path:?}"
            )
            .into());
        }
        if component.chars().any(char::is_control) {
            return Err(format!("A vault path cannot hold a control character: {path:?}").into());
        }
        components.push(component.to_owned());
    }
    Ok(components)
}

/// The path under the notes root that [path] names for a note, refused when any component
/// is empty, climbs out, hides under a dot, or when the last one does not name a Markdown file.
fn note_relative_path(path: &str) -> Result<String> {
    let components = vault_path_components(path)?;
    let file = components.last().unwrap();
    if !file.to_lowercase().ends_with(".md") {
        return Err(format!("A note path needs an .md extension: {path:?}").into());
    }
    let stem = &file[..file.len() - 3];
    if stem.trim().is_empty() {
        return Err(format!("A note path needs a name before the extension: {path:?}").into());
    }
    Ok(components.join("/"))
}

fn import_destination(destination: &str) -> Result<String> {
    if destination.is_empty() {
        return Ok(String::new());
    }
    if destination.starts_with('/') || destination.contains('\\') {
        return Err("The import destination must be relative to the notes root".into());
    }
    let destination = destination.trim_end_matches('/');
    if destination.is_empty() {
        return Ok(String::new());
    }
    Ok(vault_path_components(destination)?.join("/"))
}

fn validate_import_destination(root: &Path, destination: &str) -> Result<()> {
    let mut current = root.to_path_buf();
    for component in destination
        .split('/')
        .filter(|component| !component.is_empty())
    {
        current.push(component);
        match fs::symlink_metadata(&current) {
            Ok(metadata) if metadata.file_type().is_symlink() => {
                return Err(format!(
                    "The import destination cannot traverse a symlink: {destination:?}"
                )
                .into());
            }
            Ok(metadata) if !metadata.is_dir() => {
                return Err(
                    format!("The import destination is not a directory: {destination:?}").into(),
                );
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
    }
    Ok(())
}

fn validate_import_parent(root: &Path, relative: &str) -> Result<()> {
    let components = vault_path_components(relative)?;
    let mut current = root.to_path_buf();
    for component in components.iter().take(components.len().saturating_sub(1)) {
        current.push(component);
        match fs::symlink_metadata(&current) {
            Ok(metadata) if metadata.file_type().is_symlink() => {
                return Err(
                    format!("The import path cannot traverse a symlink: {relative:?}").into(),
                );
            }
            Ok(metadata) if !metadata.is_dir() => {
                return Err(
                    format!("The import path parent is not a directory: {relative:?}").into(),
                );
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
    }
    Ok(())
}

fn create_import_parent(
    root: &Path,
    relative: &str,
    created_directories: &mut Vec<PathBuf>,
) -> Result<PathBuf> {
    let components = vault_path_components(relative)?;
    let mut current = root.to_path_buf();
    for component in components.iter().take(components.len().saturating_sub(1)) {
        current.push(component);
        match fs::symlink_metadata(&current) {
            Ok(metadata) if metadata.file_type().is_symlink() => {
                return Err(
                    format!("The import path cannot traverse a symlink: {relative:?}").into(),
                );
            }
            Ok(metadata) if !metadata.is_dir() => {
                return Err(
                    format!("The import path parent is not a directory: {relative:?}").into(),
                );
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                fs::create_dir(&current)?;
                created_directories.push(current.clone());
            }
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
    }
    Ok(current)
}

fn rollback_import(files: &[PathBuf], directories: &[PathBuf]) {
    for file in files.iter().rev() {
        let _ = fs::remove_file(file);
    }
    for directory in directories.iter().rev() {
        let _ = fs::remove_dir(directory);
    }
}

fn collect_markdown_directory(
    source: &Path,
    destination: &str,
    files: &mut BTreeMap<String, Vec<u8>>,
    total_bytes: &mut u64,
) -> Result<()> {
    let walker = WalkDir::new(source)
        .follow_links(false)
        .sort_by_file_name()
        .into_iter()
        .filter_entry(|entry| {
            entry.depth() == 0 || !entry.file_name().to_string_lossy().starts_with('.')
        });
    for entry in walker {
        let entry = entry?;
        if entry.depth() == 0 || !entry.file_type().is_file() || entry.file_type().is_symlink() {
            continue;
        }
        let source_relative = path_to_slash(entry.path().strip_prefix(source)?)?;
        if is_markdown_name(&source_relative) {
            let relative = import_relative_path(destination, &source_relative)?;
            collect_markdown_file(entry.path(), &relative, files, total_bytes)?;
        } else if is_zip_name(&source_relative) {
            let archive_parent = Path::new(&source_relative)
                .parent()
                .map(path_to_slash)
                .transpose()?
                .filter(|parent| parent != ".")
                .unwrap_or_default();
            collect_markdown_zip(
                entry.path(),
                &archive_parent,
                destination,
                files,
                total_bytes,
            )?;
        }
    }
    Ok(())
}

fn collect_markdown_file(
    source: &Path,
    relative: &str,
    files: &mut BTreeMap<String, Vec<u8>>,
    total_bytes: &mut u64,
) -> Result<()> {
    let mut contents = Vec::new();
    fs::File::open(source)?
        .take(MAX_MARKDOWN_IMPORT_FILE_BYTES + 1)
        .read_to_end(&mut contents)?;
    insert_markdown_import(relative, contents, files, total_bytes)
}

fn collect_markdown_zip(
    source: &Path,
    archive_parent: &str,
    destination: &str,
    files: &mut BTreeMap<String, Vec<u8>>,
    total_bytes: &mut u64,
) -> Result<()> {
    let mut archive = ZipArchive::new(fs::File::open(source)?)?;
    for index in 0..archive.len() {
        let entry = archive.by_index(index)?;
        let raw_path = entry.name()?.into_owned();
        let Some(archive_relative) = safe_archive_path(&raw_path)? else {
            continue;
        };
        if entry.is_dir() {
            continue;
        }
        if entry
            .unix_mode()
            .is_some_and(|mode| mode & 0o170000 == 0o120000)
        {
            return Err(format!(
                "unsafe archive path {raw_path:?}: symbolic links are not imported"
            )
            .into());
        }
        if !is_markdown_name(&archive_relative) {
            continue;
        }
        let source_relative = if archive_parent.is_empty() {
            archive_relative
        } else {
            format!("{archive_parent}/{archive_relative}")
        };
        let relative = import_relative_path(destination, &source_relative)?;
        let declared_size = entry.size();
        if declared_size > MAX_MARKDOWN_IMPORT_FILE_BYTES {
            return Err(format!(
                "The Markdown file {raw_path:?} exceeds the import file size limit"
            )
            .into());
        }
        let mut contents = Vec::with_capacity(declared_size as usize);
        entry
            .take(MAX_MARKDOWN_IMPORT_FILE_BYTES + 1)
            .read_to_end(&mut contents)?;
        if contents.len() as u64 != declared_size {
            return Err(format!("The ZIP entry {raw_path:?} has an invalid declared size").into());
        }
        insert_markdown_import(&relative, contents, files, total_bytes)?;
    }
    Ok(())
}

fn insert_markdown_import(
    relative: &str,
    contents: Vec<u8>,
    files: &mut BTreeMap<String, Vec<u8>>,
    total_bytes: &mut u64,
) -> Result<()> {
    if contents.len() as u64 > MAX_MARKDOWN_IMPORT_FILE_BYTES {
        return Err(
            format!("The Markdown file {relative:?} exceeds the import file size limit").into(),
        );
    }
    std::str::from_utf8(&contents)
        .map_err(|error| format!("The Markdown file {relative:?} is not valid UTF-8: {error}"))?;
    if files.contains_key(relative) {
        return Err(
            format!("The import source contains the path more than once: {relative:?}").into(),
        );
    }
    if files.len() >= MAX_MARKDOWN_IMPORT_FILES {
        return Err("The import source exceeds the Markdown file count limit".into());
    }
    *total_bytes = total_bytes
        .checked_add(contents.len() as u64)
        .ok_or("The import source exceeds the total size limit")?;
    if *total_bytes > MAX_MARKDOWN_IMPORT_TOTAL_BYTES {
        return Err("The import source exceeds the total size limit".into());
    }
    files.insert(relative.to_owned(), contents);
    Ok(())
}

fn import_relative_path(destination: &str, source_relative: &str) -> Result<String> {
    let path = if destination.is_empty() {
        source_relative.to_owned()
    } else {
        format!("{destination}/{source_relative}")
    };
    note_relative_path(&path)
}

fn path_to_slash(path: &Path) -> Result<String> {
    let components = path
        .components()
        .map(|component| match component {
            Component::Normal(name) => {
                let name = name.to_str().ok_or_else(|| {
                    String::from("The import path contains a non-UTF-8 component")
                })?;
                if name.contains('\\') {
                    return Err(
                        String::from("The import path contains a backslash component").into(),
                    );
                }
                Ok(name.to_owned())
            }
            _ => Err(String::from("The import path is not a normal relative path").into()),
        })
        .collect::<Result<Vec<_>>>()?;
    Ok(components.join("/"))
}

fn safe_archive_path(path: &str) -> Result<Option<String>> {
    let normalized = path.replace('\\', "/");
    if normalized.starts_with('/') {
        return Err(format!("unsafe archive path {path:?}").into());
    }
    let trimmed = normalized.trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(format!("unsafe archive path {path:?}").into());
    }
    let components = trimmed.split('/').collect::<Vec<_>>();
    let mut hidden = false;
    for (index, component) in components.iter().enumerate() {
        if component.is_empty()
            || *component == "."
            || *component == ".."
            || component.chars().any(char::is_control)
            || component.contains(':')
        {
            return Err(format!("unsafe archive path {path:?}").into());
        }
        hidden |= component.starts_with('.');
        if index == 0 && component.contains(':') {
            return Err(format!("unsafe archive path {path:?}").into());
        }
    }
    if hidden {
        return Ok(None);
    }
    Ok(Some(components.join("/")))
}

fn is_markdown_path(path: &Path) -> bool {
    path.extension()
        .and_then(|extension| extension.to_str())
        .is_some_and(|extension| extension.eq_ignore_ascii_case("md"))
}

fn is_markdown_name(path: &str) -> bool {
    is_markdown_path(Path::new(path))
}

fn is_zip_path(path: &Path) -> bool {
    path.extension()
        .and_then(|extension| extension.to_str())
        .is_some_and(|extension| extension.eq_ignore_ascii_case("zip"))
}

fn is_zip_name(path: &str) -> bool {
    is_zip_path(Path::new(path))
}

fn remap_starred_paths(paths: &BTreeSet<String>, from: &str, to: &str) -> BTreeSet<String> {
    let prefix = format!("{from}/");
    paths
        .iter()
        .map(|path| {
            if path == from {
                to.to_owned()
            } else if path.starts_with(&prefix) {
                format!("{to}{}", &path[from.len()..])
            } else {
                path.clone()
            }
        })
        .collect()
}

fn remove_starred_subtree(paths: &BTreeSet<String>, path: &str) -> BTreeSet<String> {
    let prefix = format!("{path}/");
    paths
        .iter()
        .filter(|starred| *starred != path && !starred.starts_with(&prefix))
        .cloned()
        .collect()
}

fn templates_config_path(root: &Path) -> Result<PathBuf> {
    let path = root.join(TEMPLATES_CONFIG_PATH);
    let directory = path
        .parent()
        .ok_or("templates config has no parent directory")?;
    match fs::symlink_metadata(directory) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            return Err("The templates config directory cannot be a symlink".into());
        }
        Ok(metadata) if !metadata.is_dir() => {
            return Err("The templates config parent is not a directory".into());
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(path),
        Err(error) => return Err(error.into()),
        Ok(_) => {}
    }
    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            Err("The templates config file cannot be a symlink".into())
        }
        Ok(metadata) if !metadata.is_file() => {
            Err("The templates config path is not a file".into())
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(path),
        Err(error) => Err(error.into()),
        Ok(_) => Ok(path),
    }
}

fn starred_config_path(root: &Path) -> Result<PathBuf> {
    let path = root.join(STARRED_CONFIG_PATH);
    let directory = path
        .parent()
        .ok_or("starred config has no parent directory")?;
    match fs::symlink_metadata(directory) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            return Err("The starred config directory cannot be a symlink".into());
        }
        Ok(metadata) if !metadata.is_dir() => {
            return Err("The starred config parent is not a directory".into());
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(path),
        Err(error) => return Err(error.into()),
        Ok(_) => {}
    }
    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            Err("The starred config file cannot be a symlink".into())
        }
        Ok(metadata) if !metadata.is_file() => Err("The starred config path is not a file".into()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(path),
        Err(error) => Err(error.into()),
        Ok(_) => Ok(path),
    }
}

fn read_starred_paths(root: &Path) -> Result<BTreeSet<String>> {
    let directory = root.join(".onyx");
    match fs::symlink_metadata(&directory) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return Ok(BTreeSet::new());
        }
        Err(error) => return Err(error.into()),
        Ok(metadata) if metadata.file_type().is_symlink() || !metadata.is_dir() => {
            return Ok(BTreeSet::new());
        }
        Ok(_) => {}
    }
    let path = root.join(STARRED_CONFIG_PATH);
    match fs::symlink_metadata(&path) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return Ok(BTreeSet::new());
        }
        Err(error) => return Err(error.into()),
        Ok(metadata) if metadata.file_type().is_symlink() || !metadata.is_file() => {
            return Ok(BTreeSet::new());
        }
        Ok(_) => {}
    }
    let contents = fs::read_to_string(path)?;
    let entries: Vec<String> = serde_json::from_str(&contents)?;
    let mut paths = BTreeSet::new();
    for path in entries {
        if note_relative_path(&path)? != path {
            return Err(format!("The starred path is not canonical: {path:?}").into());
        }
        if !paths.insert(path.clone()) {
            return Err(format!("The starred manifest repeats {path:?}").into());
        }
    }
    Ok(paths)
}

fn write_starred_manifest(root: &Path, paths: &BTreeSet<String>) -> Result<()> {
    for path in paths {
        if note_relative_path(path)? != *path {
            return Err(format!("The starred path is not canonical: {path:?}").into());
        }
    }
    let path = starred_config_path(root)?;
    let directory = path
        .parent()
        .ok_or("starred config has no parent directory")?;
    match fs::symlink_metadata(directory) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            fs::create_dir(directory)?;
        }
        Err(error) => return Err(error.into()),
        Ok(_) => {}
    }
    let path = starred_config_path(root)?;
    let directory = path
        .parent()
        .ok_or("starred config has no parent directory")?;
    let mut temporary = NamedTempFile::new_in(directory)?;
    serde_json::to_writer(&mut temporary, paths)?;
    temporary.write_all(b"\n")?;
    temporary.as_file().sync_all()?;
    temporary.persist(path).map_err(|error| error.error)?;
    Ok(())
}

fn daily_notes_config_path(root: &Path) -> Result<PathBuf> {
    let path = root.join(DAILY_NOTES_CONFIG_PATH);
    let directory = path
        .parent()
        .ok_or("daily notes config has no parent directory")?;
    match fs::symlink_metadata(directory) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            return Err("The daily notes config directory cannot be a symlink".into());
        }
        Ok(metadata) if !metadata.is_dir() => {
            return Err("The daily notes config parent is not a directory".into());
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(path),
        Err(error) => return Err(error.into()),
        Ok(_) => {}
    }
    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            Err("The daily notes config file cannot be a symlink".into())
        }
        Ok(metadata) if !metadata.is_file() => {
            Err("The daily notes config path is not a file".into())
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(path),
        Err(error) => Err(error.into()),
        Ok(_) => Ok(path),
    }
}

fn zk_prefixer_config_path(root: &Path) -> Result<PathBuf> {
    let path = root.join(ZK_PREFIXER_CONFIG_PATH);
    let directory = path
        .parent()
        .ok_or("ZK Prefixer config has no parent directory")?;
    match fs::symlink_metadata(directory) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            return Err("The ZK Prefixer config directory cannot be a symlink".into());
        }
        Ok(metadata) if !metadata.is_dir() => {
            return Err("The ZK Prefixer config parent is not a directory".into());
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(path),
        Err(error) => return Err(error.into()),
        Ok(_) => {}
    }
    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            Err("The ZK Prefixer config file cannot be a symlink".into())
        }
        Ok(metadata) if !metadata.is_file() => {
            Err("The ZK Prefixer config path is not a file".into())
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(path),
        Err(error) => Err(error.into()),
        Ok(_) => Ok(path),
    }
}

fn validate_templates_config(config: &TemplatesConfig) -> Result<()> {
    templates_path_components(&config.folder)?;
    Ok(())
}

fn validate_daily_notes_config(config: &DailyNotesConfig, template_folder: &str) -> Result<()> {
    if config.date_format.trim().is_empty() {
        return Err("A daily notes date format must be a non-empty file name format".into());
    }
    templates_path_components(&config.date_format)?;
    if !config.folder.is_empty() {
        templates_path_components(&config.folder)?;
    }
    if let Some(template) = &config.template {
        selected_template_components(template_folder, template)?;
    }
    Ok(())
}

fn validate_zk_prefixer_config(config: &ZkPrefixerConfig) -> Result<()> {
    if config.format.trim().is_empty() || config.format.len() > 128 {
        return Err("A ZK Prefixer format must contain 1 to 128 characters".into());
    }
    if config
        .format
        .chars()
        .any(|character| character == '/' || character == '\\' || character.is_control())
    {
        return Err(
            "A ZK Prefixer format cannot contain path separators or control characters".into(),
        );
    }
    if let Some(template) = &config.template
        && !is_template_markdown_path(template)
    {
        return Err(format!(
            "A ZK Prefixer template must be a vault-relative Markdown path: {template:?}"
        )
        .into());
    }
    Ok(())
}

fn templates_path_components(path: &str) -> Result<Vec<String>> {
    let bytes = path.as_bytes();
    let has_windows_drive_prefix =
        bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':';
    if path.contains('\\') || has_windows_drive_prefix {
        return Err(format!("A templates path must be vault-relative: {path:?}").into());
    }
    vault_path_components(path)
}

fn is_template_markdown_path(path: &str) -> bool {
    is_markdown_file(path) && templates_path_components(path).is_ok()
}

fn is_markdown_file(path: &str) -> bool {
    Path::new(path)
        .extension()
        .is_some_and(|extension| extension.eq_ignore_ascii_case("md"))
}

fn selected_template_components(folder: &str, relative_path: &str) -> Result<Vec<String>> {
    let folder_components = templates_path_components(folder)?;
    let components = templates_path_components(relative_path)?;
    if !is_markdown_file(relative_path)
        || components.len() <= folder_components.len()
        || components.get(..folder_components.len()) != Some(folder_components.as_slice())
    {
        return Err(format!("A template path must name a Markdown file under {folder:?}").into());
    }
    Ok(components)
}

fn existing_template_folder(root: &Path, components: &[String]) -> Result<Option<PathBuf>> {
    let mut path = root.to_path_buf();
    for component in components {
        path.push(component);
        match fs::symlink_metadata(&path) {
            Ok(metadata) if metadata.file_type().is_symlink() => {
                return Err(format!("A templates folder cannot be a symlink: {path:?}").into());
            }
            Ok(metadata) if !metadata.is_dir() => {
                return Err(format!("A templates folder is not a directory: {path:?}").into());
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(error.into()),
            Ok(_) => {}
        }
    }
    Ok(Some(path))
}

fn checked_template_file(root: &Path, components: &[String]) -> Result<PathBuf> {
    let mut path = root.to_path_buf();
    for (index, component) in components.iter().enumerate() {
        path.push(component);
        let metadata = fs::symlink_metadata(&path)?;
        if metadata.file_type().is_symlink() {
            return Err(format!("A template path cannot contain a symlink: {path:?}").into());
        }
        if index + 1 == components.len() {
            if !metadata.is_file() {
                return Err(format!("A template path is not a file: {path:?}").into());
            }
        } else if !metadata.is_dir() {
            return Err(format!("A template path component is not a directory: {path:?}").into());
        }
    }
    Ok(path)
}

fn write_templates_config(directory: &Path, path: PathBuf, config: &TemplatesConfig) -> Result<()> {
    let mut temporary = NamedTempFile::new_in(directory)?;
    serde_json::to_writer(&mut temporary, config)?;
    temporary.write_all(b"\n")?;
    temporary.as_file().sync_all()?;
    temporary.persist(path).map_err(|error| error.error)?;
    Ok(())
}

fn write_daily_notes_config(
    directory: &Path,
    path: PathBuf,
    config: &DailyNotesConfig,
) -> Result<()> {
    let mut temporary = NamedTempFile::new_in(directory)?;
    serde_json::to_writer(&mut temporary, config)?;
    temporary.write_all(b"\n")?;
    temporary.as_file().sync_all()?;
    temporary.persist(path).map_err(|error| error.error)?;
    Ok(())
}

fn write_zk_prefixer_config(
    directory: &Path,
    path: PathBuf,
    config: &ZkPrefixerConfig,
) -> Result<()> {
    let mut temporary = NamedTempFile::new_in(directory)?;
    serde_json::to_writer(&mut temporary, config)?;
    temporary.write_all(b"\n")?;
    temporary.as_file().sync_all()?;
    temporary.persist(path).map_err(|error| error.error)?;
    Ok(())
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
    // The title names the file, the way a note is named in Obsidian: the id is what the vault
    // keeps in the frontmatter and refers to when a name changes.
    let file_name = note_file_name(metadata.title.as_deref().unwrap_or_default())?;

    metadata.id = Some(Uuid::new_v4().to_string());
    let root = notes_path(workspace, notes_root);
    fs::create_dir_all(&root)?;
    if !root.symlink_metadata()?.is_dir() {
        return Err(format!("{} must be a directory", root.display()).into());
    }
    let mut temporary = NamedTempFile::new_in(&root)?;
    let yaml = serde_saphyr::to_string(&metadata)?;
    writeln!(
        temporary,
        "---\n{}\n---\n\n{body}",
        yaml.trim_end_matches('\n')
    )?;
    temporary.as_file().sync_all()?;
    let (path, _) = persist_named(temporary, &root, &file_name)?;
    Ok(path)
}

/// Move [temporary] into [root] as `<file_name>.md`, adding a number until nothing is there.
///
/// A note never replaces another one: the first `file_name.md` wins, the next becomes
/// `file_name 1.md`, then `file_name 2.md`, and so on. The write is still a rename of a synced
/// temporary file, so a create is either on disk whole or not at all.
fn persist_named(
    mut temporary: NamedTempFile,
    root: &Path,
    file_name: &str,
) -> Result<(PathBuf, fs::File)> {
    for attempt in 0..MAX_NAME_ATTEMPTS {
        let path = root.join(file_with_number(file_name, attempt));
        match temporary.persist_noclobber(&path) {
            Ok(file) => return Ok((path, file)),
            // The name is taken: the same temporary file asks for the next free one.
            Err(error) if error.error.kind() == std::io::ErrorKind::AlreadyExists => {
                temporary = error.file;
            }
            Err(error) => return Err(error.error.into()),
        }
    }
    Err(format!("Cannot find a free file name for {file_name:?}").into())
}

/// How many numbered spellings of one name a create or a rename will try before giving up.
const MAX_NAME_ATTEMPTS: u32 = 10_000;

/// `<name>.md` for the first attempt, `<name> 1.md`, `<name> 2.md` … for the ones after it.
fn file_with_number(name: &str, attempt: u32) -> String {
    match attempt {
        0 => format!("{name}.md"),
        number => format!("{name} {number}.md"),
    }
}

/// The file name a title asks for, or the refusal that says why no file can carry it.
///
/// The one rule `new`, `create` and `rename` share: a title that cannot name a file a note can be
/// read back from is refused here, before anything is written.
fn note_file_name(title: &str) -> Result<String> {
    let name = note_name(title).ok_or("A note title needs a letter or a number")?;
    // The indexer skips every hidden entry, so a name that starts with a dot would be a note the
    // vault writes and can never see again. A dot inside the name is part of the title.
    if name.starts_with('.') {
        return Err(format!(
            "A note title cannot begin with a dot: {name:?} names a hidden file, which the vault does not index"
        )
        .into());
    }
    Ok(name)
}

/// The longest file name, in bytes, that a title becomes.
///
/// Every platform caps one file name component at 255: 255 bytes on Linux and macOS, 255 UTF-16
/// units on Windows, which a UTF-8 name of this length never exceeds. With `.md` and a collision
/// number added, a name this long stays under every one of them.
const NAME_MAX_BYTES: usize = 200;

/// The file name a title becomes: the title itself, trimmed, with only the characters a file name
/// cannot hold dropped, and its trailing dots and spaces trimmed, capped at [`NAME_MAX_BYTES`]
/// bytes.
///
/// Case, spaces, accents and non-Latin scripts are kept exactly as they were written, the way a
/// note is named in Obsidian. `None` when nothing is left to name a file — an empty title, or one
/// made only of characters a file name cannot hold — or when what is left holds no letter and no
/// digit, so a title of `!!!` is refused instead of becoming a meaningless `!!!.md`.
fn note_name(title: &str) -> Option<String> {
    let mut name = String::with_capacity(title.len());
    for character in title.trim().chars() {
        if !forbidden_in_file_name(character) {
            name.push(character);
        }
    }
    let name = cap_name(name.trim_end_matches(['.', ' ']));
    name.chars().any(char::is_alphanumeric).then_some(name)
}

/// Whether [character] is one a file name cannot carry on Windows, macOS or Linux.
fn forbidden_in_file_name(character: char) -> bool {
    matches!(
        character,
        '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|'
    ) || character.is_control()
}

/// [name] cut to at most [`NAME_MAX_BYTES`] bytes, on a character boundary, without a trailing dot
/// or space left at the end.
fn cap_name(name: &str) -> String {
    if name.len() <= NAME_MAX_BYTES {
        return name.to_owned();
    }
    let mut end = NAME_MAX_BYTES;
    while !name.is_char_boundary(end) {
        end -= 1;
    }
    name[..end].trim_end_matches(['.', ' ']).to_owned()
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

/// The note name a link target carries, without the `#heading` or `^block` that may follow it.
fn link_name(target: &str) -> &str {
    let end = target.find(['#', '^']).unwrap_or(target.len());
    target[..end].trim()
}

/// The file name a relative path ends with, without its `.md`.
fn stem_of(relative_path: &str) -> String {
    Path::new(relative_path)
        .file_stem()
        .unwrap_or_default()
        .to_string_lossy()
        .into_owned()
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

fn unlinked_mentions_payload<'a>(graph: &'a Graph, note: &str) -> Result<Payload<'a>> {
    let target = graph.resolve(note)?;
    let terms = unlinked_mention_terms(&graph.notes[target]);
    let mut matches = graph
        .notes
        .iter()
        .enumerate()
        .filter(|(index, _)| *index != target)
        .filter_map(|(_, source)| {
            first_unlinked_mention(source.body(), &terms).map(|term| (source, term))
        })
        .collect::<Vec<_>>();
    matches.sort_by(|(left, _), (right, _)| left.relative_path.cmp(&right.relative_path));

    Ok(Payload::UnlinkedMentions(UnlinkedMentionsResponse {
        mentions: matches
            .into_iter()
            .map(|(source, term)| UnlinkedMentionJson {
                source: NoteJson::of(source),
                term,
            })
            .collect(),
        warnings: &graph.warnings,
    }))
}

fn unlinked_mention_terms(note: &Note) -> Vec<String> {
    let mut candidates = vec![note.title.clone()];
    if let Some(aliases) = note.frontmatter.get("aliases") {
        match aliases {
            Value::String(alias) => candidates.push(alias.clone()),
            Value::Array(aliases) => {
                candidates.extend(aliases.iter().filter_map(Value::as_str).map(str::to_owned))
            }
            _ => {}
        }
    }

    let mut seen = HashSet::new();
    candidates
        .into_iter()
        .map(|term| term.trim().to_owned())
        .filter(|term| !term.is_empty() && seen.insert(normalize(term)))
        .collect()
}

fn first_unlinked_mention(body: &str, terms: &[String]) -> Option<String> {
    let body = normalize(&prose_without_code_and_wikilinks(body));
    terms
        .iter()
        .enumerate()
        .filter_map(|(order, term)| {
            let normalized = normalize(term);
            phrase_position(&body, &normalized).map(|position| (position, order, term.clone()))
        })
        .min_by_key(|(position, order, _)| (*position, *order))
        .map(|(_, _, term)| term)
}

fn phrase_position(text: &str, phrase: &str) -> Option<usize> {
    if phrase.is_empty() {
        return None;
    }

    let mut cursor = 0;
    while let Some(offset) = text.get(cursor..)?.find(phrase) {
        let start = cursor + offset;
        let end = start + phrase.len();
        let preceded_by_word = text[..start]
            .chars()
            .next_back()
            .is_some_and(is_word_character);
        let followed_by_word = text[end..].chars().next().is_some_and(is_word_character);
        if !preceded_by_word && !followed_by_word {
            return Some(start);
        }
        cursor = start + text[start..].chars().next()?.len_utf8();
    }
    None
}

fn is_word_character(character: char) -> bool {
    static COMBINING_MARK: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^\p{M}$").expect("valid Unicode mark expression"));

    let mut buffer = [0; 4];
    character.is_alphanumeric()
        || character == '_'
        || COMBINING_MARK.is_match(character.encode_utf8(&mut buffer))
}

fn prose_without_code_and_wikilinks(body: &str) -> String {
    let bytes = body.as_bytes();
    let mut visible = vec![true; bytes.len()];
    let mut fence = None;
    let mut line_start = 0;

    for line in body.split_inclusive('\n') {
        let content = line.strip_suffix('\n').unwrap_or(line);
        let marker = code_fence_marker(content);
        if let Some((character, length)) = fence {
            visible[line_start..line_start + content.len()].fill(false);
            if marker.is_some_and(|(closing, closing_length, info)| {
                closing == character && closing_length >= length && info.trim().is_empty()
            }) {
                fence = None;
            }
        } else if let Some((character, length, _)) = marker {
            visible[line_start..line_start + content.len()].fill(false);
            fence = Some((character, length));
        }
        line_start += line.len();
    }

    let mut code_runs = BTreeMap::<(usize, usize), Vec<Range<usize>>>::new();
    let mut region = 0;
    let mut cursor = 0;
    while cursor < bytes.len() {
        if !visible[cursor] {
            while cursor < bytes.len() && !visible[cursor] {
                cursor += 1;
            }
            region += 1;
        } else if bytes[cursor] == b'`' {
            let start = cursor;
            while cursor < bytes.len() && visible[cursor] && bytes[cursor] == b'`' {
                cursor += 1;
            }
            code_runs
                .entry((region, cursor - start))
                .or_default()
                .push(start..cursor);
        } else {
            cursor += 1;
        }
    }
    for runs in code_runs.values() {
        for pair in runs.chunks_exact(2) {
            visible[pair[0].start..pair[1].end].fill(false);
        }
    }

    let mut line_start = 0;
    for line in body.split_inclusive('\n') {
        let content_end = line_start + line.strip_suffix('\n').unwrap_or(line).len();
        let mut cursor = line_start;
        while cursor + 1 < content_end {
            if !visible[cursor] {
                cursor += 1;
            } else if bytes[cursor] == b'[' && bytes[cursor + 1] == b'[' {
                let close = (cursor + 2..content_end.saturating_sub(1))
                    .find(|index| bytes[*index] == b']' && bytes[*index + 1] == b']');
                if let Some(close) = close {
                    visible[cursor..close + 2].fill(false);
                    cursor = close + 2;
                } else {
                    cursor += 2;
                }
            } else {
                cursor += 1;
            }
        }
        line_start += line.len();
    }

    String::from_utf8(
        bytes
            .iter()
            .enumerate()
            .map(|(index, byte)| if visible[index] { *byte } else { 0 })
            .collect(),
    )
    .expect("masking Markdown spans preserves UTF-8")
}

fn code_fence_marker(line: &str) -> Option<(u8, usize, &str)> {
    let indentation = line
        .as_bytes()
        .iter()
        .take_while(|byte| **byte == b' ')
        .count();
    if indentation > 3 {
        return None;
    }
    let content = &line[indentation..];
    let marker = *content.as_bytes().first()?;
    if marker != b'`' && marker != b'~' {
        return None;
    }
    let length = content
        .as_bytes()
        .iter()
        .take_while(|byte| **byte == marker)
        .count();
    if length < 3 {
        return None;
    }
    let info = &content[length..];
    (marker != b'`' || !info.contains('`')).then_some((marker, length, info))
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

/// [original] with the frontmatter key [key] set to [value], or removed when [value] is `None`.
///
/// The block is edited as text over the span of that one entry, never rebuilt from the model: the
/// keys the engine does not model keep their order, their comments and their spelling, the line
/// ending the file was written with stays, and the body follows untouched. A key that is not there
/// is appended to the block, and a note with no block gains the smallest one that can hold it; a
/// removal takes the entry and nothing else, so the blank lines around it stay where they were.
///
/// The rewrite is verified before it is returned: the block must read back holding [key] as
/// [value]. A block that could not carry it — a flow mapping with no entry line, say — is refused
/// with an error instead of producing a note the engine can no longer read.
pub fn set_property_source(original: &str, key: &str, value: Option<&Value>) -> Result<String> {
    let key = property_key(key)?;
    let entry = value.map(|value| yaml_entry(&key, value)).transpose()?;
    let rewritten = match split_frontmatter(original)? {
        Some(split) => {
            let block = &original[split.yaml.0..split.yaml.1];
            let line_ending = if block.contains("\r\n") { "\r\n" } else { "\n" };
            let edited = match &entry {
                Some(entry) => {
                    set_block_entry(block, &key, &entry.replace('\n', line_ending), line_ending)
                }
                None => remove_block_entry(block, &key),
            };
            let mut whole = String::with_capacity(original.len() + edited.len());
            whole.push_str(&original[..split.yaml.0]);
            whole.push_str(&edited);
            whole.push_str(&original[split.yaml.1..]);
            whole
        }
        None => match &entry {
            Some(entry) => {
                let line_ending = if original.contains("\r\n") {
                    "\r\n"
                } else {
                    "\n"
                };
                let entry = entry.replace('\n', line_ending);
                // A byte-order mark belongs at the very start of the file, so the new block is
                // written after it rather than in front of it.
                let (bom, text) = match original.strip_prefix('\u{feff}') {
                    Some(text) => ("\u{feff}", text),
                    None => ("", original),
                };
                format!(
                    "{bom}---{line_ending}{entry}{line_ending}---{line_ending}{line_ending}{text}"
                )
            }
            // Nothing to take out of a block the note never had.
            None => original.to_owned(),
        },
    };
    ensure_property_landed(&rewritten, &key, value)?;
    Ok(rewritten)
}

/// Refuse [source] unless its frontmatter block reads back holding [key] as [value], or holding no
/// such key at all when [value] is `None`.
///
/// This is the guard that lets the edit be a text edit: whatever the block does with the text that
/// was written — a duplicate key, a flow mapping that swallowed it, a value quoted into something
/// else — is caught here, before the file is touched.
fn ensure_property_landed(source: &str, key: &str, value: Option<&Value>) -> Result<()> {
    let landed = match split_frontmatter(source)? {
        Some(split) => {
            let yaml = source[split.yaml.0..split.yaml.1].replace("\r\n", "\n");
            serde_saphyr::from_str::<Option<BTreeMap<String, Value>>>(&yaml).map_err(|error| {
                format!("A property cannot be written here: this note's frontmatter block cannot carry {key:?}: {error}")
            })?
            .unwrap_or_default()
        }
        None => BTreeMap::new(),
    };
    let landed = match (landed.get(key), value) {
        (None, None) => true,
        (Some(found), Some(wanted)) => found == wanted,
        _ => false,
    };
    if !landed {
        return Err(format!(
            "A property cannot be written here: this note's frontmatter block cannot carry {key:?} unchanged"
        )
        .into());
    }
    Ok(())
}

/// The key a `set-property` request names, refused when the block could not carry it.
///
/// A key is trimmed first. It is refused when it is empty, because there is no key to write; when
/// it holds a double quote, a backslash or a control character, because the entry would have to be
/// written with escapes the engine could never find again and the next edit would append a second
/// key; and when it is `id`, because the identity a vault refers to a note by is not a property of
/// it.
fn property_key(key: &str) -> Result<String> {
    let key = key.trim();
    if key.is_empty() {
        return Err("A property needs a key".into());
    }
    if key.chars().any(char::is_control) || key.contains(['"', '\\']) {
        return Err(format!(
            "A property key cannot hold a quote, a backslash or a control character: {key:?}"
        )
        .into());
    }
    if key == "id" {
        return Err(
            "The id of a note cannot be changed from its properties: its vault refers to the note by it"
                .into(),
        );
    }
    Ok(key.to_owned())
}

/// The YAML text of one frontmatter entry, [key] and [value], without its final line ending.
///
/// Serialized by the same library the engine reads YAML with, so a value that would otherwise be
/// read back as something else — a number, a boolean, a null, a YAML 1.1 date — is written quoted.
/// That is the whole rule for what a value becomes: the JSON type the request sent is the YAML type
/// the file holds, and nothing is guessed from what the text looks like.
fn yaml_entry(key: &str, value: &Value) -> Result<String> {
    if !is_property_value(value) {
        return Err(format!(
            "A property value must be a string, a number, a boolean or a list of those: {value:?} is none of them"
        )
        .into());
    }
    let mut entry = BTreeMap::new();
    entry.insert(key, PropertyEntry(value));
    let yaml = serde_saphyr::to_string(&entry)?;
    Ok(yaml.trim_end_matches('\n').to_owned())
}

/// Whether [value] is a value a frontmatter property can hold: a scalar, or a list of them.
fn is_property_value(value: &Value) -> bool {
    match value {
        Value::Array(items) => items.iter().all(is_property_scalar),
        scalar => is_property_scalar(scalar),
    }
}

/// Whether [value] is one of the scalars a frontmatter property may hold.
fn is_property_scalar(value: &Value) -> bool {
    matches!(value, Value::String(_) | Value::Number(_) | Value::Bool(_))
}

/// One property value as YAML writes it: a scalar as itself, a list in flow style.
///
/// A list is written on one line — `[a, b]` — so an entry stays a span of consecutive lines the
/// next edit can find again without guessing where it ended. The library decides which items need
/// quoting: a comma, a bracket or a leading indicator would break the flow sequence.
struct PropertyEntry<'a>(&'a Value);

impl Serialize for PropertyEntry<'_> {
    fn serialize<S>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        match self.0 {
            Value::Array(items) => {
                let items = items.iter().map(PropertyEntry).collect::<Vec<_>>();
                serde_saphyr::FlowSeq(items).serialize(serializer)
            }
            scalar => scalar.serialize(serializer),
        }
    }
}

/// One operation of a `set-properties` request: set a key, remove a key, or rename a key.
///
/// A rename keeps the value the key holds: it is the same entry written under a new name,
/// never a set of the new key followed by an empty old one. Keys the engine does not model
/// are ordinary text in the block and take these operations exactly like the modelled ones.
#[derive(Debug)]
pub enum PropertyOp {
    Set { key: String, value: Value },
    Remove { key: String },
    Rename { from: String, to: String },
}

/// Set, remove and rename several frontmatter keys of an existing note in one atomic write,
/// preserving every other byte of the file.
///
/// Every operation is validated before any text is edited and the whole batch is verified
/// before the file is written, so a request that cannot be honoured touches nothing. A batch
/// that changes nothing — every operation a no-op — is answered as a success without writing.
/// Set, remove and rename several frontmatter keys of an existing note in one atomic write,
/// preserving every other byte of the file.
///
/// Every operation is validated before any text is edited and the whole batch is verified
/// before the file is written, so a request that cannot be honoured touches nothing. A batch
/// that changes nothing — every operation a no-op — is answered as a success without writing.
pub fn set_properties_source(original: &str, ops: &[PropertyOp]) -> Result<String> {
    // Every operation is validated and rendered before any text is touched, so a request
    // with one bad operation is refused whole.
    let prepared = ops
        .iter()
        .map(prepare_property_op)
        .collect::<std::result::Result<Vec<_>, Box<dyn Error>>>()?;
    let rewritten = match split_frontmatter(original)? {
        Some(split) => {
            let block = &original[split.yaml.0..split.yaml.1];
            let line_ending = if block.contains("\r\n") { "\r\n" } else { "\n" };
            let mut edited = block.to_owned();
            for op in &prepared {
                edited = apply_block_op(&edited, op, line_ending)?;
            }
            let mut whole = String::with_capacity(original.len() + edited.len());
            whole.push_str(&original[..split.yaml.0]);
            whole.push_str(&edited);
            whole.push_str(&original[split.yaml.1..]);
            whole
        }
        None => {
            let line_ending = if original.contains("\r\n") {
                "\r\n"
            } else {
                "\n"
            };
            let mut block = String::new();
            for op in &prepared {
                match op {
                    PreparedOp::Set { entry, .. } => {
                        block.push_str(&entry.replace('\n', line_ending));
                        block.push_str(line_ending);
                    }
                    PreparedOp::Remove { .. } => {
                        // A block the note never had holds nothing to remove.
                    }
                    PreparedOp::Rename { from, .. } => {
                        return Err(
                            format!("Cannot rename {from:?}: the note has no such key").into()
                        );
                    }
                }
            }
            if block.is_empty() {
                return Ok(original.to_owned());
            }
            // A byte-order mark belongs at the very start of the file, so the new block is
            // written after it rather than in front of it.
            let (bom, text) = match original.strip_prefix('\u{feff}') {
                Some(text) => ("\u{feff}", text),
                None => ("", original),
            };
            format!("{bom}---{line_ending}{block}---{line_ending}{line_ending}{text}")
        }
    };
    ensure_properties_landed(&rewritten, ops, &prepared)?;
    Ok(rewritten)
}

/// One [`PropertyOp`] with its key validated and its text rendered, ready to edit the block.
enum PreparedOp {
    Set {
        key: String,
        entry: String,
    },
    Remove {
        key: String,
    },
    Rename {
        from: String,
        to: String,
        key_text: String,
    },
}

fn prepare_property_op(op: &PropertyOp) -> Result<PreparedOp> {
    match op {
        PropertyOp::Set { key, value } => {
            let key = property_key(key)?;
            Ok(PreparedOp::Set {
                key: key.clone(),
                entry: block_property_entry(&key, value)?,
            })
        }
        PropertyOp::Remove { key } => Ok(PreparedOp::Remove {
            key: property_key(key)?,
        }),
        PropertyOp::Rename { from, to } => {
            let from = property_key(from)?;
            let to = property_key(to)?;
            Ok(PreparedOp::Rename {
                from,
                to: to.clone(),
                key_text: rendered_property_key(&to)?,
            })
        }
    }
}

/// The YAML text of one frontmatter entry in the style `set-properties` writes, without its
/// final line ending: a scalar after `key: `, or a block list — `key:` and one `  - item` line
/// per item — the way Obsidian writes lists.
///
/// Each item and each scalar is serialized by the same library the engine reads YAML with, so a
/// value that would otherwise be read back as something else — a number, a boolean, a null, a
/// YAML 1.1 date — is written quoted. That is the whole rule for what a value becomes: the JSON
/// type the request sent is the YAML type the file holds, and nothing is guessed from what the
/// text looks like. The one exception is an empty list, written in flow style — `key: []` —
/// because a block list with no items is what YAML reads back as a null.
fn block_property_entry(key: &str, value: &Value) -> Result<String> {
    if !is_property_value(value) {
        return Err(format!(
            "A property value must be a string, a number, a boolean or a list of those: {value:?} is none of them"
        )
        .into());
    }
    let key_text = rendered_property_key(key)?;
    match value {
        Value::Array(items) if !items.is_empty() => {
            let mut entry = format!("{key_text}:\n");
            for item in items {
                let rendered = rendered_scalar(item)?;
                let mut lines = rendered.split('\n');
                entry.push_str(&format!("  - {}\n", lines.next().unwrap_or_default()));
                // A multi-line item — a block scalar the serializer chose — keeps its body
                // two columns deeper, where it belongs under the `- ` that carries it.
                for line in lines {
                    entry.push_str(&format!("  {line}\n"));
                }
            }
            Ok(entry.trim_end_matches('\n').to_owned())
        }
        Value::Array(_) => Ok(format!("{key_text}: []")),
        scalar => {
            let rendered = rendered_scalar(scalar)?;
            Ok(format!("{key_text}: {rendered}"))
        }
    }
}

/// The YAML text the serializer writes for one scalar value, without its final line ending.
fn rendered_scalar(value: &Value) -> Result<String> {
    let mut probe = BTreeMap::new();
    probe.insert("k", PropertyEntry(value));
    let yaml = serde_saphyr::to_string(&probe)?;
    yaml.strip_prefix("k: ")
        .map(|rest| rest.trim_end_matches('\n').to_owned())
        .ok_or_else(|| "a property value could not be serialized".into())
}

/// The key [key] as an entry line writes it: plain when the block can carry it so, quoted when
/// only a quoted key reads back as [key].
fn rendered_property_key(key: &str) -> Result<String> {
    let mut probe = BTreeMap::new();
    probe.insert(key, "");
    let yaml = serde_saphyr::to_string(&probe)?;
    let line = yaml.trim_end_matches('\n');
    line.strip_suffix(": \"\"")
        .map(str::to_owned)
        .ok_or_else(|| {
            let message = format!(
                "A property key cannot be written: {key:?} is not a key the block can hold"
            );
            message.into()
        })
}

/// The byte index, within [line], of the colon that ends its top-level key, quoted or not.
fn property_key_colon(line: &str) -> Option<usize> {
    let bytes = line.as_bytes();
    let quoted_end = |start: usize, quote: u8| -> Option<usize> {
        let mut index = start;
        while index < bytes.len() {
            match bytes[index] {
                b'\\' => index += 2,
                byte if byte == quote => {
                    return line[index + 1..].find(':').map(|colon| index + 1 + colon);
                }
                _ => index += 1,
            }
        }
        None
    };
    match bytes.first() {
        Some(b'"') => quoted_end(1, b'"'),
        Some(b'\'') => quoted_end(1, b'\''),
        _ => line.find(':'),
    }
}

/// Apply one prepared operation to [block], in the line ending the block was written with.
fn apply_block_op(block: &str, op: &PreparedOp, line_ending: &str) -> Result<String> {
    match op {
        PreparedOp::Set { key, entry } => Ok(set_block_entry(
            block,
            key,
            &entry.replace('\n', line_ending),
            line_ending,
        )),
        PreparedOp::Remove { key } => Ok(remove_block_entry(block, key)),
        PreparedOp::Rename { from, to, key_text } => {
            let Some(span) = entry_span(block, from) else {
                return Err(format!("Cannot rename {from:?}: the note has no such key").into());
            };
            if entry_span(block, to).is_some() {
                return Err(format!(
                    "Cannot rename {from:?} to {to:?}: the note already has a {to:?} key"
                )
                .into());
            }
            // Only the key text of the entry's first line changes: the value bytes, the
            // quoting and the line ending it was written with stay exactly as they were.
            let line_end = block[span.start..]
                .find('\n')
                .map(|index| span.start + index + 1)
                .unwrap_or(span.end);
            let line = &block[span.start..line_end];
            let colon = property_key_colon(line).ok_or_else(|| {
                format!("Cannot rename {from:?}: the entry line cannot carry {to:?} as its key")
            })?;
            let mut renamed = String::with_capacity(block.len() + key_text.len());
            renamed.push_str(&block[..span.start]);
            renamed.push_str(key_text);
            renamed.push_str(&line[colon..]);
            renamed.push_str(&block[line_end..]);
            Ok(renamed)
        }
    }
}

/// Refuse [source] unless its frontmatter block reads back with every operation applied: each
/// set key holding its value, each removed key gone, and each renamed key absent under its old
/// name and present under the new one.
///
/// This is the guard that lets the batch be a text edit: whatever the block does with the text
/// that was written — a flow mapping that swallowed it, a value quoted into something else — is
/// caught here, before the file is touched.
fn ensure_properties_landed(
    source: &str,
    ops: &[PropertyOp],
    prepared: &[PreparedOp],
) -> Result<()> {
    let landed = match split_frontmatter(source)? {
        Some(split) => {
            let yaml = source[split.yaml.0..split.yaml.1].replace("\r\n", "\n");
            serde_saphyr::from_str::<Option<BTreeMap<String, Value>>>(&yaml)
                .map_err(|error| {
                    format!(
                        "Properties cannot be written here: this note's frontmatter block cannot carry them: {error}"
                    )
                })?
                .unwrap_or_default()
        }
        None => BTreeMap::new(),
    };
    let refuse = |key: &str| {
        format!(
            "A property cannot be written here: this note's frontmatter block cannot carry {key:?} unchanged"
        )
    };
    for (op, prepared) in ops.iter().zip(prepared) {
        match (op, prepared) {
            (PropertyOp::Set { value, .. }, PreparedOp::Set { key, .. }) => {
                if landed.get(key.as_str()) != Some(value) {
                    return Err(refuse(key).into());
                }
            }
            (PropertyOp::Remove { .. }, PreparedOp::Remove { key }) => {
                if landed.contains_key(key.as_str()) {
                    return Err(refuse(key).into());
                }
            }
            (PropertyOp::Rename { .. }, PreparedOp::Rename { from, to, .. }) => {
                if landed.contains_key(from.as_str()) || !landed.contains_key(to.as_str()) {
                    return Err(refuse(to).into());
                }
            }
            // Both vectors are built from the same operations, in the same order.
            _ => unreachable!("prepared operations must match the operations they came from"),
        }
    }
    Ok(())
}

/// Replace the `title` of an existing note, preserving every other byte of the file.
pub fn set_title(note_path: &Path, title: &str) -> Result<()> {
    let original = fs::read_to_string(note_path)?;
    let rewritten = set_title_source(&original, title)?;
    write_atomically(note_path, &rewritten)
}

/// [original] with its `title` entry replaced, or added at the end of its block when it has none.
///
/// The block is edited as text instead of being rebuilt from the model: the keys the engine does
/// not model keep their order and their spelling, and so does the line ending the file was written
/// with. A note without a block gains the smallest one that can hold the title, and its text
/// follows untouched.
pub fn set_title_source(original: &str, title: &str) -> Result<String> {
    let entry = yaml_title(title)?;
    Ok(match split_frontmatter(original)? {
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
    })
}

/// [source] with its `title` entry set to [title], and `None` when it has no such entry.
///
/// A note without a `title` key is named by its file name, which is exactly what a rename moves: a
/// key it never had is not invented for it.
fn retitle(source: &str, title: &str) -> Result<Option<String>> {
    let has_title = match split_frontmatter(source)? {
        Some(split) => block_has_title(&source[split.yaml.0..split.yaml.1]),
        None => false,
    };
    if !has_title {
        return Ok(None);
    }
    set_title_source(source, title).map(Some)
}

/// Whether a frontmatter block carries a top-level `title` key.
fn block_has_title(block: &str) -> bool {
    entry_span(block, "title").is_some()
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
fn replace_title_entry(block: &str, entry: &str, line_ending: &str) -> String {
    replace_entry(block, entry_span(block, "title"), entry, line_ending)
}

/// [block] with its top-level entry for [key] replaced by [entry], or [entry] appended when the
/// block has none, keeping every other line exactly as it was.
fn set_block_entry(block: &str, key: &str, entry: &str, line_ending: &str) -> String {
    replace_entry(block, entry_span(block, key), entry, line_ending)
}

/// [block] without its top-level entry for [key], and without nothing else.
fn remove_block_entry(block: &str, key: &str) -> String {
    let Some(span) = entry_span(block, key) else {
        return block.to_owned();
    };
    let mut removed = String::with_capacity(block.len());
    removed.push_str(&block[..span.start]);
    removed.push_str(&block[span.end..]);
    removed
}

/// [block] with the entry at [span] replaced by [entry], or [entry] appended at the end when there
/// is no such entry.
fn replace_entry(
    block: &str,
    span: Option<Range<usize>>,
    entry: &str,
    line_ending: &str,
) -> String {
    match span {
        Some(span) => {
            let mut replaced = String::with_capacity(block.len() + entry.len());
            replaced.push_str(&block[..span.start]);
            replaced.push_str(entry);
            replaced.push_str(line_ending);
            replaced.push_str(&block[span.end..]);
            replaced
        }
        None => {
            let mut appended = String::with_capacity(block.len() + entry.len() + line_ending.len());
            appended.push_str(block);
            appended.push_str(entry);
            appended.push_str(line_ending);
            appended
        }
    }
}

/// The byte span of the top-level frontmatter entry named [key] in [block], or `None` when the
/// block has no such entry.
///
/// An entry starts at a line with no indentation whose key is [key], quoted or not, and runs until
/// the next top-level key, keeping the blank lines that follow it. An indented line, and a block
/// sequence item at column zero, belong to the entry above them, so a block scalar or a list under
/// any key is never cut in half.
fn entry_span(block: &str, key: &str) -> Option<Range<usize>> {
    let mut offset = 0;
    let mut start = None;
    let mut end = None;
    // The first blank line after the entry begins, so the blank lines before the next key stay.
    let mut trailing_blank = None;
    for line in block.split_inclusive('\n') {
        let text = line.trim_end_matches(['\r', '\n']);
        let blank = text.trim().is_empty();
        let nested = text.starts_with(' ') || text.starts_with('\t') || is_sequence_item(text);
        let top_level = !blank && !nested;
        if start.is_some() {
            if blank {
                trailing_blank.get_or_insert(offset);
            } else if top_level {
                end = Some(trailing_blank.unwrap_or(offset));
                break;
            } else {
                // A nested line is the value of the entry being replaced, however many lines.
                trailing_blank = None;
            }
        } else if top_level && entry_key(text) == Some(key) {
            start = Some(offset);
        }
        offset += line.len();
    }
    let end = end.or_else(|| start.map(|_| trailing_blank.unwrap_or(block.len())))?;
    Some(start?..end)
}

/// Whether [line] is a block sequence item: `- value`, or a lone `-`.
fn is_sequence_item(line: &str) -> bool {
    line == "-" || line.starts_with("- ") || line.starts_with("-\t")
}

/// The key [line] names as a top-level frontmatter entry, unquoted, or `None` when it names none.
///
/// A quoted key ends at its own closing quote, so a key that holds a colon — the one kind that is
/// always written quoted — is still found the next time it is edited.
fn entry_key(line: &str) -> Option<&str> {
    if let Some(after) = line.strip_prefix('"') {
        let mut escaped = false;
        for (index, character) in after.char_indices() {
            if escaped {
                escaped = false;
                continue;
            }
            match character {
                '\\' => escaped = true,
                '"' => return quoted_key_end(&after[..index], &after[index + 1..]),
                _ => {}
            }
        }
        return None;
    }
    if let Some(after) = line.strip_prefix('\'') {
        // A single-quoted key carries its own quote by doubling it.
        let mut index = 0;
        while index < after.len() {
            if after.as_bytes()[index] == b'\'' {
                if after.as_bytes().get(index + 1) == Some(&b'\'') {
                    index += 2;
                    continue;
                }
                return quoted_key_end(&after[..index], &after[index + 1..]);
            }
            index += 1;
        }
        return None;
    }
    let (raw, _) = line.split_once(':')?;
    let raw = raw.trim();
    (!raw.is_empty()).then_some(raw)
}

/// The key [key] a quoted line names, when [rest] — what follows its closing quote — is the colon
/// that separates a key from its value.
fn quoted_key_end<'a>(key: &'a str, rest: &str) -> Option<&'a str> {
    rest.trim_start().starts_with(':').then_some(key)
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

/// [source] with the name of every `[[...]]` reference [rewrite] answers for, and nothing else
/// touched.
///
/// What is replaced is the name inside the brackets, so an alias (`[[a|b]]`), a heading (`[[a#b]]`),
/// a block (`[[a^b]]`) and every other byte of the file — frontmatter keys, line endings, body
/// formatting — stay exactly as they were. References are found in the body, skipping the code
/// fences and the inline code the graph itself skips, and in the `relations` targets of the
/// frontmatter. `None` when no reference changed, so an untouched note is never rewritten.
fn rewrite_references(
    source: &str,
    mut rewrite: impl FnMut(&str) -> Option<String>,
) -> Option<String> {
    let split = split_frontmatter(source).ok().flatten();
    let mut edits: Vec<(Range<usize>, String)> = Vec::new();
    if let Some(split) = &split {
        if let Some(relations) = relations_span(source, split) {
            for span in wikilink_name_spans(&source[relations.clone()]) {
                let start = relations.start + span.start;
                if let Some(name) = rewrite(&source[start..relations.start + span.end]) {
                    edits.push((start..relations.start + span.end, name));
                }
            }
        }
    }
    let body = split.as_ref().map_or(0, |split| split.body);
    for span in body_link_spans(&source[body..]) {
        let start = body + span.start;
        if let Some(name) = rewrite(&source[start..body + span.end]) {
            edits.push((start..body + span.end, name));
        }
    }
    if edits.is_empty() {
        return None;
    }
    Some(apply_edits(source, edits))
}

/// [source] with [edits] applied in order, every byte they do not cover kept as it was.
fn apply_edits(source: &str, mut edits: Vec<(Range<usize>, String)>) -> String {
    edits.sort_by_key(|(range, _)| range.start);
    let mut rewritten = String::with_capacity(source.len());
    let mut cursor = 0;
    for (range, replacement) in edits {
        if range.start < cursor || range.end > source.len() {
            continue;
        }
        rewritten.push_str(&source[cursor..range.start]);
        rewritten.push_str(&replacement);
        cursor = range.end;
    }
    rewritten.push_str(&source[cursor..]);
    rewritten
}

/// The byte range of the `relations` value inside the block [split] describes.
///
/// The value starts at the key's own line, so a flow sequence on that line is included, and runs to
/// the next top-level key. Keys are read as `key:` at column zero, quoted or not.
fn relations_span(source: &str, split: &Split) -> Option<Range<usize>> {
    let block = &source[split.yaml.0..split.yaml.1];
    let mut offset = 0;
    let mut start = None;
    for line in block.split_inclusive('\n') {
        let text = line.trim_end_matches(['\r', '\n']);
        let top_level = !text.starts_with(' ') && !text.starts_with('\t');
        match start {
            Some(start) => {
                if top_level && top_level_key(text).is_some() {
                    return Some(start..split.yaml.0 + offset);
                }
            }
            None => {
                if top_level && top_level_key(text) == Some("relations") {
                    start = Some(split.yaml.0 + offset);
                }
            }
        }
        offset += line.len();
    }
    start.map(|start| start..split.yaml.1)
}

/// The name a top-level frontmatter line names, quoted or not, or `None` for a line that is not one.
fn top_level_key(line: &str) -> Option<&str> {
    let (key, _) = line.split_once(':')?;
    let key = key.trim();
    if key.is_empty() || key.contains(['[', ']', '{', '}']) {
        return None;
    }
    Some(key.trim_matches(['\'', '"']))
}

/// Where the name of each `[[...]]` sits in [text], alias, heading and block left out.
fn wikilink_name_spans(text: &str) -> Vec<Range<usize>> {
    let mut spans = Vec::new();
    let mut cursor = 0;
    while let Some(found) = text[cursor..].find("[[") {
        let after = cursor + found + 2;
        let Some(close) = text[after..].find("]]") else {
            break;
        };
        let inner = &text[after..after + close];
        let end = inner.find(['|', '#', '^']).unwrap_or(inner.len());
        let name = inner[..end].trim();
        if !name.is_empty() && !name.contains(['[', ']']) {
            let lead = inner[..end].len() - inner[..end].trim_start().len();
            spans.push(after + lead..after + lead + name.len());
        }
        cursor = after + close + 2;
    }
    spans
}

/// Where the name of each `[[...]]` in [body] sits, skipping the code the graph skips.
///
/// The fences and the inline code excluded here are the same ones [`body_links`] excludes, so a
/// reference inside a code sample is never rewritten.
fn body_link_spans(body: &str) -> Vec<Range<usize>> {
    let mut spans = Vec::new();
    let mut fenced = false;
    let mut offset = 0;
    for line in body.split_inclusive('\n') {
        let trimmed = line.trim_start();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            fenced = !fenced;
            offset += line.len();
            continue;
        }
        if !fenced {
            for segment in code_free_segments(line) {
                for span in wikilink_name_spans(&line[segment.clone()]) {
                    spans.push(
                        offset + segment.start + span.start..offset + segment.start + span.end,
                    );
                }
            }
        }
        offset += line.len();
    }
    spans
}

/// The ranges of [line] that are not inline code, as `split('`')` writes them.
fn code_free_segments(line: &str) -> Vec<Range<usize>> {
    let mut segments = Vec::new();
    let mut start = 0;
    let mut code = false;
    for (index, byte) in line.bytes().enumerate() {
        if byte != b'`' {
            continue;
        }
        if code {
            code = false;
            start = index + 1;
        } else {
            if index > start {
                segments.push(start..index);
            }
            code = true;
        }
    }
    if !code && line.len() > start {
        segments.push(start..line.len());
    }
    segments
}

/// The payload of a `rename`: the note as it now reads, where its file moved from, and every note
/// whose references were rewritten to the new name.
pub fn rename_payload<'a>(graph: &'a Graph, note: &'a Note, renamed: &'a Renamed) -> Payload<'a> {
    Payload::Rename(RenameResponse {
        note: NoteJson::of(note),
        source: &note.source,
        links: &note.links,
        frontmatter: &note.frontmatter,
        previous_path: &renamed.previous_path,
        rewritten: renamed.rewritten.len(),
        rewritten_paths: &renamed.rewritten,
        broken_links: renamed.broken_links,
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

/// The payload of a `tree`: the vault structure flat, folders, Markdown notes and
/// attachments sorted by path.
pub fn tree_payload<'a>(listing: &'a TreeListing, warnings: &'a [String]) -> Payload<'a> {
    Payload::Tree(TreeResponse {
        entries: listing
            .entries
            .iter()
            .map(|entry| TreeEntryJson {
                kind: match entry.kind {
                    TreeKind::Folder => "folder",
                    TreeKind::Note => "note",
                    TreeKind::File => "file",
                },
                path: &entry.path,
            })
            .collect(),
        warnings,
    })
}

/// One entry of a `snapshots` answer: its index, the instant it was taken, and the
/// operation that produced it.
#[derive(Serialize)]
pub struct SnapshotJson {
    index: usize,
    timestamp: String,
    op: String,
}

/// The answer to `snapshots`: one note's recovery history, newest first.
#[derive(Serialize)]
pub struct SnapshotsResponse<'a> {
    /// The path the note answers by, relative to the notes root.
    path: &'a str,
    snapshots: Vec<SnapshotJson>,
    warnings: &'a [String],
}

/// One snapshot of a [`Vault::snapshots`] listing, as the vault answers it.
pub struct SnapshotInfo {
    pub index: usize,
    pub timestamp: String,
    pub op: String,
}

/// What a [`Vault::snapshots`] query answers.
pub struct SnapshotListing {
    /// The path the note answers by, relative to the notes root.
    pub path: String,
    /// The snapshots, newest first, each with its index, instant and operation.
    pub snapshots: Vec<SnapshotInfo>,
}

/// What [`Vault::restore_snapshot`] restored.
pub struct Restored {
    /// The path the note has now, relative to the notes root.
    pub path: String,
}

/// The payload of a `snapshots` query: the note's recovery history, newest first.
pub fn snapshots_payload<'a>(listing: &'a SnapshotListing, warnings: &'a [String]) -> Payload<'a> {
    Payload::Snapshots(SnapshotsResponse {
        path: &listing.path,
        snapshots: listing
            .snapshots
            .iter()
            .map(|snapshot| SnapshotJson {
                index: snapshot.index,
                timestamp: snapshot.timestamp.clone(),
                op: snapshot.op.clone(),
            })
            .collect(),
        warnings,
    })
}

/// The payload of a `new-note` or a `new-folder`: what was created, relative to the notes root.
pub fn created_payload<'a>(created: &'a Created, warnings: &'a [String]) -> Payload<'a> {
    Payload::Created(CreatedResponse {
        path: &created.path,
        warnings,
    })
}

/// The payload of a `move`: where the entry went, where it was, and the references that
/// followed it.
pub fn move_payload<'a>(moved: &'a Moved, warnings: &'a [String]) -> Payload<'a> {
    Payload::Moved(MoveResponse {
        path: &moved.path,
        previous_path: &moved.previous_path,
        links_updated: moved.links_updated,
        updated_paths: &moved.updated_paths,
        warnings,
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
    GlobalSearch {
        query: String,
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
    LocalGraph {
        note: String,
        depth: usize,
        outgoing: bool,
        backlinks: bool,
        internal_links: bool,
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
    GlobalSearch(Vec<GlobalSearchHit>),
    Show(&'a Note),
    Edges(Vec<&'a Edge>),
    LocalGraph {
        nodes: Vec<(usize, usize, f32)>,
        edges: Vec<&'a Edge>,
    },
    Backlinks(Vec<&'a Edge>),
}

enum GlobalSearchFilter {
    Text(String),
    File(String),
    Path(String),
    Content(String),
    Tag(String),
    Line(String),
}

fn global_search_filters(query: &str) -> Result<Vec<GlobalSearchFilter>> {
    let mut characters = query.chars().peekable();
    let mut filters = Vec::new();
    loop {
        while characters
            .peek()
            .is_some_and(|character| character.is_whitespace())
        {
            characters.next();
        }
        if characters.peek().is_none() {
            break;
        }

        if characters.peek() == Some(&'"') {
            let value = normalize(&global_search_value(&mut characters)?);
            if value.trim().is_empty() {
                return Err("global search terms must not be empty".into());
            }
            filters.push(GlobalSearchFilter::Text(value));
            continue;
        }

        let mut operator = String::new();
        while let Some(&character) = characters.peek() {
            if character == ':' || character.is_whitespace() {
                break;
            }
            operator.push(character);
            characters.next();
        }
        if characters.peek() != Some(&':') {
            let value = normalize(&operator);
            if value.is_empty() {
                return Err("global search terms must not be empty".into());
            }
            filters.push(GlobalSearchFilter::Text(value));
            continue;
        }
        characters.next();

        let value = normalize(&global_search_value(&mut characters)?);
        if value.is_empty() {
            return Err("global search operators need a nonempty value".into());
        }
        filters.push(match operator.to_ascii_lowercase().as_str() {
            "file" => GlobalSearchFilter::File(value),
            "path" => GlobalSearchFilter::Path(value),
            "content" => GlobalSearchFilter::Content(value),
            "tag" => {
                let tag = value.trim_start_matches('#').to_owned();
                if tag.is_empty() {
                    return Err("global search tag operators need a nonempty tag".into());
                }
                GlobalSearchFilter::Tag(tag)
            }
            "line" => GlobalSearchFilter::Line(value),
            _ => GlobalSearchFilter::Text(normalize(&format!("{operator}:{value}"))),
        });
    }
    if filters.is_empty() {
        return Err("Enter a nonempty search query".into());
    }
    Ok(filters)
}

fn global_search_value(
    characters: &mut std::iter::Peekable<std::str::Chars<'_>>,
) -> Result<String> {
    let quoted = characters.peek() == Some(&'"');
    if quoted {
        characters.next();
    }
    let mut value = String::new();
    if quoted {
        let mut closed = false;
        for character in characters.by_ref() {
            if character == '"' {
                closed = true;
                break;
            }
            value.push(character);
        }
        if !closed {
            return Err("global search query has an unclosed quote".into());
        }
        if characters
            .peek()
            .is_some_and(|character| !character.is_whitespace())
        {
            return Err("quoted global search values must end before the next term".into());
        }
    } else {
        while let Some(&character) = characters.peek() {
            if character.is_whitespace() {
                break;
            }
            value.push(character);
            characters.next();
        }
    }
    Ok(value)
}

fn global_search_hits(graph: &Graph, query: &str) -> Result<Vec<GlobalSearchHit>> {
    let filters = global_search_filters(query)?;

    let mut results = Vec::new();
    for note in &graph.notes {
        let mut snippets = Vec::new();
        let mut matches = true;
        for filter in &filters {
            match filter {
                GlobalSearchFilter::Text(value) => {
                    let match_found = normalize(&note.title).contains(value)
                        || normalize(&note.relative_path).contains(value)
                        || normalize(note.body()).contains(value);
                    if !match_found {
                        matches = false;
                        break;
                    }
                    snippets.extend(search_snippets(note, value));
                }
                GlobalSearchFilter::File(value) => {
                    let filename = Path::new(&note.relative_path)
                        .file_name()
                        .and_then(|filename| filename.to_str());
                    if !filename.is_some_and(|filename| normalize(filename).contains(value)) {
                        matches = false;
                        break;
                    }
                }
                GlobalSearchFilter::Path(value) => {
                    if !normalize(&note.relative_path).contains(value) {
                        matches = false;
                        break;
                    }
                }
                GlobalSearchFilter::Content(value) => {
                    let matching_lines = search_snippets(note, value);
                    if matching_lines.is_empty() {
                        matches = false;
                        break;
                    }
                    snippets.extend(matching_lines);
                }
                GlobalSearchFilter::Tag(value) => {
                    let frontmatter_match = note
                        .metadata
                        .tags
                        .iter()
                        .any(|tag| normalize(tag.trim().trim_start_matches('#')) == *value);
                    let matching_lines = tag_snippets(note, value);
                    if !frontmatter_match && matching_lines.is_empty() {
                        matches = false;
                        break;
                    }
                    snippets.extend(matching_lines);
                }
                GlobalSearchFilter::Line(value) => {
                    let matching_lines = search_snippets(note, value);
                    if matching_lines.is_empty() {
                        matches = false;
                        break;
                    }
                    snippets.extend(matching_lines);
                }
            }
        }
        if matches {
            snippets.sort_by_key(|snippet| snippet.line);
            snippets.dedup_by_key(|snippet| snippet.line);
            snippets.truncate(3);
            results.push(GlobalSearchHit {
                title: note.title.clone(),
                path: note.relative_path.clone(),
                target_type: "note",
                snippets,
            });
        }
    }
    for path in &graph.attachments {
        let filename = Path::new(path)
            .file_name()
            .and_then(|filename| filename.to_str())
            .unwrap_or(path);
        let matches = filters.iter().all(|filter| match filter {
            GlobalSearchFilter::Text(value) | GlobalSearchFilter::File(value) => {
                normalize(filename).contains(value)
            }
            GlobalSearchFilter::Path(value) => normalize(path).contains(value),
            GlobalSearchFilter::Content(_)
            | GlobalSearchFilter::Tag(_)
            | GlobalSearchFilter::Line(_) => false,
        });
        if matches {
            results.push(GlobalSearchHit {
                title: filename.to_owned(),
                path: path.clone(),
                target_type: "attachment",
                snippets: Vec::new(),
            });
        }
    }
    results.sort_by(|left, right| left.path.cmp(&right.path));
    Ok(results)
}

fn search_snippets(note: &Note, query: &str) -> Vec<SearchSnippet> {
    let body_start_line = note.source[..note.body_range.start]
        .bytes()
        .filter(|byte| *byte == b'\n')
        .count();
    note.body()
        .lines()
        .enumerate()
        .filter(|(_, line)| normalize(line).contains(query))
        .take(3)
        .map(|(index, line)| SearchSnippet {
            line: body_start_line + index + 1,
            text: line.to_owned(),
        })
        .collect()
}

fn tag_snippets(note: &Note, query: &str) -> Vec<SearchSnippet> {
    let body_start_line = note.source[..note.body_range.start]
        .bytes()
        .filter(|byte| *byte == b'\n')
        .count();
    let mut fenced = false;
    let mut snippets = Vec::new();
    for (index, line) in note.body().lines().enumerate() {
        let trimmed = line.trim_start();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            fenced = !fenced;
            continue;
        }
        if fenced {
            continue;
        }
        let visible: String = line
            .split('`')
            .enumerate()
            .map(|(part, text)| if part % 2 == 0 { text } else { " " })
            .collect();
        if markdown_tags(&visible)
            .iter()
            .any(|tag| normalize(tag) == query)
        {
            snippets.push(SearchSnippet {
                line: body_start_line + index + 1,
                text: line.to_owned(),
            });
        }
    }
    snippets
}

fn markdown_tags(line: &str) -> Vec<String> {
    let characters: Vec<char> = line.chars().collect();
    let mut tags = Vec::new();
    let mut index = 0;
    while index < characters.len() {
        if characters[index] != '#'
            || (index > 0 && is_markdown_tag_character(characters[index - 1]))
        {
            index += 1;
            continue;
        }
        let start = index + 1;
        let mut end = start;
        while end < characters.len() && is_markdown_tag_character(characters[end]) {
            end += 1;
        }
        if end > start {
            tags.push(characters[start..end].iter().collect());
        }
        index = end.max(index + 1);
    }
    tags
}

fn is_markdown_tag_character(character: char) -> bool {
    character.is_alphanumeric() || matches!(character, '_' | '-' | '/')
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
        Query::GlobalSearch { query } => Selection::GlobalSearch(global_search_hits(graph, query)?),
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
        Query::LocalGraph {
            note,
            depth,
            outgoing,
            backlinks,
            internal_links,
        } => {
            let focus = graph.resolve(note)?;
            let (nodes, edges) =
                graph.local_neighborhood(focus, *depth, *outgoing, *backlinks, *internal_links);
            Selection::LocalGraph { nodes, edges }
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
    starred: bool,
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
            starred: note.starred,
        }
    }
}

#[derive(Serialize)]
pub struct NotesResponse<'a> {
    notes: Vec<NoteJson<'a>>,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct GlobalSearchResult<'a> {
    results: Vec<GlobalSearchHit>,
    warnings: &'a [String],
}

#[derive(Serialize)]
pub struct GlobalSearchHit {
    pub title: String,
    pub path: String,
    #[serde(rename = "type")]
    pub target_type: &'static str,
    pub snippets: Vec<SearchSnippet>,
}

#[derive(Serialize)]
pub struct SearchSnippet {
    pub line: usize,
    pub text: String,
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
pub struct LocalGraphNodeJson {
    index: usize,
    id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    note_id: Option<String>,
    path: String,
    title: String,
    kind: String,
    tags: Vec<String>,
    node_type: &'static str,
    hop: usize,
    weight: f32,
}

#[derive(Serialize)]
pub struct LocalGraphEdgeJson {
    source: usize,
    target: usize,
    predicate: String,
}

#[derive(Serialize)]
pub struct LocalGraphResponse<'a> {
    nodes: Vec<LocalGraphNodeJson>,
    edges: Vec<LocalGraphEdgeJson>,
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

#[derive(Serialize)]
pub struct UnlinkedMentionJson<'a> {
    source: NoteJson<'a>,
    term: String,
}

#[derive(Serialize)]
pub struct UnlinkedMentionsResponse<'a> {
    mentions: Vec<UnlinkedMentionJson<'a>>,
    warnings: &'a [String],
}

/// The answer to `rename`: the note as it now reads, in the `show` shape, plus where its file moved
/// from and the notes whose references were rewritten to follow it.
#[derive(Serialize)]
pub struct RenameResponse<'a> {
    #[serde(flatten)]
    note: NoteJson<'a>,
    source: &'a str,
    links: &'a [String],
    frontmatter: &'a BTreeMap<String, Value>,
    /// The path the note had before the rename, which is what a tab or an editor still names.
    previous_path: &'a str,
    /// How many other notes had their references rewritten.
    rewritten: usize,
    /// Their paths, relative to the notes root, sorted.
    rewritten_paths: &'a [String],
    /// How many notes still have a reference to the new name that does not resolve.
    broken_links: usize,
    warnings: &'a [String],
}

/// The answer to `delete` (and to `trash`): what moved, and where it landed.
///
/// For `delete` the `trashed` path is relative to the vault; for `trash` it is the
/// absolute path where the OS trash put the file, because that file left the vault.
#[derive(Serialize)]
pub struct DeleteResponse<'a> {
    path: &'a str,
    trashed: &'a str,
    warnings: &'a [String],
}

/// One entry of a `tree` answer: what it is and its vault-relative path.
#[derive(Serialize)]
pub struct TreeEntryJson<'a> {
    kind: &'a str,
    path: &'a str,
}

/// The answer to `tree`: the vault structure, flat and sorted.
#[derive(Serialize)]
pub struct TreeResponse<'a> {
    entries: Vec<TreeEntryJson<'a>>,
    warnings: &'a [String],
}

/// The answer to `new-note` and `new-folder`: what was created, relative to the notes root.
#[derive(Serialize)]
pub struct CreatedResponse<'a> {
    path: &'a str,
    warnings: &'a [String],
}

/// The answer to `move`: where the entry went, where it was, and the references that
/// followed it.
#[derive(Serialize)]
pub struct MoveResponse<'a> {
    path: &'a str,
    previous_path: &'a str,
    /// How many `[[wikilink]]` references were rewritten so they still resolve.
    links_updated: usize,
    /// The paths of the notes whose references were rewritten, sorted.
    updated_paths: &'a [String],
    warnings: &'a [String],
}

/// One node of a whole-vault picture, with the note type and tags needed to filter it.
#[derive(Serialize)]
pub struct VaultNode {
    index: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    id: Option<String>,
    path: String,
    title: String,
    kind: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    tags: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    node_type: Option<&'static str>,
    #[serde(rename = "createdAt")]
    created_at: Option<i64>,
    #[serde(rename = "modifiedAt")]
    modified_at: Option<i64>,
}

/// The whole vault as one picture: a flat graph-node list, a predicate dictionary and index triples.
///
/// No graph node is repeated. A filtered `graph` answers `{source, predicate, target}` with both nodes
/// spelled out on every edge, which over a real vault is tens of megabytes of the same titles,
/// kinds, paths and tags written once per relationship. Here a relationship is three integers and a
/// node is written once, which is what makes the whole vault reachable from a client at all.
#[derive(Serialize)]
pub struct VaultGraphResponse<'a> {
    nodes: Vec<VaultNode>,
    /// Every distinct predicate the relationships name, once each, in the order they first appear.
    predicates: Vec<String>,
    /// One triple per relationship: `[source, target, predicate]`, the ends by their slot in
    /// [Self::nodes] and the predicate by its slot in [Self::predicates].
    edges: Vec<[usize; 3]>,
    warnings: &'a [String],
}

/// One query in a `graph-query` batch, with relative note paths or a query-local error.
#[derive(Serialize)]
pub struct GraphQueryMatch {
    matches: Vec<String>,
    error: Option<String>,
}

/// The ordered results of one `graph-query` batch.
#[derive(Serialize)]
pub struct GraphQueryResponse {
    results: Vec<GraphQueryMatch>,
}

/// The whole vault's layout: where every note ended up and whether the simulation settled.
#[derive(Serialize)]
pub struct LayoutResponse {
    /// `x, y` per note, interleaved and in node order, in the unit square's own coordinates — a
    /// client maps them onto the space it draws in, because normalizing mid-run would move a
    /// picture between two chunks that have to agree.
    pub points: Vec<f32>,
    pub nodes: usize,
    /// How many iterations have run in total, including the ones earlier chunks did.
    pub offset: usize,
    /// Whether the picture reached equilibrium rather than using up its iteration budget.
    pub converged: bool,
    /// The largest move that still counts as settled, in the unit square.
    pub tolerance: f32,
    /// The largest net force on one note in the last iteration, in the unit square.
    pub movement: f32,
    pub seed: u64,
    /// How long this call's simulation took, measured around it.
    pub millis: u64,
}

impl LayoutResponse {
    /// The one line the text output of `layout` prints.
    pub fn summary(&self) -> String {
        format!(
            "{} notes, {} iterations, {} — {} ms.",
            self.nodes,
            self.offset,
            if self.converged {
                "converged"
            } else {
                "iteration budget used"
            },
            self.millis
        )
    }
}

/// Every JSON payload the CLI and the serve protocol can publish.
#[derive(Serialize)]
#[serde(untagged)]
pub enum Payload<'a> {
    Check(CheckResponse<'a>),
    Notes(NotesResponse<'a>),
    GlobalSearch(GlobalSearchResult<'a>),
    Show(ShowResponse<'a>),
    Graph(GraphResponse<'a>),
    LocalGraph(LocalGraphResponse<'a>),
    Backlinks(BacklinksResponse<'a>),
    UnlinkedMentions(UnlinkedMentionsResponse<'a>),
    Rename(RenameResponse<'a>),
    Delete(DeleteResponse<'a>),
    Tree(TreeResponse<'a>),
    Created(CreatedResponse<'a>),
    ImportMarkdown(ImportMarkdownResult),
    Moved(MoveResponse<'a>),
    Snapshots(SnapshotsResponse<'a>),
    VaultGraph(VaultGraphResponse<'a>),
    GraphQuery(GraphQueryResponse),
    Layout(LayoutResponse),
    TemplatesConfig(TemplatesConfig),
    DailyNotesConfig(DailyNotesConfig),
    ZkPrefixerConfig(ZkPrefixerConfig),
    Templates(TemplatesResponse),
    Template(TemplateResponse),
}

#[derive(Serialize)]
pub struct TemplatesResponse {
    pub templates: Vec<String>,
}

#[derive(Serialize)]
pub struct TemplateResponse {
    pub path: String,
    pub source: String,
}

/// The whole graph compactly: the graph-node list in graph order, the predicates, and the triples.
///
/// The node order is stable: notes first, then attachments, tags and unresolved references. Each
/// index in a triple means the same thing on both sides of the protocol.
pub fn vault_graph_payload(graph: &Graph) -> Payload<'_> {
    let mut nodes: Vec<VaultNode> = graph
        .notes
        .iter()
        .enumerate()
        .map(|(index, note)| VaultNode {
            index,
            id: None,
            path: note.relative_path.clone(),
            title: note.title.clone(),
            kind: note.kind.clone(),
            tags: note.metadata.tags.clone(),
            node_type: None,
            created_at: note.created_at,
            modified_at: note.modified_at,
        })
        .collect();
    let mut node_ids: BTreeSet<String> = nodes.iter().map(|node| node.path.clone()).collect();
    for path in &graph.attachments {
        nodes.push(VaultNode {
            index: nodes.len(),
            id: Some(unique_graph_node_id(
                format!("attachment:{path}"),
                &mut node_ids,
            )),
            path: path.clone(),
            title: Path::new(path)
                .file_stem()
                .and_then(|stem| stem.to_str())
                .unwrap_or(path)
                .to_owned(),
            kind: "Attachment".to_owned(),
            tags: Vec::new(),
            node_type: Some("attachment"),
            created_at: None,
            modified_at: None,
        });
    }
    let mut tag_names = BTreeMap::new();
    for note in &graph.notes {
        for tag in &note.metadata.tags {
            let tag = tag.trim().trim_start_matches('#').trim();
            if !tag.is_empty() {
                tag_names
                    .entry(normalize(tag))
                    .or_insert_with(|| tag.to_owned());
            }
        }
    }
    let mut tag_slots = BTreeMap::new();
    for (key, tag) in tag_names {
        let index = nodes.len();
        tag_slots.insert(key, index);
        nodes.push(VaultNode {
            index,
            id: Some(unique_graph_node_id(format!("tag:{tag}"), &mut node_ids)),
            path: format!("tag:{tag}"),
            title: tag.clone(),
            kind: "Tag".to_owned(),
            tags: vec![tag],
            node_type: Some("tag"),
            created_at: None,
            modified_at: None,
        });
    }
    let mut unresolved_names = BTreeMap::new();
    for note in &graph.notes {
        for name in &note.links {
            if graph.resolve_body_link(name).is_err() && graph.attachment_index(name).is_none() {
                let target = link_name(name).trim();
                if !target.is_empty() {
                    unresolved_names
                        .entry(normalize(target))
                        .or_insert_with(|| target.to_owned());
                }
            }
        }
        for relation in &note.metadata.relations {
            let target = relation.target.trim();
            if !relation.predicate.trim().is_empty()
                && !target.is_empty()
                && graph.resolve(target).is_err()
            {
                unresolved_names
                    .entry(normalize(target))
                    .or_insert_with(|| target.to_owned());
            }
        }
    }
    let mut unresolved_slots = BTreeMap::new();
    for (key, target) in unresolved_names {
        let index = nodes.len();
        unresolved_slots.insert(key, index);
        nodes.push(VaultNode {
            index,
            id: Some(unique_graph_node_id(
                format!("unresolved:{target}"),
                &mut node_ids,
            )),
            path: format!("unresolved:{target}"),
            title: target,
            kind: "Unresolved".to_owned(),
            tags: Vec::new(),
            node_type: Some("unresolved"),
            created_at: None,
            modified_at: None,
        });
    }

    let mut relationships = graph.edges.clone();
    for (source, note) in graph.notes.iter().enumerate() {
        for tag in &note.metadata.tags {
            let tag = tag.trim().trim_start_matches('#').trim();
            if let Some(&target) = tag_slots.get(&normalize(tag)) {
                relationships.insert(Edge {
                    source,
                    predicate: "TAG".to_owned(),
                    target,
                });
            }
        }
        for name in &note.links {
            if graph.resolve_body_link(name).is_ok() {
                continue;
            }
            let target = if let Some(attachment) = graph.attachment_index(name) {
                graph.notes.len() + attachment
            } else {
                let key = normalize(link_name(name));
                let Some(&target) = unresolved_slots.get(&key) else {
                    continue;
                };
                target
            };
            relationships.insert(Edge {
                source,
                predicate: "LINKS".to_owned(),
                target,
            });
        }
        for relation in &note.metadata.relations {
            if graph.resolve(&relation.target).is_ok() || relation.predicate.trim().is_empty() {
                continue;
            }
            let key = normalize(relation.target.trim());
            let Some(&target) = unresolved_slots.get(&key) else {
                continue;
            };
            relationships.insert(Edge {
                source,
                predicate: relation.predicate.trim().to_uppercase(),
                target,
            });
        }
    }

    let mut slots: BTreeMap<String, usize> = BTreeMap::new();
    let mut predicates: Vec<String> = Vec::new();
    let mut edges = Vec::with_capacity(relationships.len());
    for edge in relationships {
        let slot = match slots.get(&edge.predicate) {
            Some(slot) => *slot,
            None => {
                let slot = predicates.len();
                slots.insert(edge.predicate.clone(), slot);
                predicates.push(edge.predicate);
                slot
            }
        };
        edges.push([edge.source, edge.target, slot]);
    }
    Payload::VaultGraph(VaultGraphResponse {
        nodes,
        predicates,
        edges,
        warnings: &graph.warnings,
    })
}

struct LocalGraphSyntheticNode {
    id: String,
    path: String,
    title: String,
    kind: &'static str,
    tags: Vec<String>,
    node_type: &'static str,
    hop: usize,
    weight: f32,
}

fn insert_local_synthetic_node(
    nodes: &mut BTreeMap<String, LocalGraphSyntheticNode>,
    key: String,
    node: LocalGraphSyntheticNode,
) {
    if nodes
        .get(&key)
        .is_none_or(|existing| node.hop < existing.hop)
    {
        nodes.insert(key, node);
    }
}

fn append_local_synthetic_nodes(
    nodes: &mut Vec<LocalGraphNodeJson>,
    node_ids: &mut BTreeSet<String>,
    synthetics: BTreeMap<String, LocalGraphSyntheticNode>,
) -> BTreeMap<String, usize> {
    synthetics
        .into_iter()
        .map(|(key, mut node)| {
            let index = nodes.len();
            node.id = unique_graph_node_id(node.id, node_ids);
            nodes.push(LocalGraphNodeJson {
                index,
                id: node.id,
                note_id: None,
                path: node.path,
                title: node.title,
                kind: node.kind.to_owned(),
                tags: node.tags,
                node_type: node.node_type,
                hop: node.hop,
                weight: node.weight,
            });
            (key, index)
        })
        .collect()
}

fn local_graph_payload<'a>(
    graph: &'a Graph,
    note_nodes: Vec<(usize, usize, f32)>,
    note_edges: Vec<&'a Edge>,
) -> LocalGraphResponse<'a> {
    let mut nodes = Vec::with_capacity(note_nodes.len());
    let mut note_slots = BTreeMap::new();
    let mut node_ids = BTreeSet::new();
    for (graph_index, hop, weight) in &note_nodes {
        let note = &graph.notes[*graph_index];
        let index = nodes.len();
        let id = format!("path:{}", note.relative_path);
        node_ids.insert(id.clone());
        note_slots.insert(*graph_index, index);
        nodes.push(LocalGraphNodeJson {
            index,
            id,
            note_id: note.metadata.id.clone(),
            path: note.relative_path.clone(),
            title: note.title.clone(),
            kind: note.kind.clone(),
            tags: note.metadata.tags.clone(),
            node_type: "note",
            hop: *hop,
            weight: *weight,
        });
    }

    let mut attachments = BTreeMap::new();
    let mut tags = BTreeMap::new();
    let mut unresolved = BTreeMap::new();
    for (graph_index, hop, weight) in &note_nodes {
        let note = &graph.notes[*graph_index];
        for tag in &note.metadata.tags {
            let title = tag.trim().trim_start_matches('#').trim();
            if !title.is_empty() {
                let path = format!("tag:{title}");
                insert_local_synthetic_node(
                    &mut tags,
                    normalize(title),
                    LocalGraphSyntheticNode {
                        id: path.clone(),
                        path,
                        title: title.to_owned(),
                        kind: "Tag",
                        tags: vec![title.to_owned()],
                        node_type: "tag",
                        hop: *hop,
                        weight: *weight,
                    },
                );
            }
        }
        for name in &note.links {
            if graph.resolve_body_link(name).is_ok() {
                continue;
            }
            if let Some(attachment_index) = graph.attachment_index(name) {
                let path = graph.attachments[attachment_index].clone();
                let title = Path::new(&path)
                    .file_stem()
                    .and_then(|stem| stem.to_str())
                    .unwrap_or(&path)
                    .to_owned();
                insert_local_synthetic_node(
                    &mut attachments,
                    normalize(&path),
                    LocalGraphSyntheticNode {
                        id: format!("attachment:{path}"),
                        path,
                        title,
                        kind: "Attachment",
                        tags: Vec::new(),
                        node_type: "attachment",
                        hop: *hop,
                        weight: *weight,
                    },
                );
            } else {
                let title = link_name(name).trim();
                if !title.is_empty() {
                    let path = format!("unresolved:{title}");
                    insert_local_synthetic_node(
                        &mut unresolved,
                        normalize(title),
                        LocalGraphSyntheticNode {
                            id: path.clone(),
                            path,
                            title: title.to_owned(),
                            kind: "Unresolved",
                            tags: Vec::new(),
                            node_type: "unresolved",
                            hop: *hop,
                            weight: *weight,
                        },
                    );
                }
            }
        }
        for relation in &note.metadata.relations {
            let title = relation.target.trim();
            if relation.predicate.trim().is_empty()
                || title.is_empty()
                || graph.resolve(title).is_ok()
            {
                continue;
            }
            let path = format!("unresolved:{title}");
            insert_local_synthetic_node(
                &mut unresolved,
                normalize(title),
                LocalGraphSyntheticNode {
                    id: path.clone(),
                    path,
                    title: title.to_owned(),
                    kind: "Unresolved",
                    tags: Vec::new(),
                    node_type: "unresolved",
                    hop: *hop,
                    weight: *weight,
                },
            );
        }
    }

    let attachment_slots = append_local_synthetic_nodes(&mut nodes, &mut node_ids, attachments);
    let tag_slots = append_local_synthetic_nodes(&mut nodes, &mut node_ids, tags);
    let unresolved_slots = append_local_synthetic_nodes(&mut nodes, &mut node_ids, unresolved);

    let mut relationships = BTreeSet::new();
    for edge in note_edges {
        let source = note_slots[&edge.source];
        let target = note_slots[&edge.target];
        relationships.insert((source, edge.predicate.clone(), target));
    }
    for (graph_index, _, _) in &note_nodes {
        let source = note_slots[graph_index];
        let note = &graph.notes[*graph_index];
        for tag in &note.metadata.tags {
            let title = tag.trim().trim_start_matches('#').trim();
            if let Some(&target) = tag_slots.get(&normalize(title)) {
                relationships.insert((source, "TAG".to_owned(), target));
            }
        }
        for name in &note.links {
            if graph.resolve_body_link(name).is_ok() {
                continue;
            }
            if let Some(attachment_index) = graph.attachment_index(name) {
                let key = normalize(&graph.attachments[attachment_index]);
                if let Some(&target) = attachment_slots.get(&key) {
                    relationships.insert((source, "LINKS".to_owned(), target));
                }
            } else {
                let key = normalize(link_name(name).trim());
                if let Some(&target) = unresolved_slots.get(&key) {
                    relationships.insert((source, "LINKS".to_owned(), target));
                }
            }
        }
        for relation in &note.metadata.relations {
            let title = relation.target.trim();
            if relation.predicate.trim().is_empty()
                || title.is_empty()
                || graph.resolve(title).is_ok()
            {
                continue;
            }
            if let Some(&target) = unresolved_slots.get(&normalize(title)) {
                relationships.insert((source, relation.predicate.trim().to_uppercase(), target));
            }
        }
    }

    LocalGraphResponse {
        nodes,
        edges: relationships
            .into_iter()
            .map(|(source, predicate, target)| LocalGraphEdgeJson {
                source,
                target,
                predicate,
            })
            .collect(),
        warnings: &graph.warnings,
    }
}

fn graph_query_payload(graph: &Graph, queries: &[String]) -> Payload<'static> {
    let results = queries
        .iter()
        .map(|query| match GraphQuery::parse(query) {
            Ok(query) => {
                let mut matches = graph
                    .notes
                    .iter()
                    .filter(|note| query.matches(note))
                    .map(|note| note.relative_path.clone())
                    .collect::<Vec<_>>();
                matches.sort();
                GraphQueryMatch {
                    matches,
                    error: None,
                }
            }
            Err(error) => GraphQueryMatch {
                matches: Vec::new(),
                error: Some(error),
            },
        })
        .collect();
    Payload::GraphQuery(GraphQueryResponse { results })
}

enum GraphQuery {
    Path(String),
    Tag(String),
    Line(String),
    Literal(String),
    Regex(Regex),
    LineRegex(Regex),
}

impl GraphQuery {
    fn parse(query: &str) -> std::result::Result<Self, String> {
        let query = query.trim();
        if let Some(pattern) = query
            .strip_prefix("line:/")
            .and_then(|query| query.strip_suffix('/'))
        {
            return Regex::new(pattern)
                .map(Self::LineRegex)
                .map_err(|error| error.to_string());
        }
        if let Some(pattern) = query
            .strip_prefix('/')
            .and_then(|query| query.strip_suffix('/'))
        {
            return Regex::new(pattern)
                .map(Self::Regex)
                .map_err(|error| error.to_string());
        }
        if let Some(query) = query.strip_prefix("path:") {
            return Ok(Self::Path(query.trim().to_owned()));
        }
        if let Some(query) = query.strip_prefix("tag:") {
            return Ok(Self::Tag(query.trim().to_owned()));
        }
        if let Some(query) = query.strip_prefix("line:") {
            return Ok(Self::Line(query.trim().to_owned()));
        }
        Ok(Self::Literal(query.to_owned()))
    }

    fn matches(&self, note: &Note) -> bool {
        match self {
            Self::Path(query) => {
                contains_ignore_case(&note.relative_path, query)
                    || contains_ignore_case(&note.title, query)
            }
            Self::Tag(query) => note
                .metadata
                .tags
                .iter()
                .any(|tag| tag_contains(tag, query)),
            Self::Line(query) => note
                .body()
                .lines()
                .any(|line| contains_ignore_case(line, query)),
            Self::Literal(query) => {
                contains_ignore_case(&note.relative_path, query)
                    || contains_ignore_case(&note.title, query)
                    || contains_ignore_case(&note.source, query)
            }
            Self::Regex(regex) => {
                regex.is_match(&note.relative_path)
                    || regex.is_match(&note.title)
                    || regex.is_match(&note.source)
            }
            Self::LineRegex(regex) => note.body().lines().any(|line| regex.is_match(line)),
        }
    }
}

fn contains_ignore_case(value: &str, query: &str) -> bool {
    value.to_lowercase().contains(&query.to_lowercase())
}

fn tag_contains(tag: &str, query: &str) -> bool {
    contains_ignore_case(
        tag.trim().trim_start_matches('#').trim(),
        query.trim().trim_start_matches('#').trim(),
    )
}

fn unique_graph_node_id(preferred: String, used: &mut BTreeSet<String>) -> String {
    if used.insert(preferred.clone()) {
        return preferred;
    }
    let mut suffix = 2usize;
    loop {
        let candidate = format!("{preferred}#{suffix}");
        if used.insert(candidate.clone()) {
            return candidate;
        }
        suffix += 1;
    }
}

/// Lay the whole vault out and report it, measuring only the simulation.
pub fn layout_payload(graph: &Graph, previous: &[f32], options: LayoutOptions) -> Payload<'static> {
    let started = Instant::now();
    let report = layout::layout(graph, previous, options);
    let millis = started.elapsed().as_millis() as u64;
    Payload::Layout(LayoutResponse {
        points: report.points,
        nodes: graph.notes.len(),
        offset: report.offset,
        converged: report.converged,
        tolerance: report.tolerance,
        movement: report.movement,
        seed: options.seed,
        millis,
    })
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
        Selection::GlobalSearch(results) => Payload::GlobalSearch(GlobalSearchResult {
            results,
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
            edges: edges
                .into_iter()
                .map(|edge| edge_json(graph, edge))
                .collect(),
            warnings: &graph.warnings,
        }),
        Selection::LocalGraph { nodes, edges } => {
            Payload::LocalGraph(local_graph_payload(graph, nodes, edges))
        }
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
        Some("set-property") => return write_property(vault, request, id),
        Some("set-starred") => return write_starred(vault, request, id),
        Some("set-properties") => return write_properties(vault, request, id),
        Some("templates-config") => return templates_config_line(vault, id),
        Some("set-templates-config") => return set_templates_config_line(vault, request, id),
        Some("daily-notes-config") => return daily_notes_config_line(vault, id),
        Some("set-daily-notes-config") => {
            return set_daily_notes_config_line(vault, request, id);
        }
        Some("daily-note") => return daily_note(vault, request, id),
        Some("zk-prefixer-config") => return zk_prefixer_config_line(vault, id),
        Some("set-zk-prefixer-config") => return set_zk_prefixer_config_line(vault, request, id),
        Some("templates") => return templates_line(vault, id),
        Some("read-template") => return read_template_line(vault, request, id),
        Some("create") => return create(vault, request, id),
        Some("create-zettel") => return create_zettel_line(vault, request, id),
        Some("rename") => return rename(vault, request, id),
        Some("delete") => return delete(vault, request, id),
        Some("tree") => return tree_line(vault, id),
        Some("new-note") => return new_note_line(vault, request, id),
        Some("new-folder") => return new_folder_line(vault, request, id),
        Some("import-markdown") => return import_markdown_line(vault, request, id),
        Some("move") => return move_line(vault, request, id),
        Some("trash") => return trash_line(vault, request, id),
        Some("snapshots") => return snapshots_line(vault, request, id),
        Some("restore-snapshot") => return restore_snapshot_line(vault, request, id),
        Some("graph-all") => return vault_graph_line(vault, id),
        Some("graph-query") => return graph_query_line(vault, request, id),
        Some("unlinked-mentions") => {
            let note = required(request, "unlinked-mentions", "note")?;
            return line_with_payload(id, unlinked_mentions_payload(vault.graph(), &note)?);
        }
        Some("layout") => return layout_line(vault, request, id),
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
    vault.write_body(&relative, &body)?;
    let index = vault.graph().resolve(&note)?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// Set or remove one frontmatter key and answer with the note as it now reads, in the same shape
/// `show` produces, so a properties panel needs no follow-up request after a save.
///
/// The note is found by the path it had before the edit, because the edit may itself have changed
/// the `title` the vault knows it by.
fn write_property(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "set-property", "note")?;
    let key = required(request, "set-property", "key")?;
    let value = property_value(request)?;
    let relative = {
        let graph = vault.graph();
        let index = graph.resolve(&note)?;
        graph.notes[index].relative_path.clone()
    };
    vault.write_property(&relative, &key, value.as_ref())?;
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the note {relative} is missing from the vault"))?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// Set a note's vault-level starred state and answer with the note as it now reads.
fn write_starred(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "set-starred", "note")?;
    let starred = request
        .get("starred")
        .and_then(Value::as_bool)
        .ok_or("a set-starred request needs a boolean `starred` value")?;
    vault.set_starred(&note, starred)?;
    let graph = vault.graph();
    let index = graph.resolve(&note)?;
    show_line(graph, &graph.notes[index], id)
}

/// Set, remove and rename several frontmatter keys in one atomic write and answer with the note
/// as it now reads, in the same shape `show` produces, so a properties panel needs no follow-up
/// request after a save.
///
/// The note is found by the path it had before the edit, because the edit may itself have changed
/// the `title` the vault knows it by. Nothing is written unless every operation can be honoured:
/// the batch is validated, applied over the block as text and verified before the file changes.
fn write_properties(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "set-properties", "note")?;
    let ops = property_ops(request)?;
    let relative = {
        let graph = vault.graph();
        let index = graph.resolve(&note)?;
        graph.notes[index].relative_path.clone()
    };
    vault.write_properties(&relative, &ops)?;
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the note {relative} is missing from the vault"))?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// The operations a `set-properties` request carries, in the order the client sent them.
fn property_ops(request: &Value) -> Result<Vec<PropertyOp>> {
    let Some(ops) = request.get("ops") else {
        return Err("a set-properties request needs an \"ops\" array of operations".into());
    };
    let Value::Array(ops) = ops else {
        return Err("\"ops\" must be an array of operations".into());
    };
    ops.iter().map(property_op).collect()
}

/// One operation of a `set-properties` request: an object naming exactly one of `set`, `remove`
/// or `rename`, with the value to set or the new name beside it.
fn property_op(value: &Value) -> Result<PropertyOp> {
    let object = value
        .as_object()
        .ok_or("each set-properties operation must be a JSON object")?;
    let named = ["set", "remove", "rename"]
        .into_iter()
        .filter(|kind| object.contains_key(*kind))
        .count();
    if named != 1 {
        return Err(
            "a set-properties operation must name exactly one of \"set\", \"remove\" or \"rename\""
                .into(),
        );
    }
    if let Some(set) = object.get("set") {
        let key = set.as_str().ok_or("\"set\" must be a string key")?;
        let value = object
            .get("value")
            .ok_or("a \"set\" operation needs a \"value\"")?;
        if !is_property_value(value) {
            return Err(
                "A property value must be a string, a number, a boolean or a list of those".into(),
            );
        }
        return Ok(PropertyOp::Set {
            key: key.to_owned(),
            value: value.clone(),
        });
    }
    if let Some(remove) = object.get("remove") {
        let key = remove.as_str().ok_or("\"remove\" must be a string key")?;
        return Ok(PropertyOp::Remove {
            key: key.to_owned(),
        });
    }
    let from = object
        .get("rename")
        .and_then(Value::as_str)
        .ok_or("\"rename\" must be a string key")?;
    let to = object
        .get("to")
        .and_then(Value::as_str)
        .ok_or("a \"rename\" operation needs a string \"to\"")?;
    Ok(PropertyOp::Rename {
        from: from.to_owned(),
        to: to.to_owned(),
    })
}

/// The value a `set-property` request sets, or `None` when it removes the key.
///
/// The request names one of two things, never both: a `value` to write, or `remove: true`. A value
/// that is not a string, a number, a boolean or a list of those is refused here; what the file
/// holds is then exactly the type that was sent.
fn property_value(request: &Value) -> Result<Option<Value>> {
    let remove = match request.get("remove") {
        None | Some(Value::Null) => false,
        Some(Value::Bool(flag)) => *flag,
        Some(_) => return Err("\"remove\" must be true or false".into()),
    };
    match (request.get("value"), remove) {
        (Some(_), true) => {
            Err("a set-property request cannot set a value and remove the key at once".into())
        }
        (None, true) => Ok(None),
        (None, false) => Err("a set-property request needs a \"value\" or \"remove\": true".into()),
        (Some(Value::Null), false) => {
            Err("a property value must be a string, a number, a boolean or a list of those".into())
        }
        (Some(value), false) => Ok(Some(value.clone())),
    }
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

/// Create a Zettelkasten note with an atomic unique suffix and answer with its final title and path.
fn create_zettel_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let prefix = required(request, "create-zettel", "prefix")?;
    let body = text(request, "body")?.unwrap_or_default();
    let relative = vault.create_zettel(&prefix, &body)?;
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| {
            format!("the created Zettelkasten note {relative} is missing from the vault")
        })?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

/// Open the note for [title], creating its configured path only when no file exists there.
fn daily_note(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let title = required(request, "daily-note", "title")?;
    let date_path = text(request, "date_path")?.unwrap_or_else(|| title.clone());
    let body = text(request, "body")?.unwrap_or_default();
    let config = vault.daily_notes_config()?;
    note_file_name(&title)?;
    let mut date_components = templates_path_components(&date_path)?;
    let file_name = date_components
        .pop()
        .ok_or("A daily note date path must name a file")?;
    let mut components = if config.folder.is_empty() {
        Vec::new()
    } else {
        templates_path_components(&config.folder)?
    };
    components.append(&mut date_components);
    components.push(format!("{file_name}.md"));
    let relative = note_relative_path(&components.join("/"))?;
    let directory = ensure_daily_note_directory(&vault.root, &components[..components.len() - 1])?;
    let path = directory.join(&components[components.len() - 1]);

    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.file_type().is_symlink() => {
            return Err(format!("A daily note path cannot be a symlink: {path:?}").into());
        }
        Ok(metadata) if !metadata.is_file() => {
            return Err(format!("A daily note path is not a file: {path:?}").into());
        }
        Ok(_) => {}
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            create_daily_note_file(&path, &title, &body)?;
        }
        Err(error) => return Err(error.into()),
    }

    vault.invalidate(&relative);
    vault.refresh()?;
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the daily note {relative} is missing from the vault"))?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
}

fn ensure_daily_note_directory(root: &Path, components: &[String]) -> Result<PathBuf> {
    let root_metadata = fs::symlink_metadata(root)?;
    if root_metadata.file_type().is_symlink() || !root_metadata.is_dir() {
        return Err(format!("The notes root is not a safe directory: {root:?}").into());
    }
    let mut directory = root.to_path_buf();
    for component in components {
        directory.push(component);
        match fs::symlink_metadata(&directory) {
            Ok(metadata) if metadata.file_type().is_symlink() => {
                return Err(
                    format!("A daily notes folder cannot be a symlink: {directory:?}").into(),
                );
            }
            Ok(metadata) if !metadata.is_dir() => {
                return Err(
                    format!("A daily notes folder is not a directory: {directory:?}").into(),
                );
            }
            Ok(_) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                match fs::create_dir(&directory) {
                    Ok(()) => {}
                    Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => {}
                    Err(error) => return Err(error.into()),
                }
                let metadata = fs::symlink_metadata(&directory)?;
                if metadata.file_type().is_symlink() || !metadata.is_dir() {
                    return Err(format!(
                        "A daily notes folder is not a safe directory: {directory:?}"
                    )
                    .into());
                }
            }
            Err(error) => return Err(error.into()),
        }
    }
    Ok(directory)
}

fn create_daily_note_file(path: &Path, title: &str, body: &str) -> Result<()> {
    let parent = path.parent().ok_or("daily note has no parent directory")?;
    let mut temporary = NamedTempFile::new_in(parent)?;
    let metadata = Frontmatter {
        id: Some(Uuid::new_v4().to_string()),
        title: Some(title.to_owned()),
        kind: Some("Note".to_owned()),
        ..Default::default()
    };
    let yaml = serde_saphyr::to_string(&metadata)?;
    writeln!(
        temporary,
        "---\n{}\n---\n\n{body}",
        yaml.trim_end_matches('\n')
    )?;
    temporary.as_file().sync_all()?;
    match temporary.persist_noclobber(path) {
        Ok(_) => Ok(()),
        Err(error) if error.error.kind() == std::io::ErrorKind::AlreadyExists => Ok(()),
        Err(error) => Err(error.error.into()),
    }
}

/// Rename one note through the same path the CLI uses and answer with the note as it now reads,
/// in the `show` shape plus where its file moved from and the notes that followed it.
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
        .ok_or_else(|| {
            format!(
                "the renamed note {} is missing from the vault",
                renamed.relative_path
            )
        })?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(rename_payload(
            vault.graph(),
            &vault.graph().notes[index],
            &renamed,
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

/// Answer with the vault structure, the same payload `--json tree` publishes.
fn tree_line(vault: &mut Vault, id: &Value) -> Result<String> {
    let listing = vault.tree()?;
    line_with_payload(id, tree_payload(&listing, &vault.graph().warnings))
}

fn templates_config_line(vault: &Vault, id: &Value) -> Result<String> {
    line_with_payload(id, Payload::TemplatesConfig(vault.templates_config()?))
}

fn set_templates_config_line(vault: &Vault, request: &Value, id: &Value) -> Result<String> {
    let config = TemplatesConfig {
        folder: required(request, "set-templates-config", "folder")?,
        date_format: required(request, "set-templates-config", "date_format")?,
        time_format: required(request, "set-templates-config", "time_format")?,
    };
    vault.set_templates_config(config.clone())?;
    line_with_payload(id, Payload::TemplatesConfig(config))
}

fn daily_notes_config_line(vault: &Vault, id: &Value) -> Result<String> {
    line_with_payload(id, Payload::DailyNotesConfig(vault.daily_notes_config()?))
}

fn set_daily_notes_config_line(vault: &Vault, request: &Value, id: &Value) -> Result<String> {
    let config = DailyNotesConfig {
        folder: required(request, "set-daily-notes-config", "folder")?,
        date_format: required(request, "set-daily-notes-config", "date_format")?,
        template: text(request, "template")?,
    };
    vault.set_daily_notes_config(config.clone())?;
    line_with_payload(id, Payload::DailyNotesConfig(config))
}

fn zk_prefixer_config_line(vault: &Vault, id: &Value) -> Result<String> {
    line_with_payload(id, Payload::ZkPrefixerConfig(vault.zk_prefixer_config()?))
}

fn set_zk_prefixer_config_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let config = ZkPrefixerConfig {
        format: required(request, "set-zk-prefixer-config", "format")?,
        template: text(request, "template")?,
    };
    vault.set_zk_prefixer_config(config.clone())?;
    line_with_payload(id, Payload::ZkPrefixerConfig(config))
}

fn templates_line(vault: &Vault, id: &Value) -> Result<String> {
    line_with_payload(
        id,
        Payload::Templates(TemplatesResponse {
            templates: vault.templates()?,
        }),
    )
}

fn read_template_line(vault: &Vault, request: &Value, id: &Value) -> Result<String> {
    let path = required(request, "read-template", "path")?;
    line_with_payload(id, Payload::Template(vault.read_template(&path)?))
}

/// Create an empty Markdown note at the requested path and answer with it in the `show`
/// shape, so a client needs no follow-up request after it creates.
fn new_note_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let path = required(request, "new-note", "path")?;
    let created = vault.new_note(&path)?;
    note_line_after(vault, &created.path, id)
}

/// Create the folder at the requested path and answer with what was created.
fn new_folder_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let path = required(request, "new-folder", "path")?;
    let created = vault.new_folder(&path)?;
    line_with_payload(id, created_payload(&created, &vault.graph().warnings))
}

/// Copy Markdown files from a folder, a Markdown file or a ZIP archive into the vault.
fn import_markdown_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let source = required(request, "import-markdown", "source")?;
    let destination = request
        .get("destination")
        .and_then(Value::as_str)
        .unwrap_or("");
    let imported = vault.import_markdown(Path::new(&source), destination)?;
    line_with_payload(id, Payload::ImportMarkdown(imported))
}

/// Move the entry at the requested path and answer with where it went and where it was.
fn move_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let path = required(request, "move", "path")?;
    let new_path = required(request, "move", "new_path")?;
    let moved = vault.move_path(&path, &new_path)?;
    line_with_payload(id, move_payload(&moved, &vault.graph().warnings))
}

/// Send the entry at the requested path to the OS trash and answer where it landed.
fn trash_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let path = required(request, "trash", "path")?;
    let trashed = vault.trash_path(&path)?;
    // The same shape `delete` answers with: what moved and where it landed, with the
    // landing spot absolute, because an OS-trashed file left the vault.
    line_with_payload(id, delete_payload(vault.graph(), &trashed))
}

/// Answer with one note's recovery snapshots, newest first.
fn snapshots_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "snapshots", "note")?;
    let listing = vault.snapshots(&note)?;
    line_with_payload(id, snapshots_payload(&listing, &vault.graph().warnings))
}

/// Restore one snapshot of a note and answer with the note as it now reads, in the
/// same shape `show` produces, so a client needs no follow-up request after restoring.
fn restore_snapshot_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let note = required(request, "restore-snapshot", "note")?;
    let index = request
        .get("index")
        .and_then(Value::as_u64)
        .ok_or("a restore-snapshot request needs a non-negative integer \"index\"")?
        as usize;
    let restored = vault.restore_snapshot(&note, index)?;
    note_line_after(vault, &restored.path, id)
}

/// One successful response line carrying a payload, so no surface has to rephrase it.
fn line_with_payload(id: &Value, payload: Payload<'_>) -> Result<String> {
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(payload),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// The note as it now reads, in the same shape `show` produces, so a client that just
/// created or moved a note needs no follow-up request.
fn note_line_after(vault: &mut Vault, relative: &str, id: &Value) -> Result<String> {
    let index = vault
        .graph()
        .notes
        .iter()
        .position(|note| note.relative_path == relative)
        .ok_or_else(|| format!("the note {relative} is missing from the vault"))?;
    show_line(vault.graph(), &vault.graph().notes[index], id)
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

/// The whole graph compactly, from the vault's own snapshot.
fn vault_graph_line(vault: &mut Vault, id: &Value) -> Result<String> {
    vault.refresh()?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(vault_graph_payload(vault.graph())),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// Search the vault in request order and return paths only.
fn graph_query_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let queries = query_strings(request)?;
    vault.refresh()?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(graph_query_payload(vault.graph(), &queries)),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// One call of the whole-vault layout, optionally resuming from the points of the previous one.
fn layout_line(vault: &mut Vault, request: &Value, id: &Value) -> Result<String> {
    let options = layout_options(request)?;
    let previous = points_of(request)?;
    vault.refresh()?;
    let response = ServeResponse {
        id,
        ok: true,
        result: Some(layout_payload(vault.graph(), &previous, options)),
        error: None,
    };
    Ok(serde_json::to_string(&response)?)
}

/// The layout knobs of one request, each one optional and defaulted exactly as the CLI defaults it.
fn layout_options(request: &Value) -> Result<LayoutOptions> {
    let mut options = LayoutOptions::default();
    if let Some(seed) = request.get("seed") {
        options.seed = seed
            .as_u64()
            .ok_or("\"seed\" must be a non-negative integer")?;
    }
    if let Some(iterations) = request.get("iterations") {
        options.iterations = count(iterations, "iterations")?;
    }
    if let Some(budget) = request.get("budget") {
        options.budget = count(budget, "budget")?;
    }
    if let Some(offset) = request.get("offset") {
        options.offset = count(offset, "offset")?;
    }
    if let Some(tolerance) = request.get("tolerance") {
        options.tolerance = tolerance.as_f64().ok_or("\"tolerance\" must be a number")? as f32;
    }
    Ok(options)
}

/// A non-negative whole number, refused with the field's own name when it is anything else.
fn count(value: &Value, name: &str) -> Result<usize> {
    match value.as_u64() {
        Some(number) if number <= usize::MAX as u64 => Ok(number as usize),
        _ => Err(format!("\"{name}\" must be a non-negative integer").into()),
    }
}

/// The points a resumed layout starts from: `x, y` per note, or empty for a fresh run.
fn points_of(request: &Value) -> Result<Vec<f32>> {
    let points = match request.get("points") {
        None | Some(Value::Null) => return Ok(Vec::new()),
        Some(Value::Array(values)) => values,
        Some(_) => return Err("\"points\" must be an array of numbers".into()),
    };
    if points.len() % 2 != 0 {
        return Err("\"points\" must hold two numbers per note".into());
    }
    let mut read = Vec::with_capacity(points.len());
    for point in points {
        let value = point
            .as_f64()
            .ok_or("\"points\" must be an array of numbers")?;
        read.push(value as f32);
    }
    Ok(read)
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
        "global-search" => Query::GlobalSearch {
            query: required(request, "global-search", "query")?,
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
        "local-graph" => Query::LocalGraph {
            note: required(request, "local-graph", "note")?,
            depth: local_graph_depth(request)?,
            outgoing: boolean(request, "outgoing", true)?,
            backlinks: boolean(request, "backlinks", true)?,
            internal_links: boolean(request, "internal_links", false)?,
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

fn local_graph_depth(request: &Value) -> Result<usize> {
    let depth = match request.get("depth") {
        None | Some(Value::Null) => 1,
        Some(value) => count(value, "depth")?,
    };
    if !(1..=5).contains(&depth) {
        return Err("\"depth\" must be between 1 and 5".into());
    }
    Ok(depth)
}

fn boolean(request: &Value, name: &str, default: bool) -> Result<bool> {
    match request.get(name) {
        None | Some(Value::Null) => Ok(default),
        Some(Value::Bool(value)) => Ok(*value),
        Some(_) => Err(format!("\"{name}\" must be a boolean").into()),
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

fn query_strings(request: &Value) -> Result<Vec<String>> {
    let Some(Value::Array(queries)) = request.get("queries") else {
        return Err("\"queries\" must be an array of strings".into());
    };
    queries
        .iter()
        .map(|query| {
            query
                .as_str()
                .map(str::to_owned)
                .ok_or_else(|| "\"queries\" must be an array of strings".into())
        })
        .collect()
}

fn required(request: &Value, command: &str, name: &str) -> Result<String> {
    text(request, name)?
        .ok_or_else(|| format!("a {command} request needs a string \"{name}\"").into())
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
    fn free_note_path_skips_case_insensitive_note_name_collisions() {
        let dir = tempdir().unwrap();
        let source = "---\ntitle: Kotlin\n---\n\nLenguaje.\n";
        note(dir.path(), "kotlin.md", source);
        let graph = Graph::build(
            vec![Note::parse("kotlin.md".into(), source.into()).unwrap()],
            Vec::new(),
            Vec::new(),
        );

        assert_eq!(
            free_note_path(dir.path(), &graph, "alpine.md", "Kotlin").unwrap(),
            "Kotlin 1.md"
        );
        assert_eq!(
            free_note_path(dir.path(), &graph, "kotlin.md", "Kotlin").unwrap(),
            "Kotlin.md"
        );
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
        for escape in [
            "../outside.md",
            "a/../../outside.md",
            "/etc/passwd",
            "",
            ".",
        ] {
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
        assert_eq!(body_links(body), vec!["Kotlin", "Spring Boot", "kotlin"]);
    }

    #[test]
    fn a_title_becomes_a_file_name_as_it_was_written() {
        // Case, spaces and accents are what the title was: nothing is folded or lowercased.
        assert_eq!(note_file_name("Kotlin JVM").unwrap(), "Kotlin JVM");
        assert_eq!(
            note_file_name("Reunión de Equipo").unwrap(),
            "Reunión de Equipo"
        );
        assert_eq!(note_file_name("Ring of Æsir").unwrap(), "Ring of Æsir");
        // Only the ends are trimmed; the spacing inside is exactly what the title asked for.
        assert_eq!(
            note_file_name("  Dos  espacios  ").unwrap(),
            "Dos  espacios"
        );
        // Every character a file name cannot hold is dropped, and nothing else is touched.
        assert_eq!(
            note_file_name("A/B\\C:D*E?F\"G<H>I|J").unwrap(),
            "ABCDEFGHIJ"
        );
        assert_eq!(
            note_file_name("Diseño Ágil: café & código / 2024").unwrap(),
            "Diseño Ágil café & código  2024"
        );
        assert_eq!(note_file_name("Tab\there").unwrap(), "Tabhere");
        // A trailing dot or space is not part of a name on every platform, so it is trimmed.
        assert_eq!(note_file_name("Cierre.").unwrap(), "Cierre");
        assert_eq!(note_file_name("Cierre . . ").unwrap(), "Cierre");
        // A non-Latin title keeps its own script.
        assert_eq!(note_file_name("日本語のノート").unwrap(), "日本語のノート");
        assert_eq!(note_file_name("ملاحظة").unwrap(), "ملاحظة");
        // A dot inside the name is part of the title; only one at the front is refused.
        assert_eq!(note_file_name("Kotlin 1.8").unwrap(), "Kotlin 1.8");
        assert_eq!(note_file_name("v1.2 notas").unwrap(), "v1.2 notas");
        assert_eq!(
            note_file_name(".NET").err().unwrap().to_string(),
            "A note title cannot begin with a dot: \".NET\" names a hidden file, which the vault does not index"
        );
        // Dropping the escape before the dot leaves the same hidden name, and is refused alike.
        assert!(note_file_name("/.NET").is_err());
        // Nothing nameable is still refused, never written as `-.md`.
        assert_eq!(
            note_file_name("").err().unwrap().to_string(),
            "A note title needs a letter or a number"
        );
        assert!(note_file_name("   ").is_err());
        assert!(note_file_name("???").is_err());
        assert!(note_file_name("!!! ?? --").is_err());
    }

    #[test]
    fn a_long_title_is_capped_in_bytes_without_splitting_a_character() {
        // The cap counts the bytes every filesystem limits, so a long name stays writable.
        let plain = note_file_name(&"a".repeat(500)).unwrap();
        assert_eq!(plain.len(), NAME_MAX_BYTES);
        // A cap that lands inside a multi-byte character steps back to its boundary.
        let accented = note_file_name(&"é".repeat(200)).unwrap();
        assert_eq!(accented.len(), NAME_MAX_BYTES);
        assert_eq!(accented.chars().count(), NAME_MAX_BYTES / 2);
        // A cap that lands on a trailing dot trims it instead of ending the name with one.
        let dotted = note_file_name(&format!("{}.tail", "a".repeat(NAME_MAX_BYTES - 1))).unwrap();
        assert_eq!(dotted.len(), NAME_MAX_BYTES - 1);
        assert!(!dotted.ends_with('.'));
    }

    #[test]
    fn a_taken_name_is_numbered_after_the_name_it_never_replaces() {
        assert_eq!(file_with_number("Note", 0), "Note.md");
        assert_eq!(file_with_number("Note", 1), "Note 1.md");
        assert_eq!(file_with_number("Note", 2), "Note 2.md");
    }

    #[test]
    fn references_are_rewritten_where_the_graph_reads_them_and_nowhere_else() {
        let source = "---\ntitle: Cortex\nrelations:\n  - predicate: USES\n    target: \"[[Old]]\"\n---\n\n\
                      Usa [[Old]] y \u{60}[[Old]]\u{60} y [[Old|alias]] y [[Old#H]] y [[Old^b]].\n\n\
                      \u{60}\u{60}\u{60}md\n[[Old]]\n\u{60}\u{60}\u{60}\n";
        let rewritten =
            rewrite_references(source, |name| (name == "Old").then(|| "new".to_owned())).unwrap();
        assert_eq!(
            rewritten,
            "---\ntitle: Cortex\nrelations:\n  - predicate: USES\n    target: \"[[new]]\"\n---\n\n\
             Usa [[new]] y \u{60}[[Old]]\u{60} y [[new|alias]] y [[new#H]] y [[new^b]].\n\n\
             \u{60}\u{60}\u{60}md\n[[Old]]\n\u{60}\u{60}\u{60}\n"
        );
        // A note with nothing to rewrite is not rewritten at all.
        assert!(rewrite_references("Sin enlaces.\n", |_| Some("x".to_owned())).is_none());
    }

    #[test]
    fn a_reference_keeps_the_shape_it_was_written_in() {
        assert_eq!(reference_after_rename("Old", "new-name"), "new-name");
        assert_eq!(
            reference_after_rename("notes/old", "new-name"),
            "notes/new-name"
        );
        assert_eq!(
            reference_after_rename("notes/old.md", "new-name"),
            "notes/new-name.md"
        );
        assert_eq!(reference_after_rename("a/b/old.md", "n"), "a/b/n.md");
    }

    #[test]
    fn a_moved_reference_keeps_the_shape_it_was_written_in() {
        assert_eq!(
            reference_after_move("langs/kotlin", "langs/kotlin.md", "languages/kotlin.md").unwrap(),
            "languages/kotlin"
        );
        assert_eq!(
            reference_after_move("langs/kotlin.md", "langs/kotlin.md", "languages/kotlin.md")
                .unwrap(),
            "languages/kotlin.md"
        );
        // A bare stem follows the stem, wherever the note went.
        assert_eq!(
            reference_after_move("kotlin", "langs/kotlin.md", "languages/kotlin-jvm.md").unwrap(),
            "kotlin-jvm"
        );
        // A name the move did not change — the title, or the same stem on a folder move —
        // has nothing to rewrite.
        assert_eq!(
            reference_after_move("kotlin", "langs/kotlin.md", "languages/kotlin.md"),
            None
        );
        // A name that never named the note by a path or a stem is not touched. Matching is
        // the normalized one the graph itself resolves with, so `Kotlin` names the stem
        // `kotlin` exactly as `[[Kotlin]]` resolves today.
        assert_eq!(
            reference_after_move("spring", "langs/kotlin.md", "languages/kotlin.md"),
            None
        );
    }

    #[test]
    fn graph_all_uses_null_timestamps_when_filesystem_metadata_is_unavailable() {
        let note = Note::parse("notes/a.md".to_owned(), "Body only.\n".to_owned()).unwrap();
        let graph = Graph::build(vec![note], Vec::new(), Vec::new());
        let response = match vault_graph_payload(&graph) {
            Payload::VaultGraph(response) => response,
            _ => unreachable!(),
        };
        let payload = serde_json::to_value(response).unwrap();

        assert!(payload["nodes"][0]["createdAt"].is_null());
        assert!(payload["nodes"][0]["modifiedAt"].is_null());
    }
}
