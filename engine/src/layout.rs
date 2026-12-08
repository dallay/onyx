//! The whole vault's force layout, computed once in the engine so every client draws one picture.
//!
//! The layout is a Fruchterman–Reingold simulation in a unit square: links pull their two ends
//! together, every pair of nodes within a cutoff pushes apart, a weak gravity keeps the picture in
//! frame, and a cooling schedule bounds how far one iteration may move a node.
//!
//! Three properties are part of the contract, not incidental:
//!
//! * **It is not quadratic.** Repulsion is summed only over the nodes of the nine grid cells around
//!   a node, with the cell side at least the cutoff, so each iteration is linear in the number of
//!   nodes for a picture of bounded density.
//! * **It stops.** Every call runs a fixed number of iterations at most, and returns as soon as an
//!   iteration moves no node by more than the tolerance — the picture has stopped changing. Nothing
//!   here polls a clock: the time a call took is measured for the report and never decides when to
//!   stop.
//!
//!   The cooling schedule reaches its floor at the end of the `budget`, so with the default schedule
//!   the picture settles a handful of iterations before the budget and `converged` says so; a
//!   caller who wants more refinement asks for a larger budget, and one who wants to see the budget
//!   itself used passes a tolerance of `0`.
//! * **It is deterministic.** The initial spiral comes from the seed and nothing else, the grid is
//!   filled in node order, and every force is a pure function of the positions, so the same seed and
//!   the same vault produce the same picture — which is what lets a test assert it.
//!
//! A caller that wants progress can run the layout in chunks: pass the points of the previous answer
//! back with `offset` set to how many iterations have already run, and the cooling schedule resumes
//! where it left off, so two chunks of a hundred iterations are the same picture as one run of two
//! hundred.

use crate::Graph;

/// The seed a layout uses when the request does not name one.
pub const DEFAULT_SEED: u64 = 0x9E37_79B9_7F4A_7C15;

/// How many iterations one whole-vault layout runs when the request does not say otherwise.
pub const DEFAULT_MAX_ITERATIONS: usize = 600;

/// The default tolerance: a picture whose last iteration moved no node by more than one thousandth
/// of the unit square — one pixel in a thousand-pixel pane — has stopped changing.
pub const DEFAULT_TOLERANCE: f32 = 0.001;

/// The largest iteration count a request can ask for, so a caller cannot ask for an unbounded run.
pub const MAX_ITERATIONS: usize = 5_000;

/// The largest step one iteration may take, in the unit square, before any cooling.
const START_TEMPERATURE: f32 = 0.08;

/// How strongly the picture is pulled towards its middle: a multiple of the ideal spacing per unit
/// of distance. Weak enough to leave the structure to the links, strong enough to keep a vault of
/// disconnected notes in one frame.
const GRAVITY: f32 = 0.35;

/// The cutoff of the repulsion, as a multiple of the ideal spacing between two neighbours.
const REPULSION_CELLS: f32 = 2.0;

/// How far apart two linked notes rest, as a multiple of the ideal spacing.
const REST_CELLS: f32 = 1.5;

/// How hard a link pulls at its rest length: a spring, in force per unit of length, so the pull is
/// zero when the two ends are where they belong and the layout can come to rest. A force that keeps
/// pushing at any distance — Fruchterman–Reingold's `d²/k` — never lets a long link balance, and a
/// simulation that cannot balance cannot converge.
const STIFFNESS: f32 = 1.0;

/// The closest two nodes are ever pushed apart from, as a multiple of the ideal spacing.
///
/// The repulsion is `1/d`, which without a floor is unbounded as two notes land on each other: one
/// pair on the same point would answer every later iteration with a force nobody else could match,
/// and no picture whose largest force is that pair would ever be reported as settled.
const DISTANCE_MIN_CELLS: f32 = 0.5;

/// How far from the middle a node may start, as a fraction of the unit square: a small disc, so the
/// picture expands into its shape instead of contracting out of one.
const INITIAL_RADIUS: f32 = 0.15;

