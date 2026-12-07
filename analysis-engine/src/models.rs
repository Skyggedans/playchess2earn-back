use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalyzePositionRequest {
    pub fen: String,
    #[serde(default = "default_variant")]
    pub variant: String,
    pub move_time_ms: Option<u64>,
    /// The engine's `Skill Level` (0-20) for this one search, for a bot that
    /// must play weaker than the engine can. Absent: full strength.
    #[serde(default)]
    pub skill_level: Option<u8>,
    /// A depth cap for this one search, still bounded by the movetime.
    #[serde(default)]
    pub depth: Option<u32>,
}

fn default_variant() -> String {
    "chess".to_string()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalyzePositionResponse {
    pub cp: Option<i32>,
    pub mate: Option<i32>,
    pub depth: Option<i32>,
    pub best_move: Option<String>,
    /// The engine's principal variation from this position, UCI, at most
    /// `PV_PLIES` long and starting with `best_move`; empty without one.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub pv: Vec<String>,
    pub engine: String,
    pub engine_version: Option<String>,
}

/// A whole-game post-mortem request. `fens` lists the position *after every
/// ply*, in order (so `fens[0]` is the position after White's first move). The
/// engine re-evaluates each at the deeper game move-time and derives per-move
/// quality judgments + per-player accuracy from the resulting eval series.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalyzeGameRequest {
    #[serde(default = "default_variant")]
    pub variant: String,
    pub move_time_ms: Option<u64>,
    pub fens: Vec<String>,
    /// Optional per-ply SAN / UCI, echoed back verbatim so the caller doesn't
    /// have to re-zip the response against its own move list.
    #[serde(default)]
    pub sans: Vec<String>,
    #[serde(default)]
    pub ucis: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MoveAnalysis {
    /// 1-based ply number (ply 1 = White's first move).
    pub ply: i32,
    /// `"white"` or `"black"` — the side that played this ply.
    pub side: &'static str,
    pub san: Option<String>,
    pub uci: Option<String>,
    /// Engine eval of the resulting position, normalised to White's point of
    /// view (positive = White is better).
    pub cp: Option<i32>,
    pub mate: Option<i32>,
    /// Engine's preferred move in the position *before* this ply.
    pub best_move: Option<String>,
    /// The engine's line in the position *before* this ply (UCI, starting with
    /// `best_move`, at most `PV_PLIES` long), or absent without one.
    pub pv: Option<Vec<String>>,
    /// Centipawns lost by this move versus the engine's best, from the mover's
    /// point of view (>= 0).
    pub cp_loss: i32,
    /// `"inaccuracy" | "mistake" | "blunder"`, or absent for a sound move.
    pub judgment: Option<&'static str>,
}

#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct PlayerAccuracy {
    /// 0–100; higher is closer to the engine's choices.
    pub accuracy: f64,
    /// Average centipawn loss across the player's moves.
    pub acpl: i32,
    pub inaccuracies: i32,
    pub mistakes: i32,
    pub blunders: i32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalyzeGameResponse {
    pub engine: String,
    pub engine_version: Option<String>,
    pub depth: Option<i32>,
    pub move_time_ms: u64,
    pub moves: Vec<MoveAnalysis>,
    pub white: PlayerAccuracy,
    pub black: PlayerAccuracy,
}

#[derive(Serialize)]
pub struct HealthResponse {
    pub status: &'static str,
    pub engines: usize,
}

#[derive(Serialize)]
pub struct ErrorResponse {
    pub error: &'static str,
    pub message: String,
}
