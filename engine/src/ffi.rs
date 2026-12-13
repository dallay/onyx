//! C ABI surface for hosts that cannot spawn a process, such as iOS and Android.
//!
//! The desktop client talks to the engine through `serve` over pipes. A mobile host has
//! no such luxury, so this module exposes the same engine through plain C symbols that a
//! Kotlin/Native cinterop or a Swift bridging header can call directly.
//!
//! [`onyx_summarize`] answers one summary of a vault. The opaque handle returned by
//! [`onyx_session_open`] answers the whole newline-delimited protocol `onyx serve` speaks,
//! so a host gets the same dispatcher in-process instead of a subprocess.
//!
//! # Ownership
//!
//! * `onyx_summarize` returns an owned NUL-terminated string that the caller releases with
//!   `onyx_string_free`. It never returns null: a failure is `{"error": "..."}`.
//! * `onyx_session_open` returns an owned handle that the caller releases with
//!   `onyx_session_close`. It never returns null: when a path cannot be read or the notes
//!   root is invalid, the handle reports the reason through the protocol on every
//!   exchange, so a host never has to branch on a null pointer before it can say what
//!   went wrong.
//! * `onyx_session_exchange` returns an owned NUL-terminated response line that the caller
//!   releases with `onyx_string_free`. It never returns null and never takes ownership of
//!   the handle.
//! * `onyx_session_close` accepts null and tolerates a second call on the same handle. The
//!   handle is a key into a table the module owns, not a pointer to memory the caller can
//!   reach: closing it drops the session, a second close finds nothing, and an exchange on
//!   a closed handle answers a protocol error instead of reading freed memory. Handles are
//!   never reused, so a stale handle can never reach a session opened later.
//! * Exchanges on one handle are serialized, and closing a handle while another thread is
//!   exchanging it is safe: the running exchange keeps the session alive until it answers.
//!
//! No panic crosses the boundary: every entry point turns a panic into a JSON error.

use std::collections::BTreeMap;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic::{self, AssertUnwindSafe};
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};

use crate::{Graph, Session, failure_line};

/// Summarise a vault as a JSON object: note count, relationship count and warning count.
///
/// Returns an owned NUL-terminated string that the caller must release with
/// `onyx_string_free`. Never returns null: a failure is reported as `{"error": "..."}`.
///
/// # Safety
///
/// `vault` must be a valid NUL-terminated C string, or null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn onyx_summarize(vault: *const c_char) -> *mut c_char {
    let summary = summarize(vault);
    // A payload containing an interior NUL cannot be represented; fall back to an error.
    match CString::new(summary) {
        Ok(value) => value.into_raw(),
        Err(_) => CString::new(r#"{"error":"summary contained a NUL byte"}"#)
            .expect("the fallback literal has no NUL")
            .into_raw(),
    }
}

/// Release a string returned by this module.
///
/// # Safety
///
/// `value` must come from this module and must not be used afterwards, or be null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn onyx_string_free(value: *mut c_char) {
    if !value.is_null() {
        drop(unsafe { CString::from_raw(value) });
    }
}

fn summarize(vault: *const c_char) -> String {
    if vault.is_null() {
        return error_json("vault path is null");
    }
    let path = match unsafe { CStr::from_ptr(vault) }.to_str() {
        Ok(path) => path,
        Err(_) => return error_json("vault path is not UTF-8"),
    };
    match Graph::load_at(Path::new(path), Path::new(".")) {
        Ok(graph) => format!(
            r#"{{"notes":{},"relationships":{},"warnings":{}}}"#,
            graph.notes.len(),
            graph.edges.len(),
            graph.warnings.len()
        ),
        Err(error) => error_json(&error.to_string()),
    }
}

