# Instructions for Coding Agents

Onyx is a Kotlin Multiplatform app (`androidApp`, `iosApp`, `desktopApp`) over a Rust engine (`engine/`) that
turns a Markdown vault into a queryable graph. Hosts speak a line/JSON protocol to the engine: desktop spawns
`onyx serve`, Android reaches it over JNI, iOS uses native SwiftUI over the shared logic modules.

## Toolchains

- Kotlin: the [Kotlin Toolchain](https://kotlin-toolchain.org/) through the `./kotlin` wrapper.
  Run `./kotlin --help`, or `./kotlin <command> --help` for command options.
- Rust: Cargo with `--manifest-path engine/Cargo.toml`, run from the repo root.
- `./kotlin check` runs only the built-in `tests` check — there is no Kotlin lint/format gate. CI gates Rust with
  `cargo fmt --check` and `cargo clippy`.

## Engine binary is a prerequisite (easy to get wrong)

- The engine artifact is `engine/target/release/onyx`, produced only by `cargo build --release`.
- JVM end-to-end tests (`sharedLogic/test@jvm/*EndToEndJvmTest.kt`) and opening a vault in the desktop app launch a
  real `onyx serve` subprocess, so build it first:
  `cargo build --release --locked --manifest-path engine/Cargo.toml`.
- `locateOnyxBinary` resolves `ONYX_BIN`, then `engine/target/release/onyx`, then `engine/target/debug/onyx`, walking
  up from the working directory. A stale `release` binary shadows a fresh `debug` one — rebuild release.
- Editing `engine/src` without rebuilding leaves an older protocol: the desktop UI then loses fields/panels instead of
  erroring. Rebuild, or run `bash tools/build-engine.sh` (host + mobile artifacts).

## Commands

- Build: `./kotlin build` (all) or `./kotlin build --platform jvm` (what CI runs).
- Run: `./kotlin run -m desktopApp`, `./kotlin run -m androidApp`, `./kotlin run -m iosApp`.
- Test all: `./kotlin test`. Fast/CI-parity loop: `./kotlin test --platform jvm`.
- Single module: `./kotlin test -m <module>`. Single test/class: `--include-test <FQN>` or `--include-classes '<pattern>'`.
- Rust checks (from repo root): `cargo fmt --manifest-path engine/Cargo.toml -- --check`,
  `cargo clippy --locked --manifest-path engine/Cargo.toml --all-targets`,
  `cargo test --locked --manifest-path engine/Cargo.toml`.
- Engine demo: `cd engine && cargo build --locked && ./target/debug/onyx -w examples/profile-tailors --notes-root notes check`.

## Mobile native engine

- `bash tools/build-engine.sh` cross-compiles for Android (copies `libonyx_cli.so` to
  `androidApp/jniLibs/arm64-v8a/`, gitignored) and iOS archives, then verifies the exported symbols. Run it before
  `./kotlin build -m androidApp`; a stale copy fails at runtime as `UnsatisfiedLinkError`.
- The CLI is behind the `cli` Cargo feature; mobile builds use `--no-default-features`.
- Android ships only `arm64-v8a` (`minSdk 26`; the engine needs a real filesystem, not content URIs).

## Module boundaries (keep them clean)

- `sharedLogic/` — engine client, wire protocol, Markdown model. Compose-free; iOS links it via Kotlin/Native.
- `sharedUI/` — the single Compose screen used by desktop and Android (jvm+android only). iOS does not link it.
- `graphModel/` — Compose-free graph geometry/maths; linked by `graphCanvas` and iOS.
- `graphCanvas/` — Compose renderer over `graphModel` (jvm+android only).
- Hosts: `desktopApp/` spawns `onyx serve`; `androidApp/` uses JNI (no subprocess); `iosApp/` is SwiftUI over
  `sharedLogic` + `graphModel`.
- Rule: never add a Compose/UI/`graphCanvas` dependency to `sharedLogic` or `graphModel` — it would put the Compose
  runtime in every iOS build.

## Conventions

- Source sets: `src/` common, `src@jvm/`, `src@android/`; tests mirror as `test/`, `test@jvm/`, `test@android/`.
- Commits follow conventional commits (`feat:`, `fix:`, `style:`), matching history; work lands via PRs.
- Agent config is generated: root `AGENTS.md`/`CLAUDE.md`/`GEMINI.md` are symlinks to `.agents/AGENTS.md`, and
  `.mcp.json`, `.opencode/opencode.json`, `.codex/config.toml` are gitignored. Edit `.agents/AGENTS.md` and
  `.agents/agentsync.toml`, not the generated outputs.

## UI Development

Use the Compose Hot Reload MCP server to develop and validate UI changes. It significantly shortens the feedback loop
and is much faster than running the app in an emulator or simulator.
It provides tools for interacting with the app, capturing screenshots, and inspecting the composable semantic tree.
Run `./kotlin compose-hot-reload-mcp-server --help` to learn how to configure the MCP server.
Prefer headless mode when available.
To use MCP server make sure that the app is running in `--compose-hot-reload` mode. Use `./kotlin run --help` to learn
more.

Before making any changes in the UI code, start the app first in the background
(`./kotlin run -m <compose-hot-reloadable-module> --compose-hot-reload`), then immediately call the MCP `status` tool.
Repeat `status` until it reports `connected: true` (the first build can take minutes). `status` is the only readiness
signal: do NOT tail/grep the run log or write sleep loops. If startup fails, check `lastError` in `status` and the MCP
`get_logs` tool.

Once connected, edit the UI and apply changes with MCP `reload` (or `await_reload` if `buildContinuous: true`).

## Further reading

- `engine/README.md` — engine CLI, JSON protocol, `graph`/`graph-all`/`layout` semantics.
- `design/README.md` — the shared screen, the host-services contract, and the layout breakpoints.
- `docs/adr/0001-graph-rendering.md` — why the graph renderer is internal (no third-party lib).

<!-- agentsync:agent-config-layout:start -->
## Agent config layout

`.agents/` is the canonical source for shared instructions, skills, and commands in this project.

- Instructions: `.agents/AGENTS.md` is the canonical instructions file, and these `symlink` targets reflect it directly in `CLAUDE.md`, `.github/copilot-instructions.md`, `GEMINI.md`, `AGENTS.md`, `AGENTS.md`.

- Skills: `.agents/skills/` is the canonical skills directory.
  - `.claude/skills` reflects `.agents/skills/` directly because this target uses `symlink`.
  - `.codex/skills` reflects `.agents/skills/` directly because this target uses `symlink`.
  - `.gemini/skills` reflects `.agents/skills/` directly because this target uses `symlink`.
  - `.opencode/skills` reflects `.agents/skills/` directly because this target uses `symlink`.

- Commands: `.agents/commands/` is the canonical commands directory, `agentsync apply` populates command entries into `.claude/commands`, `.gemini/commands`, `.opencode/command`, `.zcode/commands`, and `agentsync status` validates those destinations as managed container directories rather than requiring the destination path itself to be a symlink.

<!-- agentsync:agent-config-layout:end -->
