use std::process::Stdio;

use anyhow::{anyhow, Context, Result};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader, Lines};
use tokio::process::{Child, ChildStdin, ChildStdout, Command};
use tracing::error;

use crate::config::Config;
use crate::models::{AnalyzePositionRequest, AnalyzePositionResponse};

pub struct UciEngine {
    config: Config,
    child: Child,
    stdin: ChildStdin,
    lines: Lines<BufReader<ChildStdout>>,
    engine_name: String,
    engine_version: Option<String>,
}

impl UciEngine {
    pub async fn start(config: Config) -> Result<Self> {
        let mut child = Command::new(&config.engine_path)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .with_context(|| format!("failed to start engine {}", config.engine_path))?;

        let stdin = child.stdin.take().context("engine stdin is unavailable")?;
        let stdout = child
            .stdout
            .take()
            .context("engine stdout is unavailable")?;

        let mut engine = Self {
            config,
            child,
            stdin,
            lines: BufReader::new(stdout).lines(),
            engine_name: "fairy-stockfish".to_string(),
            engine_version: None,
        };

        engine.initialize().await?;

        Ok(engine)
    }

    async fn initialize(&mut self) -> Result<()> {
        self.send("uci").await?;

        loop {
            let line = self.readline().await?;
            
            if let Some(name) = line.strip_prefix("id name ") {
                self.engine_name = name.trim().to_string();
                self.engine_version = Some(self.engine_name.clone());
            }
            
            if line == "uciok" {
                break;
            }
        }

        self.send(&format!(
            "setoption name Threads value {}",
            self.config.engine_threads
        ))
        .await?;

        self.send(&format!(
            "setoption name Hash value {}",
            self.config.engine_hash_mb
        ))
        .await?;

        self.send("isready").await?;
        self.wait_for("readyok").await?;

        Ok(())
    }

    pub async fn evaluate(
        &mut self,
        request: &AnalyzePositionRequest,
        default_movetime_ms: u64,
    ) -> Result<AnalyzePositionResponse> {
        match self.evaluate_inner(request, default_movetime_ms).await {
            Ok(response) => Ok(response),
            Err(error) => {
                error!("engine evaluation failed, restarting engine: {error:#}");
                self.restart().await?;

                Err(error)
            }
        }
    }

    async fn evaluate_inner(
        &mut self,
        request: &AnalyzePositionRequest,
        default_movetime_ms: u64,
    ) -> Result<AnalyzePositionResponse> {
        let commands = search_commands(request, default_movetime_ms);

        self.send("ucinewgame").await?;

        self.send(&format!(
            "setoption name UCI_Variant value {}",
            request.variant
        ))
        .await?;

        self.send("isready").await?;
        self.wait_for("readyok").await?;
        for command in &commands.setup {
            self.send(command).await?;
        }

        self.send(&format!("position fen {}", request.fen)).await?;
        self.send(&commands.go).await?;

        let mut cp = None;
        let mut mate = None;
        let mut depth = None;
        let mut pv = Vec::new();

        let best_move = loop {
            let line = self.readline().await?;

            if let Some(score) = parse_score(&line) {
                depth = score.depth;
                cp = score.cp;
                mate = score.mate;
                pv = score.pv;
            }

            if let Some(rest) = line.strip_prefix("bestmove ") {
                let move_token = rest.split_whitespace().next();
                break move_token
                    .filter(|value| *value != "(none)")
                    .map(ToString::to_string);
            }
        };

        // The engines are pooled: the next request, an analysis perhaps, must
        // not inherit a bot's handicap.
        if let Some(reset) = &commands.reset {
            self.send(reset).await?;
        }

        let pv = principal_variation(pv, best_move.as_deref());

        Ok(AnalyzePositionResponse {
            cp,
            mate,
            depth,
            best_move,
            pv,
            engine: self.engine_name.clone(),
            engine_version: self.engine_version.clone(),
        })
    }