fn error_json(message: &str) -> String {
    format!(r#"{{"error":{}}}"#, json_string(message))
}

fn json_string(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('"');
    for character in text.chars() {
        match character {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            other if (other as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", other as u32));
            }
            other => out.push(other),
        }
    }
    out.push('"');
    out
}

/// An opaque protocol session for a host that cannot spawn `onyx serve`.
///
/// The handle names a [`Session`] this module keeps, or the message explaining why it could
/// not be opened: a failed open still returns a handle, so the host reads the reason from
/// the protocol instead of branching on a null pointer. The caller never dereferences the
/// handle, and nothing here needs it to point at memory.
pub struct OnyxSession {
    /// Kept private and never constructed: the type exists to make the handle opaque.
    _opaque: (),
}

/// The state behind one handle: a session, or the reason it could not be opened.
type State = std::result::Result<Session, String>;

/// The open handles, keyed by the value the foreign caller holds.
///
/// A session is shared so an exchange that is still running survives a close on another
/// thread, and the key counter below is never reset, so a stale handle addresses nothing.
static OPEN_SESSIONS: Mutex<BTreeMap<usize, Arc<Mutex<State>>>> = Mutex::new(BTreeMap::new());

/// Issues the handle keys. Starting at 1 keeps `0` out of the address space of handles.
static NEXT_HANDLE: AtomicUsize = AtomicUsize::new(1);

/// The message a panic at the boundary is reported with.
const PANIC: &str = "the engine panicked";

fn open_sessions() -> MutexGuard<'static, BTreeMap<usize, Arc<Mutex<State>>>> {
    OPEN_SESSIONS
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Run `body`, reporting a panic as an error instead of unwinding across the boundary.
fn guarded<T>(body: impl FnOnce() -> T) -> std::result::Result<T, ()> {
    panic::catch_unwind(AssertUnwindSafe(body)).map_err(|_| ())
}

/// Open a protocol session over `workspace`, indexing its `notes_root`.
///
/// Returns an owned handle, released with `onyx_session_close`. Never returns null: when a
/// path cannot be read, or the notes root is missing or not a directory, the handle answers
/// every exchange with `{"id":null,"ok":false,"error":"..."}`.
///
/// # Safety
///
/// `workspace` and `notes_root` must be valid NUL-terminated C strings, or null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn onyx_session_open(
    workspace: *const c_char,
    notes_root: *const c_char,
) -> *mut OnyxSession {
    let paths = guarded(|| unsafe {
        Ok::<_, String>((
            read_c_string(workspace, "workspace path")?,
            read_c_string(notes_root, "notes root path")?,
        ))
    });
    match paths {
        Ok(Ok((workspace, notes_root))) => open_session(&workspace, &notes_root),
        Ok(Err(message)) => failed_session(message),
        Err(()) => failed_session(PANIC.to_owned()),
    }
}

/// Answer one request line for `session`.
///
/// Returns an owned NUL-terminated response line, released with `onyx_string_free`. It
/// never returns null and never frees the handle. A null or already-closed handle and a
/// request line that cannot be read are reported as protocol error lines.
///
/// # Safety
///
/// `session` must be a handle from `onyx_session_open` or null, and `line` a valid
/// NUL-terminated C string or null. A handle that was already closed is tolerated: it
/// answers an error line instead of reading freed memory.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn onyx_session_exchange(
    session: *mut OnyxSession,
    line: *const c_char,
) -> *mut c_char {
    let response = guarded(|| unsafe {
        match read_c_string(line, "request line") {
            Ok(line) => exchange_line(session, &line),
            Err(message) => failure_line(&message),
        }
    })
    .unwrap_or_else(|()| failure_line(PANIC));
    owned(response)
}

/// Release a session handle.
///
/// Accepts null and tolerates a second call on the same handle: the handle is removed from
/// the table this module owns, so only the first call drops the session, and an exchange
/// that is still running keeps its own reference until it answers.
///
/// # Safety
///
/// `session` must be a handle from `onyx_session_open` or null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn onyx_session_close(session: *mut OnyxSession) {
    if session.is_null() {
        return;
    }
    let _ = guarded(|| drop(open_sessions().remove(&(session as usize))));
}

/// Open a session from paths that are already Rust strings.
fn open_session(workspace: &str, notes_root: &str) -> *mut OnyxSession {
    let opened = guarded(|| {
        Session::open(Path::new(workspace), Path::new(notes_root))
            .map_err(|error| error.to_string())
    });
    into_handle(match opened {
        Ok(inner) => inner,
        Err(()) => Err(PANIC.to_owned()),
    })
}

/// Build a handle that reports `message` on every exchange.
fn failed_session(message: String) -> *mut OnyxSession {
    into_handle(Err(message))
}

/// Take ownership of a session, remember it under a fresh key, and hand out that key.
fn into_handle(inner: State) -> *mut OnyxSession {
    let key = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    open_sessions().insert(key, Arc::new(Mutex::new(inner)));
    std::ptr::without_provenance_mut(key)
}