/// The world a layout runs in, wider than the picture so the walls are never part of the picture.
const WORLD_MIN: f32 = -0.5;
const WORLD_MAX: f32 = 1.5;

/// What one layout call should do.
///
/// [iterations] is the work this call may do and [budget] the whole cooling horizon, so a caller
/// that runs the layout in chunks keeps one schedule: iteration `i` of `budget` always runs at the
/// same temperature, whichever call it lands in. [offset] is how many iterations have already run.
#[derive(Clone, Copy, Debug)]
pub struct LayoutOptions {
    pub seed: u64,
    pub iterations: usize,
    pub budget: usize,
    pub offset: usize,
    /// The largest distance any one node may still move and count as settled, in the unit square.
    pub tolerance: f32,
}

impl Default for LayoutOptions {
    fn default() -> Self {
        Self {
            seed: DEFAULT_SEED,
            iterations: DEFAULT_MAX_ITERATIONS,
            budget: DEFAULT_MAX_ITERATIONS,
            offset: 0,
            tolerance: DEFAULT_TOLERANCE,
        }
    }
}

/// Where the layout left every node, and how still the picture was when it stopped.
///
/// [points] is interleaved `x, y` in the unit square's own coordinates, indexed by the note's
/// position in the graph (`0` is the first note, `1` its `y`). A caller maps it onto its own space;
/// the layout does not normalize, because normalizing in the middle of a chunked run would move the
/// picture between two calls that must agree.
pub struct LayoutReport {
    pub points: Vec<f32>,
    /// How many iterations have run in total, including the ones earlier chunks did.
    pub offset: usize,
    /// Whether the picture settled rather than using up its iteration budget.
    pub converged: bool,
    /// The largest move, in the unit square, that still counts as settled.
    pub tolerance: f32,
    /// The largest distance any one node moved in the last iteration that ran, in the unit square.
    /// A value at or below [tolerance] is what [converged] means.
    pub movement: f32,
}

