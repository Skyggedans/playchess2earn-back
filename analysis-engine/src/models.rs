use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalyzePositionRequest {
    pub fen: String,
    #[serde(default = "default_variant")]
    pub variant: String,
    pub move_time_ms: Option<u64>,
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
    pub engine: String,
    pub engine_version: Option<String>,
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
