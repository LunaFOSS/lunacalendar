#!/usr/bin/env bash
set -euo pipefail

runs=$(gh api --paginate --slurp --method GET "repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs" \
    -f head_sha="$GITHUB_SHA" -f per_page=100)
candidates=$(jq -r --arg sha "$GITHUB_SHA" --arg repo "$REPOSITORY_ID" --arg current "$GITHUB_RUN_ID" '
    [.[].workflow_runs[]
        | select(.head_sha == $sha and (.head_repository.id | tostring) == $repo
            and (.id | tostring) != $current and (.event == "push" or .event == "workflow_dispatch")
            and (.status == "completed" or .status == "in_progress"))]
    | sort_by(.id) | reverse | .[] | [.id, .run_attempt] | @tsv
' <<< "$runs")

while IFS=$'\t' read -r run attempt; do
    [[ -n "$run" ]] || continue
    # GitHub can show the preceding Verify job as running briefly after releasing its concurrency slot.
    for lookup in 1 2 3; do
        jobs=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run/attempts/$attempt/jobs")
        result=$(jq -r '.jobs[] | select(.name == "Verify") | .conclusion // .status // empty' <<< "$jobs")
        [[ "$result" == in_progress && "$lookup" != 3 ]] || break
        sleep 2
    done
    case "$result" in
        success)
            artifacts=$(gh api --method GET "repos/$GITHUB_REPOSITORY/actions/runs/$run/artifacts" \
                -f name="verified-release-$attempt")
            artifact=$(jq -r --arg name "verified-release-$attempt" '
                .artifacts[] | select(.name == $name and .expired == false) | .id
            ' <<< "$artifacts")
            if [[ -n "$artifact" ]]; then
                printf 'artifact-id=%s\nrun-id=%s\n' "$artifact" "$run" >> "$GITHUB_OUTPUT"
                printf 'Reusing the verified build of %s from run %s.\n' "$GITHUB_SHA" "$run"
                exit 0
            fi
            ;;
        failure|timed_out)
            echo "Verification of $GITHUB_SHA failed in run $run. Building from source."
            break
            ;;
    esac
done <<< "$candidates"
