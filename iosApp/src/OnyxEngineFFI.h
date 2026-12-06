/*
 * The engine's C ABI, as the iOS host links it.
 *
 * `engine/src/ffi.rs` exports these symbols from the static library in
 * `engine/target/aarch64-apple-ios{,-sim}/release/libonyx_cli.a`, and `engine/README.md`
 * documents the contract this header mirrors:
 *
 *  - `onyx_session_open` never returns null. A path it cannot read, or a notes root that is
 *    missing or not a directory, comes back as an `ok: false` line on every exchange, so the
 *    host reads the reason from the protocol instead of branching on a null handle.
 *  - `onyx_session_exchange` returns an owned, NUL-terminated line that the caller releases
 *    with `onyx_string_free`. It never returns null and never frees the handle.
 *  - `onyx_session_close` accepts null and tolerates a second call on the same handle.
 */

#ifndef ONYX_ENGINE_FFI_H
#define ONYX_ENGINE_FFI_H

#ifdef __cplusplus
extern "C" {
#endif

/** An opaque protocol session. The host holds the pointer, never the memory behind it. */
typedef struct OnyxSession OnyxSession;

/** Opens a session over `workspace`, indexing `notes_root` relative to it. */
OnyxSession *onyx_session_open(const char *workspace, const char *notes_root);

/** Answers one request line with one response line, in the `onyx serve` protocol. */
char *onyx_session_exchange(OnyxSession *session, const char *line);

/** Releases a session handle. Accepts null and tolerates a second call. */
void onyx_session_close(OnyxSession *session);

/** Releases a string returned by this library. Accepts null. */
void onyx_string_free(char *value);

/** Summarises the vault at `vault` as `{notes, relationships, warnings}`. */
char *onyx_summarize(const char *vault);

#ifdef __cplusplus
}
#endif

#endif /* ONYX_ENGINE_FFI_H */
