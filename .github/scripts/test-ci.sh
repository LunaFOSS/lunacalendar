#!/usr/bin/env bash
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
bash "$scripts/test-ci-downloads.sh"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Only the matching attempt of a trusted run can supply the release APK.
export GITHUB_REPOSITORY=example/calendar GITHUB_SHA=abc REPOSITORY_ID=9 GITHUB_RUN_ID=42
export GITHUB_OUTPUT="$work/github-output"
gh() {
    case "$*" in
        *workflows/ci.yml/runs*)
            cat <<'RUNS'
[{"workflow_runs":[
    {"id":42,"head_sha":"abc","head_repository":{"id":9},"event":"push","status":"in_progress","run_attempt":1},
    {"id":41,"head_sha":"abc","head_repository":{"id":9},"event":"pull_request","status":"completed","run_attempt":1},
    {"id":40,"head_sha":"abc","head_repository":{"id":8},"event":"push","status":"completed","run_attempt":1},
    {"id":39,"head_sha":"xyz","head_repository":{"id":9},"event":"push","status":"completed","run_attempt":1},
    {"id":38,"head_sha":"abc","head_repository":{"id":9},"event":"push","status":"completed","run_attempt":2}
]}]
RUNS
            ;;
        *runs/38/attempts/2/jobs)
            printf '{"jobs":[{"name":"Verify","conclusion":"%s"}]}' "$decision"
            ;;
        *runs/38/artifacts*)
            [[ $decision == success ]] || return 1
            printf '{"artifacts":[{"id":5,"name":"verified-release-1","expired":false},
                {"id":6,"name":"verified-release-2","expired":%s}]}' "$expired"
            ;;
        *)
            echo "Unexpected gh call: $*" >&2
            return 1
            ;;
    esac
}
export -f gh
decision=success expired=false bash "$scripts/reuse-verified-release.sh"
[[ $(cat "$GITHUB_OUTPUT") == $'artifact-id=6\nrun-id=38' ]]
: > "$GITHUB_OUTPUT"
decision=success expired=true bash "$scripts/reuse-verified-release.sh"
decision=failure expired=false bash "$scripts/reuse-verified-release.sh"
[[ ! -s $GITHUB_OUTPUT ]]
echo 'Verified artifact reuse tests passed.'
