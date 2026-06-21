use std::env;

use anyhow::{anyhow, Context, Result};

#[derive(Clone)]
pub struct Config {
    pub engine_path: String,
    pub engine_threads: String,
    pub engine_hash_mb: String,
    pub default_movetime_ms: u64,
    pub game_movetime_ms: u64,
    pub engine_pool_size: usize,
    pub engine_timeout_ms: u64,
    pub port: u16,
}

impl Config {
    pub fn from_env() -> Result<Self> {
        let default_movetime_ms = parse_env("ENGINE_DEFAULT_MOVETIME_MS", 150)?;
        let game_movetime_ms = parse_env("ENGINE_GAME_MOVETIME_MS", 300)?;
        let engine_pool_size = parse_env("ENGINE_POOL_SIZE", 2)?;
        let engine_timeout_ms = parse_env("ENGINE_TIMEOUT_MS", 5_000)?;
        let port = parse_env("PORT", 8080)?;

        if engine_pool_size == 0 {
            return Err(anyhow!("ENGINE_POOL_SIZE must be greater than 0"));
        }

        Ok(Self {
            engine_path: env::var("ENGINE_PATH")
                .unwrap_or_else(|_| "/usr/local/bin/fairy-stockfish".to_string()),
            engine_threads: env::var("ENGINE_THREADS").unwrap_or_else(|_| "1".to_string()),
            engine_hash_mb: env::var("ENGINE_HASH_MB").unwrap_or_else(|_| "64".to_string()),
            default_movetime_ms,
            game_movetime_ms,
            engine_pool_size,
            engine_timeout_ms,
            port,
        })
    }
}

fn parse_env<T>(name: &str, default: T) -> Result<T>
where
    T: std::str::FromStr,
    T::Err: std::error::Error + Send + Sync + 'static,
{
    match env::var(name) {
        Ok(value) => value
            .parse::<T>()
            .with_context(|| format!("failed to parse {name}")),
        Err(_) => Ok(default),
    }
}
