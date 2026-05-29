FROM rust:1.88-slim-bookworm AS builder

WORKDIR /app
COPY Cargo.toml Cargo.lock* ./
COPY src ./src
RUN cargo build --release

FROM debian:bookworm-slim

ARG FAIRY_STOCKFISH_VERSION=fairy_sf_14
ARG FAIRY_STOCKFISH_BINARY=fairy-stockfish-largeboard_x86-64

LABEL org.opencontainers.image.source="https://github.com/fairy-stockfish/Fairy-Stockfish"
LABEL org.opencontainers.image.description="High-concurrency Rust HTTP wrapper around Fairy-Stockfish UCI engine"

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && curl -L \
        "https://github.com/fairy-stockfish/Fairy-Stockfish/releases/download/${FAIRY_STOCKFISH_VERSION}/${FAIRY_STOCKFISH_BINARY}" \
        -o /usr/local/bin/fairy-stockfish \
    && chmod +x /usr/local/bin/fairy-stockfish \
    && rm -rf /var/lib/apt/lists/*

COPY --from=builder /app/target/release/analysis-engine /usr/local/bin/analysis-engine

ENV ENGINE_PATH=/usr/local/bin/fairy-stockfish
ENV ENGINE_THREADS=1
ENV ENGINE_HASH_MB=64
ENV ENGINE_DEFAULT_MOVETIME_MS=150
ENV ENGINE_POOL_SIZE=2
ENV ENGINE_TIMEOUT_MS=5000
ENV PORT=8080
ENV RUST_LOG=analysis_engine=info,actix_web=info

EXPOSE 8080
CMD ["/usr/local/bin/analysis-engine"]
