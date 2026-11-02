#!/usr/bin/env bash
#
# Puts scalachess-wrapper (+ lichess scalalib and scalachess) into
# ~/.m2/repository, where Gradle resolves them from (mavenLocal() only).
#
# sbt runs only when no earlier job has published this wrapper commit. A
# publish is kept under the submodule's commit in the runner's persistent
# /ci-cache volume (deploy/gitlab-runner/README.md), and there is no fallback
# to another commit's copy on purpose: the wrapper's version is a fixed 0.0.1,
# so a stale copy would hand Gradle the wrong jars and nothing would say so.
# On a runner without that volume /ci-cache is an empty directory inside the
# job's container, and every run takes the cold path (~2 min of sbt).
set -euo pipefail

CACHE="${CI_CACHE_DIR:-/ci-cache}"
sha="$(git rev-parse HEAD:scalachess-wrapper)"
store="$CACHE/m2-scalachess/$sha"
dirs=(com/playchess2earn org/lichess com/github/lichess-org)

mkdir -p ~/.m2/repository

if [[ -d "$store" ]]; then
    echo "scalachess artifacts for wrapper $sha: from $store"
    cp -a "$store/." ~/.m2/repository/
    exit 0
fi

echo "no published artifacts for wrapper $sha: sbt publishM2 (cold path)"

# sbt's own caches persist as well, so a wrapper bump downloads only what the
# new commit changed.
for dir in .sbt .ivy2 .cache/coursier; do
    mkdir -p "$CACHE/sbt/$dir" "$(dirname "$HOME/$dir")"
    ln -sfn "$CACHE/sbt/$dir" "$HOME/$dir"
done

# Scala 3 compiling scalachess from source is memory- and stack-hungry.
(cd scalachess-wrapper && JAVA_OPTS='-Xmx3g -Xss4m' sbt -batch publishM2)

# Staged and renamed into place, so a job that dies mid-copy never leaves a
# half-filled store that the next job would trust.
tmp="$store.tmp.$$"
for dir in "${dirs[@]}"; do
    mkdir -p "$tmp/$(dirname "$dir")"
    cp -a ~/.m2/repository/"$dir" "$tmp/$dir"
done
# A concurrent job may have got there first; its copy is the same commit's.
mv -T "$tmp" "$store" 2> /dev/null || rm -rf "$tmp"
echo "kept in $store"
