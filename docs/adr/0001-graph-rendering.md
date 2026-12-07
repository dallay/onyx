# ADR 0001 — Graph rendering: ours, for now

Status: accepted
Date: 2026-12-06

## Context

The graph view needs to scale from a local neighbourhood of a dozen notes to a whole vault of
roughly 13,000 notes and 17,000 edges. Third-party candidates were researched and the findings are
recorded here so the decision can be revisited with evidence instead of memory.

## Candidates, as verified

Data checked against the repositories and Maven Central on 2026-12-06, not taken from READMEs.

| Candidate | Licence | Reality check | Verdict |
| --- | --- | --- | --- |
| [KmpGraphine](https://github.com/KarpiLabs/kmp-graphine) | Apache 2.0 | Canvas-based, 1000+ node demo. **2 stars, 0 forks, 29 open issues, 1 contributor, created 2026-08-11, 3 releases, all August.** | Right architecture, no maturity. Not a foundation. |
| [Kuiver](https://github.com/justdeko/kuiver) | Apache 2.0 | All targets, beta, no dependencies beyond Compose. **Nodes and edges are composables.** | Right maturity, wrong architecture: one composable per element cannot carry a dense graph. |
| [egraph-rs](https://github.com/likr/egraph-rs) | MIT | ForceAtlas2, Barnes-Hut, Yifan Hu. 6.0 is a release candidate. | The strong long-term option, for the Rust core. Not yet evaluated first-hand. |
| [forceatlas2](https://docs.rs/forceatlas2/latest/) | AGPL-3.0 | ForceAtlas2 with Barnes-Hut. | Licence rules it out for distribution. |
| [sigma.js](https://www.sigmajs.org/) | MIT | WebGL, tens of thousands of elements. | Reference for technique only; a web layer is out of scope by constraint. |
| [wgpu](https://wgpu.rs/) | MIT / Apache 2.0 | GPU rendering. | Only if Compose Canvas fails measured targets. |

## Decision

No third-party graph dependency for now. The renderer is an internal module of this repository,
`graphCanvas`, with no knowledge of the domain: it receives nodes, edges, positions and a styling
function, and reports activation and hover. Layout stays outside it, so renderer and layout can be
replaced independently.

## Why

The project already has a working Canvas renderer with a deterministic layout measured at 15–23 µs
for ten neighbours, and its model is covered by tests. Replacing working, owned code with a
four-month-old single-author project inverts the risk: the flagship feature would depend on someone
else's issue tracker.

The two candidates also fail in opposite directions — the one with a suitable rendering model has no
adoption, and the one with adoption is architected per-element — which is evidence that the space is
not settled enough to bet the feature on.

## Conditions to revisit

Revisit this decision only with measurements, not with opinions:

1. Once the whole-vault graph exists, benchmark `graphCanvas` at 1,000, 5,000 and 15,000 nodes on a
   release build, recording frame time P95, memory and CPU.
2. If simulation, not drawing, is the bottleneck, evaluate `egraph-rs` in the Rust core behind the
   existing FFI boundary rather than adding a Kotlin UI dependency.
3. Adopt a Compose library only if it demonstrably beats those numbers and passes a maintenance
   review: more than one contributor, releases in the last six months, and a licence compatible with
   distribution.
4. If Canvas cannot meet frame targets even after culling, batching and semantic zoom, evaluate a GPU
   renderer, keeping it behind the same `graphCanvas` boundary.

## Consequences

- The drawing code lives in this repository and must be maintained here.
- The boundary costs one adapter in the desktop app and one generic type set.
- Adopting a library later is a swap behind a boundary, not a rewrite of the app.
