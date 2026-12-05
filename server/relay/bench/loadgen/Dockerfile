# syntax=docker/dockerfile:1
# The load generator, for a container next to the relay's. Build from server/relay/bench.
FROM rust:1.98-slim-trixie@sha256:4cd829461bd5c4d511c32e269da9cb8929223b666519d8004e35fc8d1d771ab7 AS build
WORKDIR /src
COPY loadgen/Cargo.toml loadgen/Cargo.lock ./
COPY loadgen/src ./src
RUN --mount=type=cache,target=/usr/local/cargo/registry,sharing=locked \
    --mount=type=cache,target=/src/target,sharing=locked \
    cargo build --release --locked && cp target/release/keyguard-relay-loadgen /loadgen

FROM debian:trixie-slim
COPY --from=build /loadgen /usr/local/bin/loadgen
ENTRYPOINT ["/usr/local/bin/loadgen"]
