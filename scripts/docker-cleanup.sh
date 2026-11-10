#!/usr/bin/env bash
#
# What a deploy leaves behind, taken away (EG-718). deploy.sh runs this after
# a release has been verified; it is safe to run by hand at any time.
#
# Every deploy tags the outgoing image with its commit for --rollback and
# builds with BuildKit's cache, and nothing ever removed either: two days of
# push-to-deploy grew the cache to 45 GB and the stand's disk from 50% to 68%.
#
#   1. The build cache is capped at $DEPLOY_BUILD_CACHE_MAX (10gb). BuildKit
#      drops the least recently used layers first, so the next build is warm.
#   2. Per image, the newest $DEPLOY_KEEP_ROLLBACK_TAGS (5) commit-tagged
#      copies stay; older commit tags go. `latest` and every hand-made tag
#      (pre-*, prev-*, running-*) are never touched.
#   3. Dangling images -- what a rebuilt `latest` used to point at -- go.
#
# Best-effort: a step that fails warns and the script still exits 0, because
# a deploy that shipped must not be reported as failed over housekeeping.
#
# Usage:  scripts/docker-cleanup.sh <image> [<image>...]
set -uo pipefail

CACHE_MAX="${DEPLOY_BUILD_CACHE_MAX:-10gb}"
KEEP="${DEPLOY_KEEP_ROLLBACK_TAGS:-5}"

warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }

docker buildx prune --force --max-used-space "$CACHE_MAX" >/dev/null ||
    warn "could not prune the build cache"

for image in "$@"; do
    # Newest first; a commit tag is 7 to 40 hex digits and nothing else.
    docker images "$image" --format '{{.CreatedAt}}\t{{.Tag}}' |
        sort -r |
        cut -f2 |
        grep -E '^[0-9a-f]{7,40}$' |
        tail -n +"$((KEEP + 1))" |
        while read -r tag; do
            docker rmi "$image:$tag" >/dev/null || warn "could not remove $image:$tag"
        done
done

docker image prune --force >/dev/null || warn "could not prune dangling images"

docker system df
exit 0