    pub async fn restart(&mut self) -> Result<()> {
        let _ = self.child.kill().await;
        let restarted = Self::start(self.config.clone()).await?;
        *self = restarted;

        Ok(())
    }

    async fn send(&mut self, command: &str) -> Result<()> {
        self.stdin.write_all(command.as_bytes()).await?;
        self.stdin.write_all(b"\n").await?;
        self.stdin.flush().await?;

        Ok(())
    }

    async fn readline(&mut self) -> Result<String> {
        self.lines
            .next_line()
            .await?
            .ok_or_else(|| anyhow!("engine process closed stdout"))
    }

    async fn wait_for(&mut self, expected: &str) -> Result<()> {
        loop {
            if self.readline().await? == expected {
                return Ok(());
            }
        }
    }
}

/// The top of Fairy-Stockfish's `Skill Level` range: full strength.
pub const MAX_SKILL_LEVEL: u8 = 20;

/// What one search sends around `position`: the options to set before it, the
/// `go` line, and the option that puts the engine back afterwards.
#[derive(Debug, PartialEq)]
struct SearchCommands {
    setup: Vec<String>,
    go: String,
    reset: Option<String>,
}

/// A request with no skill level and no depth is an analysis: a plain
/// `go movetime`. A bot's request weakens the engine for this search only and
/// caps its depth, the movetime still bounding the search so a slow position
/// cannot keep a bot's clock running.
fn search_commands(request: &AnalyzePositionRequest, default_movetime_ms: u64) -> SearchCommands {
    let movetime_ms = request.move_time_ms.unwrap_or(default_movetime_ms);
    let skill = request.skill_level.map(|level| level.min(MAX_SKILL_LEVEL));
    let go = match request.depth {
        Some(depth) => format!("go depth {depth} movetime {movetime_ms}"),
        None => format!("go movetime {movetime_ms}"),
    };

    SearchCommands {
        setup: skill
            .map(|level| vec![skill_level_command(level)])
            .unwrap_or_default(),
        go,
        reset: skill.map(|_| skill_level_command(MAX_SKILL_LEVEL)),
    }
}

fn skill_level_command(level: u8) -> String {
    format!("setoption name Skill Level value {level}")
}

/// How many plies of the engine's principal variation are kept: enough to
/// show the idea behind the best move, short enough to stay one line.
pub const PV_PLIES: usize = 6;

struct ParsedScore {
    depth: Option<i32>,
    cp: Option<i32>,
    mate: Option<i32>,
    pv: Vec<String>,
}

fn parse_score(line: &str) -> Option<ParsedScore> {
    let tokens: Vec<&str> = line.split_whitespace().collect();
    let depth = token_after(&tokens, "depth").and_then(|value| value.parse().ok());
    let score_index = tokens.iter().position(|token| *token == "score")?;
    let score_type = *tokens.get(score_index + 1)?;
    let score_value = tokens.get(score_index + 2)?.parse::<i32>().ok()?;
    let pv = tokens
        .iter()
        .position(|token| *token == "pv")
        .map(|index| {
            tokens[index + 1..]
                .iter()
                .take(PV_PLIES)
                .map(ToString::to_string)
                .collect()
        })
        .unwrap_or_default();

    match score_type {
        "cp" => Some(ParsedScore {
            depth,
            cp: Some(score_value),
            mate: None,
            pv,
        }),
        "mate" => Some(ParsedScore {
            depth,
            cp: None,
            mate: Some(score_value),
            pv,
        }),
        _ => None,
    }
}

/// The line the engine settled on, starting with the move it played. A last
/// `info` line whose PV does not start with `bestmove` (a search cut short by
/// the clock) is not that line, so only the best move itself is kept.
fn principal_variation(pv: Vec<String>, best_move: Option<&str>) -> Vec<String> {
    let Some(best_move) = best_move else {
        return Vec::new();
    };

    if pv.first().map(String::as_str) == Some(best_move) {
        pv
    } else {
        vec![best_move.to_string()]
    }
}