/// Lay the whole vault out from [previous], or from a seeded spiral when [previous] is empty.
pub fn layout(graph: &Graph, previous: &[f32], options: LayoutOptions) -> LayoutReport {
    let count = graph.notes.len();
    if count == 0 {
        return LayoutReport {
            points: Vec::new(),
            offset: 0,
            converged: true,
            tolerance: 0.0,
            movement: 0.0,
        };
    }

    let budget = options.budget.clamp(1, MAX_ITERATIONS);
    let offset = options.offset.min(budget);
    let limit = (offset + options.iterations.min(MAX_ITERATIONS)).min(budget);
    // The ideal distance between two neighbours in a unit square: the whole force model is written
    // in multiples of it, so one number sets the scale of the picture.
    let spacing = 1.0 / (count as f32).sqrt();
    let tolerance = options.tolerance.max(0.0);
    let mut points =
        if previous.len() == count * 2 && previous.iter().all(|value| value.is_finite()) {
            previous.to_vec()
        } else {
            seeded_points(count, options.seed, spacing)
        };

    let cutoff = REPULSION_CELLS * spacing;
    let span = WORLD_MAX - WORLD_MIN;
    // A cell side of at least the cutoff is what makes a 3×3 neighbourhood enough, and a whole
    // number of cells per world keeps the grid from ever being asked for a fractional column.
    let columns = ((span / cutoff).floor() as usize).max(1);
    let cells = columns * columns;
    let cell = span / columns as f32;

    let mut displacement = vec![0f32; count * 2];
    let mut order = vec![0usize; count];
    let mut cell_of = vec![0usize; count];
    let mut starts = vec![0usize; cells + 1];
    let mut cursor = vec![0usize; cells];
    let mut movement = f32::INFINITY;
    let mut converged = false;
    let mut at = offset;

    while at < limit {
        let temperature = START_TEMPERATURE * (1.0 - at as f32 / budget as f32);
        if temperature <= 0.0 {
            break;
        }

        // The spatial index: one counting sort per iteration, in node order, so the cells are filled
        // deterministically and a node's neighbours are read in one pass.
        starts.fill(0);
        for index in 0..count {
            let bucket = cell_index(points[index * 2], points[index * 2 + 1], columns, cell);
            cell_of[index] = bucket;
            starts[bucket + 1] += 1;
        }
        for bucket in 0..cells {
            starts[bucket + 1] += starts[bucket];
        }
        cursor.copy_from_slice(&starts[..cells]);
        for index in 0..count {
            let bucket = cell_of[index];
            order[cursor[bucket]] = index;
            cursor[bucket] += 1;
        }

        displacement.fill(0.0);

        // Repulsion, summed over the nine cells around each node. Every unordered pair is visited
        // once: from the smaller cell, and within a cell from the smaller index.
        let cutoff_squared = cutoff * cutoff;
        for bucket in 0..cells {
            let row = bucket / columns;
            let column = bucket % columns;
            for &from in &order[starts[bucket]..starts[bucket + 1]] {
                let from_x = points[from * 2];
                let from_y = points[from * 2 + 1];
                for near_row in row.saturating_sub(1)..=(row + 1).min(columns - 1) {
                    for near_column in column.saturating_sub(1)..=(column + 1).min(columns - 1) {
                        let near = near_row * columns + near_column;
                        if near < bucket {
                            continue;
                        }
                        for &to in &order[starts[near]..starts[near + 1]] {
                            if to <= from {
                                continue;
                            }
                            let mut span_x = points[to * 2] - from_x;
                            let mut span_y = points[to * 2 + 1] - from_y;
                            let mut distance_squared = span_x * span_x + span_y * span_y;
                            if distance_squared >= cutoff_squared {
                                continue;
                            }
                            if distance_squared < 1e-12 {
                                // Two nodes on one point have no direction to be pushed along; the
                                // tiny offset gives them one.
                                span_x = 1e-6;
                                span_y = 0.0;
                                distance_squared = 1e-12;
                            }
                            let distance = distance_squared.sqrt();
                            let force =
                                spacing * spacing / distance.max(spacing * DISTANCE_MIN_CELLS);
                            let unit_x = span_x / distance;
                            let unit_y = span_y / distance;
                            displacement[from * 2] -= unit_x * force;
                            displacement[from * 2 + 1] -= unit_y * force;
                            displacement[to * 2] += unit_x * force;
                            displacement[to * 2 + 1] += unit_y * force;
                        }
                    }
                }
            }
        }

        // Attraction along every relationship: a spring that is slack at the rest length, so a
        // linked pair settles a readable distance apart and a settled picture has no net pull left
        // on it.
        let rest = REST_CELLS * spacing;
        for edge in &graph.edges {
            if edge.source == edge.target {
                continue;
            }
            let span_x = points[edge.target * 2] - points[edge.source * 2];
            let span_y = points[edge.target * 2 + 1] - points[edge.source * 2 + 1];
            let distance_squared = span_x * span_x + span_y * span_y;
            if distance_squared < 1e-12 {
                continue;
            }
            let distance = distance_squared.sqrt();
            let force = (distance - rest) * STIFFNESS;
            let unit_x = span_x / distance;
            let unit_y = span_y / distance;
            displacement[edge.source * 2] += unit_x * force;
            displacement[edge.source * 2 + 1] += unit_y * force;
            displacement[edge.target * 2] -= unit_x * force;
            displacement[edge.target * 2 + 1] -= unit_y * force;
        }

        // Gravity, then one step no longer than the temperature. The step taken is capped by the
        // cooling, and the largest of those steps is what "settled" is measured on: a picture whose
        // nodes no longer move is a picture that has converged, whatever stress is left in it.
        movement = 0.0;
        for index in 0..count {
            let force_x = displacement[index * 2] + (0.5 - points[index * 2]) * spacing * GRAVITY;
            let force_y =
                displacement[index * 2 + 1] + (0.5 - points[index * 2 + 1]) * spacing * GRAVITY;
            let magnitude = (force_x * force_x + force_y * force_y).sqrt();
            if magnitude > 0.0 {
                let step = magnitude.min(temperature);
                let scale = step / magnitude;
                points[index * 2] =
                    (points[index * 2] + force_x * scale).clamp(WORLD_MIN, WORLD_MAX);
                points[index * 2 + 1] =
                    (points[index * 2 + 1] + force_y * scale).clamp(WORLD_MIN, WORLD_MAX);
                if step > movement {
                    movement = step;
                }
            }
        }
        at += 1;
        if movement <= tolerance {
            converged = true;
            break;
        }
    }

    LayoutReport {
        points,
        offset: at,
        converged,
        tolerance,
        movement: if movement.is_finite() { movement } else { 0.0 },
    }
}

