use std::time::Duration;

use anyhow::{anyhow, Context, Result};
use tokio::sync::{Mutex, Semaphore};
use tokio::time::timeout;
use tracing::{error, info};

use crate::config::Config;
use crate::engine::UciEngine;
use crate::game_analysis::{self, RawEval};
use crate::models::{
    AnalyzeGameRequest, AnalyzeGameResponse, AnalyzePositionRequest, AnalyzePositionResponse,
};

pub struct EnginePool {
    config: Config,
    engines: Mutex<Vec<UciEngine>>,
    permits: Semaphore,
    default_movetime_ms: u64,
    game_movetime_ms: u64,
    engine_timeout_ms: u64,
}

impl EnginePool {
    pub async fn start(config: Config) -> Result<Self> {
        let mut engines = Vec::with_capacity(config.engine_pool_size);

        for index in 0..config.engine_pool_size {
            info!("starting analysis engine worker {}", index + 1);
            engines.push(UciEngine::start(config.clone()).await?);
        }

        Ok(Self {
            config: config.clone(),
            engines: Mutex::new(engines),
            permits: Semaphore::new(config.engine_pool_size),
            default_movetime_ms: config.default_movetime_ms,
            game_movetime_ms: config.game_movetime_ms,
            engine_timeout_ms: config.engine_timeout_ms,
        })
    }

    pub async fn evaluate(
        &self,
        request: AnalyzePositionRequest,
    ) -> Result<AnalyzePositionResponse> {
        let _permit = self
            .permits
            .acquire()
            .await
            .context("engine pool is closed")?;

        let mut engine = {
            let mut engines = self.engines.lock().await;
            engines.pop().context("engine pool is empty")?
        };

        let result = match timeout(
            Duration::from_millis(self.engine_timeout_ms),
            engine.evaluate(&request, self.default_movetime_ms),
        )
        .await
        {
            Ok(result) => result,
            Err(_) => {
                error!("engine evaluation timed out, restarting worker before returning it to the pool");
                if let Err(restart_error) = engine.restart().await {
                    error!("failed to restart timed out engine: {restart_error:#}");
                    engine = UciEngine::start(self.config.clone()).await?;
                }
                Err(anyhow!("engine evaluation timed out"))
            }
        };

        let mut engines = self.engines.lock().await;
        
        engines.push(engine);

        result
    }

    /// Re-evaluate every position of a finished game (deeper than the live
    /// per-move pass) and derive move judgments + per-player accuracy. One
    /// engine is held for the whole game so positions stay sequential.
    pub async fn analyze_game(
        &self,
        request: AnalyzeGameRequest,
    ) -> Result<AnalyzeGameResponse> {
        let _permit = self
            .permits
            .acquire()
            .await
            .context("engine pool is closed")?;

        let mut engine = {
            let mut engines = self.engines.lock().await;
            engines.pop().context("engine pool is empty")?
        };

        let movetime = request.move_time_ms.unwrap_or(self.game_movetime_ms);
        let mut engine_name = String::from("fairy-stockfish");
        let mut engine_version = None;
        let mut evals = Vec::with_capacity(request.fens.len());

        for fen in &request.fens {
            let position = AnalyzePositionRequest {
                fen: fen.clone(),
                variant: request.variant.clone(),
                move_time_ms: Some(movetime),
                skill_level: None,
                depth: None,
            };

            let eval = match timeout(
                Duration::from_millis(self.engine_timeout_ms),
                engine.evaluate(&position, movetime),
            )
            .await
            {
                Ok(Ok(response)) => {
                    engine_name = response.engine;
                    engine_version = response.engine_version;
                    RawEval {
                        cp: response.cp,
                        mate: response.mate,
                        depth: response.depth,
                        best_move: response.best_move,
                        pv: response.pv,
                    }
                }
                Ok(Err(error)) => {
                    error!("game analysis: position evaluation failed: {error:#}");
                    RawEval::default()
                }
                Err(_) => {
                    error!("game analysis: position evaluation timed out, restarting worker");
                    if let Err(restart_error) = engine.restart().await {
                        error!("failed to restart timed out engine: {restart_error:#}");
                        engine = UciEngine::start(self.config.clone()).await?;
                    }
                    RawEval::default()
                }
            };

            evals.push(eval);
        }

        {
            let mut engines = self.engines.lock().await;
            engines.push(engine);
        }

        let (moves, white, black, depth) =
            game_analysis::analyze(&evals, &request.sans, &request.ucis);

        Ok(AnalyzeGameResponse {
            engine: engine_name,
            engine_version,
            depth,
            move_time_ms: movetime,
            moves,
            white,
            black,
        })
    }

    pub async fn size(&self) -> usize {
        self.engines.lock().await.len()
    }
}
