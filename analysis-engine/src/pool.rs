use std::time::Duration;

use anyhow::{anyhow, Context, Result};
use tokio::sync::{Mutex, Semaphore};
use tokio::time::timeout;
use tracing::{error, info};

use crate::config::Config;
use crate::engine::UciEngine;
use crate::models::{AnalyzePositionRequest, AnalyzePositionResponse};

pub struct EnginePool {
    config: Config,
    engines: Mutex<Vec<UciEngine>>,
    permits: Semaphore,
    default_movetime_ms: u64,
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

    pub async fn size(&self) -> usize {
        self.engines.lock().await.len()
    }
}