/// Where every node sits before the first iteration: a seeded scatter near the middle.
///
/// Deliberately unstructured. A regular start — a spiral, a ring, a grid — survives the annealing:
/// the schedule cools before the forces have unwound it, and the picture keeps the shape of its own
/// seed instead of the shape of the vault. A scatter has no shape to keep, so what a reader sees is
/// what the relationships did. [INITIAL_RADIUS] is small enough that the picture has to expand into
/// its layout rather than contract out of one.
///
/// Two seeds are two different scatters and therefore two different pictures, and one seed is
/// always the same one: the generator is SplitMix64, and every value here comes from it in order.
fn seeded_points(count: usize, seed: u64, spacing: f32) -> Vec<f32> {
    let mut state = seed | 1;
    let mut points = Vec::with_capacity(count * 2);
    for _ in 0..count {
        // A disc of uniform density: a radius that is the square root of a uniform number.
        let radius = INITIAL_RADIUS * unit(&mut state).sqrt();
        let angle = unit(&mut state) * std::f32::consts::TAU;
        // A jitter smaller than the ideal spacing keeps two notes from starting on one point.
        let jitter_x = (unit(&mut state) - 0.5) * spacing * 0.1;
        let jitter_y = (unit(&mut state) - 0.5) * spacing * 0.1;
        points.push((0.5 + radius * angle.cos() + jitter_x).clamp(WORLD_MIN, WORLD_MAX));
        points.push((0.5 + radius * angle.sin() + jitter_y).clamp(WORLD_MIN, WORLD_MAX));
    }
    points
}

/// The grid bucket a point falls in, clamped into the grid so an outlier can never ask for a cell
/// that does not exist — which would turn one crowded cell into a quadratic pass.
fn cell_index(x: f32, y: f32, columns: usize, cell: f32) -> usize {
    let column = (((x - WORLD_MIN) / cell) as usize).min(columns - 1);
    let row = (((y - WORLD_MIN) / cell) as usize).min(columns - 1);
    row * columns + column
}

/// A deterministic number in `0..1` from the layout's own generator (SplitMix64).
fn unit(state: &mut u64) -> f32 {
    *state = state.wrapping_add(0x9E37_79B9_7F4A_7C15);
    let mut value = *state;
    value = (value ^ (value >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    value ^= value >> 31;
    // The top 24 bits are the ones an f32 can hold exactly.
    (value >> 40) as f32 / (1u32 << 24) as f32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn two_seeds_start_from_two_different_pictures() {
        let left = seeded_points(64, 1, 0.125);
        let right = seeded_points(64, 2, 0.125);
        assert_eq!(left.len(), 128);
        assert_ne!(left, right);
        assert_eq!(left, seeded_points(64, 1, 0.125));
    }

    #[test]
    fn a_point_outside_the_world_lands_in_the_grid_rather_than_past_it() {
        let columns = 10;
        let cell = 2.0 / columns as f32;
        assert_eq!(cell_index(-9.0, -9.0, columns, cell), 0);
        assert_eq!(cell_index(9.0, 9.0, columns, cell), 99);
        assert_eq!(cell_index(0.5, 0.5, columns, cell), 5 * columns + 5);
    }

    #[test]
    fn the_generator_stays_inside_the_unit_interval() {
        let mut state = 7;
        for _ in 0..1_000 {
            let value = unit(&mut state);
            assert!((0.0..1.0).contains(&value), "{value} is outside 0..1");
        }
    }
}