fn token_after<'a>(tokens: &'a [&str], needle: &str) -> Option<&'a str> {
    let index = tokens.iter().position(|token| *token == needle)?;

    tokens.get(index + 1).copied()
}

#[cfg(test)]
mod tests {
    use super::{parse_score, principal_variation, search_commands};
    use crate::models::AnalyzePositionRequest;

    fn request(skill_level: Option<u8>, depth: Option<u32>, move_time_ms: Option<u64>) -> AnalyzePositionRequest {
        AnalyzePositionRequest {
            fen: "8/8/8/8/8/8/8/K6k w - - 0 1".to_string(),
            variant: "chess".to_string(),
            move_time_ms,
            skill_level,
            depth,
        }
    }

    #[test]
    fn an_analysis_request_searches_at_full_strength_for_its_movetime() {
        let commands = search_commands(&request(None, None, Some(700)), 1000);

        assert!(commands.setup.is_empty());
        assert_eq!(commands.go, "go movetime 700");
        assert_eq!(commands.reset, None);
    }

    #[test]
    fn a_bot_request_weakens_the_engine_caps_the_depth_and_puts_the_strength_back() {
        let commands = search_commands(&request(Some(3), Some(4), Some(150)), 1000);

        assert_eq!(commands.setup, ["setoption name Skill Level value 3"]);
        assert_eq!(commands.go, "go depth 4 movetime 150");
        assert_eq!(
            commands.reset.as_deref(),
            Some("setoption name Skill Level value 20")
        );
    }

    #[test]
    fn a_depth_without_a_movetime_is_still_bounded_by_the_default_movetime() {
        let commands = search_commands(&request(None, Some(8), None), 1000);

        assert_eq!(commands.go, "go depth 8 movetime 1000");
    }

    #[test]
    fn a_skill_level_past_the_engine_range_is_clamped() {
        let commands = search_commands(&request(Some(42), None, None), 1000);

        assert_eq!(commands.setup, ["setoption name Skill Level value 20"]);
    }

    #[test]
    fn parses_cp_score_with_depth() {
        let score = parse_score("info depth 14 seldepth 21 score cp 37 nodes 123").unwrap();

        assert_eq!(score.depth, Some(14));
        assert_eq!(score.cp, Some(37));
        assert_eq!(score.mate, None);
    }

    #[test]
    fn parses_mate_score_with_depth() {
        let score = parse_score("info depth 8 score mate -2 pv e2e4").unwrap();

        assert_eq!(score.depth, Some(8));
        assert_eq!(score.cp, None);
        assert_eq!(score.mate, Some(-2));
    }

    #[test]
    fn keeps_the_first_six_plies_of_the_pv() {
        let score = parse_score(
            "info depth 20 score cp 31 nodes 9 pv g8e7 g2g3 c7c6 f1g2 d7d5 e1g1 b8d7 c2c4",
        )
        .unwrap();

        assert_eq!(score.pv, ["g8e7", "g2g3", "c7c6", "f1g2", "d7d5", "e1g1"]);
    }

    #[test]
    fn a_score_without_pv_has_an_empty_line() {
        let score = parse_score("info depth 14 score cp 37 nodes 123").unwrap();

        assert!(score.pv.is_empty());
    }

    #[test]
    fn the_line_starts_with_the_best_move_or_is_just_the_best_move() {
        let line = vec!["e2e4".to_string(), "e7e5".to_string()];

        assert_eq!(principal_variation(line.clone(), Some("e2e4")), ["e2e4", "e7e5"]);
        assert_eq!(principal_variation(line.clone(), Some("d2d4")), ["d2d4"]);
        assert!(principal_variation(line, None).is_empty());
    }

    #[test]
    fn ignores_lines_without_score() {
        assert!(parse_score("info string ready").is_none());
    }
}
