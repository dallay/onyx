//! C ABI surface for hosts that cannot spawn a process, such as iOS and Android.
//!
//! The desktop client talks to the engine through `serve` over pipes. A mobile host has
//! no such luxury, so this module exposes the same engine through plain C symbols that a
//! Kotlin/Native cinterop or a Swift bridging header can call directly.

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::path::Path;

use crate::Graph;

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

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CString;

    fn call(path: &str) -> String {
        let raw = CString::new(path).unwrap();
        let pointer = unsafe { onyx_summarize(raw.as_ptr()) };
        assert!(!pointer.is_null());
        let text = unsafe { CStr::from_ptr(pointer) }.to_string_lossy().into_owned();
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
        let text = unsafe { CStr::from_ptr(pointer) }.to_string_lossy().into_owned();
        unsafe { onyx_string_free(pointer) };
        assert!(text.contains("null"), "{text}");
    }

    #[test]
    fn freeing_null_is_harmless() {
        unsafe { onyx_string_free(std::ptr::null_mut()) };
    }
}