/// One exchange on a handle that must still be open.
///
/// # Safety
///
/// `session` must be null or come from `into_handle` and not be closed.
unsafe fn exchange_line(session: *mut OnyxSession, line: &str) -> String {
    if session.is_null() {
        return failure_line("session is null");
    }
    // The extra reference keeps the session alive if another thread closes the handle while
    // this exchange runs, and the lock serializes the exchanges on one handle.
    let state = open_sessions().get(&(session as usize)).cloned();
    let Some(state) = state else {
        return failure_line("session is closed");
    };
    let mut state = state
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    match &mut *state {
        Ok(session) => session.exchange(line),
        Err(error) => failure_line(error),
    }
}

/// Read one NUL-terminated argument, or say why it cannot be read.
///
/// # Safety
///
/// `value` must be a valid NUL-terminated C string, or null.
unsafe fn read_c_string(value: *const c_char, what: &str) -> std::result::Result<String, String> {
    if value.is_null() {
        return Err(format!("{what} is null"));
    }
    match unsafe { CStr::from_ptr(value) }.to_str() {
        Ok(text) => Ok(text.to_owned()),
        Err(_) => Err(format!("{what} is not UTF-8")),
    }
}

/// Hand a response line to the caller as an owned C string.
fn owned(text: String) -> *mut c_char {
    // A payload containing an interior NUL cannot be represented; fall back to an error.
    match CString::new(text) {
        Ok(value) => value.into_raw(),
        Err(_) => CString::new(r#"{"id":null,"ok":false,"error":"response contained a NUL byte"}"#)
            .expect("the fallback literal has no NUL")
            .into_raw(),
    }
}

/// JNI entry points for the Android host.
///
/// Compiled only for Android, so the iOS staticlib never carries a `Java_` symbol. The
/// Kotlin class is `com.dallay.onyx.engine.NativeBridge`, and every entry point forwards to
/// the same session as the C ABI: the handle is the key the C ABI hands out, carried as a
/// `jlong`, so both hosts share one dispatcher.
#[cfg(target_os = "android")]
mod android {
    use super::{
        OnyxSession, PANIC, exchange_line, failed_session, failure_line, guarded, open_session,
    };
    use jni::JNIEnv;
    use jni::objects::{JClass, JString};
    use jni::sys::{jlong, jstring};

    /// `NativeBridge.open(workspace: String, notesRoot: String): Long`
    ///
    /// Returns an opaque handle, never zero: a path that cannot be read answers through
    /// the protocol, exactly like the C ABI.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_dallay_onyx_engine_NativeBridge_open(
        mut env: JNIEnv,
        _class: JClass,
        workspace: JString,
        notes_root: JString,
    ) -> jlong {
        let workspace = java_string(&mut env, &workspace, "workspace path");
        let notes_root = java_string(&mut env, &notes_root, "notes root path");
        let handle = match (workspace, notes_root) {
            (Ok(workspace), Ok(notes_root)) => open_session(&workspace, &notes_root),
            (Err(message), _) | (_, Err(message)) => failed_session(message),
        };
        handle as jlong
    }

    /// `NativeBridge.exchange(handle: Long, line: String): String`
    ///
    /// Returns one response line, or null only when the JVM refuses to allocate the string.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_dallay_onyx_engine_NativeBridge_exchange(
        mut env: JNIEnv,
        _class: JClass,
        handle: jlong,
        line: JString,
    ) -> jstring {
        let response = match java_string(&mut env, &line, "request line") {
            Ok(line) => guarded(|| unsafe { exchange_line(handle as *mut OnyxSession, &line) })
                .unwrap_or_else(|()| failure_line(PANIC)),
            Err(message) => failure_line(&message),
        };
        match env.new_string(response) {
            Ok(text) => text.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }

    /// `NativeBridge.close(handle: Long)`
    ///
    /// Accepts zero and tolerates a second call on the same handle.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_dallay_onyx_engine_NativeBridge_close(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
    ) {
        let _ = guarded(|| unsafe { super::onyx_session_close(handle as *mut OnyxSession) });
    }

    /// Read a Java string, or say why it cannot be read.
    fn java_string(
        env: &mut JNIEnv,
        value: &JString,
        what: &str,
    ) -> std::result::Result<String, String> {
        let text = env
            .get_string(value)
            .map_err(|_| format!("{what} is not a readable string"))?;
        text.to_str()
            .map(str::to_owned)
            .map_err(|_| format!("{what} is not UTF-8"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CString;

    fn call(path: &str) -> String {
        let raw = CString::new(path).unwrap();
        let pointer = unsafe { onyx_summarize(raw.as_ptr()) };
        assert!(!pointer.is_null());
        let text = unsafe { CStr::from_ptr(pointer) }
            .to_string_lossy()
            .into_owned();
        unsafe { onyx_string_free(pointer) };
        text
    }

    #[test]
    fn a_real_vault_is_summarised_through_the_c_abi() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("a.md"),
            "---\ntitle: A\n---\n\nUsa [[B]].\n",
        )
        .unwrap();
        std::fs::write(dir.path().join("b.md"), "---\ntitle: B\n---\n\nB.\n").unwrap();
        let summary = call(dir.path().to_str().unwrap());
        assert_eq!(summary, r#"{"notes":2,"relationships":1,"warnings":0}"#);
    }

    #[test]
    fn a_missing_vault_is_an_error_object_not_a_crash() {
        let summary = call("/nonexistent/onyx/vault");
        assert!(summary.starts_with(r#"{"error":"#), "{summary}");
    }

    #[test]
    fn a_null_path_is_an_error_object() {
        let pointer = unsafe { onyx_summarize(std::ptr::null()) };
        let text = unsafe { CStr::from_ptr(pointer) }
            .to_string_lossy()
            .into_owned();
        unsafe { onyx_string_free(pointer) };
        assert!(text.contains("null"), "{text}");
    }

    #[test]
    fn freeing_null_is_harmless() {
        unsafe { onyx_string_free(std::ptr::null_mut()) };
    }

    /// Open a session over `workspace`, with `notes_root` relative to it.
    fn open(workspace: &Path, notes_root: &str) -> *mut OnyxSession {
        let workspace = CString::new(workspace.to_str().unwrap()).unwrap();
        let notes_root = CString::new(notes_root).unwrap();
        let session = unsafe { onyx_session_open(workspace.as_ptr(), notes_root.as_ptr()) };
        assert!(!session.is_null(), "a failed open still returns a handle");
        session
    }

    fn exchange(session: *mut OnyxSession, line: &str) -> String {
        let line = CString::new(line).unwrap();
        let pointer = unsafe { onyx_session_exchange(session, line.as_ptr()) };
        assert!(!pointer.is_null(), "an exchange never returns null");
        let text = unsafe { CStr::from_ptr(pointer) }
            .to_string_lossy()
            .into_owned();
        unsafe { onyx_string_free(pointer) };
        text
    }

    #[test]
    fn a_session_answers_request_lines_through_the_c_abi() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("a.md"),
            "---\ntitle: A\n---\n\nUsa [[B]].\n",
        )
        .unwrap();
        std::fs::write(dir.path().join("b.md"), "---\ntitle: B\n---\n\nB.\n").unwrap();
        let session = open(dir.path(), ".");
        assert_eq!(
            exchange(session, r#"{"id":1,"cmd":"check"}"#),
            r#"{"id":1,"ok":true,"result":{"notes":2,"relationships":1,"warnings":[]}}"#
        );
        assert_eq!(
            exchange(session, r#"{"id":"dos","cmd":"show","note":"B"}"#),
            r#"{"id":"dos","ok":true,"result":{"id":null,"title":"B","kind":"Note","path":"b.md","tags":[],"starred":false,"source":"---\ntitle: B\n---\n\nB.\n","links":[],"frontmatter":{"title":"B"},"warnings":[]}}"#
        );
        unsafe { onyx_session_close(session) };
    }

    /// The C ABI is the only surface a mobile host can reach, so the field a properties panel
    /// reads is pinned here as a whole line rather than left implied by the other tests.
    #[test]
    fn the_c_abi_answers_frontmatter_keys_the_engine_does_not_model() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("note.md"),
            "---\ntitle: Alpine\nstatus: active\nauthor: Alguien\n---\n\nCuerpo.\n",
        )
        .unwrap();
        let session = open(dir.path(), ".");
        assert_eq!(
            exchange(session, r#"{"id":1,"cmd":"show","note":"Alpine"}"#),
            r#"{"id":1,"ok":true,"result":{"id":null,"title":"Alpine","kind":"Note","path":"note.md","tags":[],"starred":false,"source":"---\ntitle: Alpine\nstatus: active\nauthor: Alguien\n---\n\nCuerpo.\n","links":[],"frontmatter":{"author":"Alguien","status":"active","title":"Alpine"},"warnings":[]}}"#,
            "a key the engine does not model must reach the host inside `frontmatter`"
        );
        unsafe { onyx_session_close(session) };
    }

    #[test]
    fn a_failed_open_reports_its_error_through_the_first_exchange() {
        let session = open(Path::new("/nonexistent/onyx/vault"), ".");
        let response = exchange(session, r#"{"id":1,"cmd":"check"}"#);
        assert_eq!(
            response,
            r#"{"id":null,"ok":false,"error":"Notes root does not exist: /nonexistent/onyx/vault"}"#
        );
        // The failure is stable: the handle owns it, so it cannot answer a request.
        assert_eq!(exchange(session, r#"{"id":2,"cmd":"check"}"#), response);
        unsafe { onyx_session_close(session) };
    }

    #[test]
    fn a_notes_root_that_is_not_a_directory_is_reported_through_the_protocol() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("notes.md"), "No es un directorio.\n").unwrap();
        let session = open(dir.path(), "notes.md");
        let response = exchange(session, r#"{"id":1,"cmd":"check"}"#);
        assert!(
            response
                .starts_with(r#"{"id":null,"ok":false,"error":"Notes root is not a directory: "#),
            "{response}"
        );
        unsafe { onyx_session_close(session) };
    }

    #[test]
    fn closing_null_and_closing_twice_are_both_harmless() {
        unsafe { onyx_session_close(std::ptr::null_mut()) };
        let dir = tempfile::tempdir().unwrap();
        let session = open(dir.path(), ".");
        assert_eq!(
            exchange(session, r#"{"id":1,"cmd":"check"}"#),
            r#"{"id":1,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}"#
        );
        unsafe { onyx_session_close(session) };
        unsafe { onyx_session_close(session) };
        // A closed handle answers an error line instead of reading freed memory.
        assert_eq!(
            exchange(session, r#"{"id":2,"cmd":"check"}"#),
            r#"{"id":null,"ok":false,"error":"session is closed"}"#
        );
    }

    #[test]
    fn a_null_handle_and_an_unreadable_line_are_protocol_errors() {
        let null = exchange(std::ptr::null_mut(), r#"{"id":1,"cmd":"check"}"#);
        assert_eq!(null, r#"{"id":null,"ok":false,"error":"session is null"}"#);

        let dir = tempfile::tempdir().unwrap();
        let session = open(dir.path(), ".");
        let pointer = unsafe { onyx_session_exchange(session, std::ptr::null()) };
        let text = unsafe { CStr::from_ptr(pointer) }
            .to_string_lossy()
            .into_owned();
        unsafe { onyx_string_free(pointer) };
        assert_eq!(
            text,
            r#"{"id":null,"ok":false,"error":"request line is null"}"#
        );

        // A bad line never closes the session.
        assert!(
            exchange(session, "{not json")
                .starts_with(r#"{"id":null,"ok":false,"error":"invalid JSON request: "#)
        );
        unsafe { onyx_session_close(session) };
    }

    #[test]
    fn exchanges_on_one_handle_from_several_threads_stay_whole_lines() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("a.md"), "---\ntitle: A\n---\n\nA.\n").unwrap();
        let session = open(dir.path(), ".");
        let key = session as usize;
        std::thread::scope(|scope| {
            for _ in 0..4 {
                scope.spawn(move || {
                    for _ in 0..5 {
                        // A handle is not a memory location, so carrying it as a number is
                        // how a host that serializes it passes it between threads.
                        let response = exchange(
                            key as *mut OnyxSession,
                            r#"{"id":1,"cmd":"check"}"#,
                        );
                        assert_eq!(
                            response,
                            r#"{"id":1,"ok":true,"result":{"notes":1,"relationships":0,"warnings":[]}}"#
                        );
                    }
                });
            }
        });
        unsafe { onyx_session_close(session) };
    }

    #[test]
    fn two_sessions_hold_independent_graphs() {
        let first = tempfile::tempdir().unwrap();
        std::fs::write(first.path().join("a.md"), "---\ntitle: A\n---\n\nA.\n").unwrap();
        let second = tempfile::tempdir().unwrap();
        std::fs::write(second.path().join("a.md"), "---\ntitle: A\n---\n\nA.\n").unwrap();
        std::fs::write(second.path().join("b.md"), "---\ntitle: B\n---\n\nB.\n").unwrap();

        let one = open(first.path(), ".");
        let two = open(second.path(), ".");
        assert_eq!(
            exchange(one, r#"{"id":1,"cmd":"check"}"#),
            r#"{"id":1,"ok":true,"result":{"notes":1,"relationships":0,"warnings":[]}}"#
        );
        assert_eq!(
            exchange(two, r#"{"id":1,"cmd":"check"}"#),
            r#"{"id":1,"ok":true,"result":{"notes":2,"relationships":0,"warnings":[]}}"#
        );
        unsafe { onyx_session_close(one) };
        unsafe { onyx_session_close(two) };
    }
}
