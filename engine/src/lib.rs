mod ffi;

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::SystemTime;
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
        let (metadata, links) = match &split {
            Some(split) => {
                let yaml = source[split.yaml.0..split.yaml.1].replace("\r\n", "\n");
                let metadata =
                    serde_saphyr::from_str::<Option<Frontmatter>>(&yaml)?.unwrap_or_default();
                (metadata, body_links(&source[split.body..]))
            }
            None => (Frontmatter::default(), body_links(&source)),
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
    cache: BTreeMap<String, CachedNote>,
    graph: Graph,
    /// Warnings produced before indexing, kept to detect a change without reindexing.
    warnings: Vec<String>,
    initialized: bool,
}

impl Vault {
    pub fn new(workspace: &Path) -> Self {
        Self::at(workspace, Path::new("."))
    }

    pub fn at(workspace: &Path, notes_root: &Path) -> Self {
        Self {
            root: notes_path(workspace, notes_root),
            cache: BTreeMap::new(),
            graph: Graph::default(),
            warnings: Vec::new(),
            initialized: false,
        }
    }

    pub fn graph(&self) -> &Graph {
        &self.graph
    }

    /// The resolved notes root this vault reads from.
    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Drop one note from the cache so the next `refresh` re-reads it even when its
    /// modification time and length look unchanged. Used after a write, so a save can
    /// never answer a later request with the content it just replaced.
    pub fn invalidate(&mut self, relative_path: &str) {
        self.cache.remove(relative_path);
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
        let mut changed = !self.initialized;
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
    let parent = note_path
        .parent()
        .ok_or("note path has no parent directory")?;
    let permissions = fs::metadata(note_path)?.permissions();
    let mut temporary = NamedTempFile::new_in(parent)?;
    temporary.write_all(rewritten.as_bytes())?;
    temporary.as_file().set_permissions(permissions)?;
    temporary.as_file().sync_all()?;
    temporary.persist(note_path)?;
    Ok(())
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
