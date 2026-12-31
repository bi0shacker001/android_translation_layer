#!/usr/bin/env bash
# Publish source only, not native packages: package signing remains in Carabiner.
set -euo pipefail
: "${GH_TOKEN:?}" "${GITHUB_REPOSITORY:?}" "${CHANNEL:?}" "${SOURCE_SHA:?}" "${FEDORA_RUN:?}" "${EDGE_RUN:?}"
case "$CHANNEL" in unstable|testing|stable) ;; *) exit 2;; esac
[[ "$SOURCE_SHA" =~ ^[0-9a-f]{40}$ && "$FEDORA_RUN" =~ ^[0-9]+$ && "$EDGE_RUN" =~ ^[0-9]+$ ]]
api() { gh api "repos/$GITHUB_REPOSITORY/$1"; }
test "$(api "git/ref/heads/$CHANNEL" | jq -r .object.sha)" = "$SOURCE_SHA"
test "$(git rev-parse HEAD)" = "$SOURCE_SHA"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
verify_run() {
  local id=$1 path=$2
  shift 2
  api "actions/runs/$id" > "$tmp/run-$id.json"
  jq -e --arg sha "$SOURCE_SHA" --arg path "$path" '
     .head_sha == $sha and .path == $path and .event == "workflow_dispatch" and
     .status == "completed" and .conclusion == "success"
  ' "$tmp/run-$id.json" >/dev/null
  api "actions/runs/$id/jobs?per_page=100" > "$tmp/jobs-$id.json"
  for job in "$@"; do
    jq -e --arg name "$job" '[.jobs[]|select(.name==$name and .conclusion=="success")]|length==1' "$tmp/jobs-$id.json" >/dev/null
  done
}
verify_artifact() {
  local run=$1 name=$2 artifact digest
  read -r artifact digest < <(api "actions/runs/$run/artifacts?per_page=100" | jq -er --arg name "$name" '
    [.artifacts[] | select(.name==$name and .expired==false and (.digest|startswith("sha256:")))] |
    if length==1 then .[0] | "\(.id) \(.digest|sub("^sha256:";""))" else error("artifact unavailable or ambiguous") end')
  api "actions/artifacts/$artifact/zip" > "$tmp/artifact.zip"
  printf '%s  %s\n' "$digest" "$tmp/artifact.zip" | sha256sum -c
  test "$(unzip -p "$tmp/artifact.zip" source-revision.txt)" = "$SOURCE_SHA"
  rm "$tmp/artifact.zip"
}
verify_run "$FEDORA_RUN" .github/workflows/atl-fedora.yml fedora45 compat-fedora45 \
  'alpine (aarch64, ubuntu-24.04-arm)' 'alpine (x86_64, ubuntu-24.04)' \
  'compat-alpine (aarch64, ubuntu-24.04-arm)' 'compat-alpine (x86_64, ubuntu-24.04)'
verify_run "$EDGE_RUN" .github/workflows/atl-alpine-edge.yml \
  'alpine-edge (aarch64, ubuntu-24.04-arm)' 'alpine-edge (x86_64, ubuntu-24.04)' \
  'compat-alpine-edge (aarch64, ubuntu-24.04-arm)' 'compat-alpine-edge (x86_64, ubuntu-24.04)'
verify_artifact "$FEDORA_RUN" atl-fedora-45-x86_64-test-rpm
verify_artifact "$FEDORA_RUN" atl-alpine-3.23-aarch64-apk
verify_artifact "$FEDORA_RUN" atl-alpine-3.23-x86_64-apk
verify_artifact "$EDGE_RUN" atl-alpine-edge-aarch64-apk
verify_artifact "$EDGE_RUN" atl-alpine-edge-x86_64-apk
tag="source-$CHANNEL-$SOURCE_SHA"
if api "git/ref/tags/$tag" >/dev/null 2>&1; then echo "Refusing existing tag $tag" >&2; exit 1; fi
git archive --format=tar.gz --prefix="android_translation_layer-$SOURCE_SHA/" "$SOURCE_SHA" > "$tmp/atl-source.tar.gz"
jq -n --arg channel "$CHANNEL" --arg sha "$SOURCE_SHA" --arg fedora "$FEDORA_RUN" --arg edge "$EDGE_RUN" \
  '{channel:$channel,source_revision:$sha,fedora_qualification_run:$fedora,alpine_edge_qualification_run:$edge,distribution:"source-only; no installable signed packages"}' > "$tmp/qualification.json"
(cd "$tmp" && sha256sum atl-source.tar.gz qualification.json > SHA256SUMS)
test "$(api "git/ref/heads/$CHANNEL" | jq -r .object.sha)" = "$SOURCE_SHA"
args=(--repo "$GITHUB_REPOSITORY" --target "$SOURCE_SHA" --title "ATL $CHANNEL source only ($SOURCE_SHA)" \
  --notes "Source-only release from the exact $CHANNEL branch at $SOURCE_SHA, qualified by native Fedora/Alpine CI runs $FEDORA_RUN and $EDGE_RUN. Not an installable APK or RPM. Signed native package distribution remains with Carabiner.")
if [[ "$CHANNEL" == stable ]]; then args+=(--latest); else args+=(--prerelease --latest=false); fi
gh release create "$tag" "$tmp/atl-source.tar.gz" "$tmp/qualification.json" "$tmp/SHA256SUMS" "${args[@]}"
