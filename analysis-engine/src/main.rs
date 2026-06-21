use std::env;
use std::io;
use std::sync::Arc;

use actix_web::middleware::Logger;
use actix_web::{web, App, HttpServer};
use tracing::info;

mod config;
mod engine;
mod game_analysis;
mod handlers;
mod models;
mod pool;

use config::Config;
use handlers::{analyze_game, evaluate, health, AppState};
use pool::EnginePool;

#[actix_web::main]
async fn main() -> io::Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(
            env::var("RUST_LOG")
                .unwrap_or_else(|_| "analysis_engine=info,actix_web=info".to_string()),
        )
        .init();

    let config = Config::from_env().map_err(to_io_error)?;
    let port = config.port;
    let workers = config.engine_pool_size;
    let pool = Arc::new(EnginePool::start(config).await.map_err(to_io_error)?);
    let state = web::Data::new(AppState { pool });

    info!("analysis engine listening on 0.0.0.0:{port} with {workers} workers");

    HttpServer::new(move || {
        App::new()
            .app_data(state.clone())
            .app_data(web::JsonConfig::default().limit(512 * 1024))
            .wrap(Logger::default())
            .route("/health", web::get().to(health))
            .route("/v1/evaluate", web::post().to(evaluate))
            .route("/v1/analyze-game", web::post().to(analyze_game))
    })
    .workers(workers)
    .bind(("0.0.0.0", port))?
    .run()
    .await
}

fn to_io_error(error: anyhow::Error) -> io::Error {
    io::Error::new(io::ErrorKind::Other, error)
}
