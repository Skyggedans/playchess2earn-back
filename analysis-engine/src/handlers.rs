use std::sync::Arc;

use actix_web::{web, HttpResponse, Responder};
use tracing::error;

use crate::models::{
    AnalyzeGameRequest, AnalyzePositionRequest, ErrorResponse, HealthResponse,
};
use crate::pool::EnginePool;

pub struct AppState {
    pub pool: Arc<EnginePool>,
}

pub async fn health(state: web::Data<AppState>) -> impl Responder {
    HttpResponse::Ok().json(HealthResponse {
        status: "ok",
        engines: state.pool.size().await,
    })
}

pub async fn evaluate(
    state: web::Data<AppState>,
    request: web::Json<AnalyzePositionRequest>,
) -> impl Responder {
    match state.pool.evaluate(request.into_inner()).await {
        Ok(response) => HttpResponse::Ok().json(response),
        Err(error) => {
            error!("analysis failed: {error:#}");
            HttpResponse::InternalServerError().json(ErrorResponse {
                error: "analysis_failed",
                message: error.to_string(),
            })
        }
    }
}

pub async fn analyze_game(
    state: web::Data<AppState>,
    request: web::Json<AnalyzeGameRequest>,
) -> impl Responder {
    match state.pool.analyze_game(request.into_inner()).await {
        Ok(response) => HttpResponse::Ok().json(response),
        Err(error) => {
            error!("game analysis failed: {error:#}");
            HttpResponse::InternalServerError().json(ErrorResponse {
                error: "analysis_failed",
                message: error.to_string(),
            })
        }
    }
}
