#!/usr/bin/env bash
# Exercise download and retry behavior without network access or a Gradle build.
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Supply a tiny runtime with a known digest. Simulate a rate limit followed by
# a successful download, and a corrupt cache followed by an invalid response.
cp "$scripts/prepare-robolectric.sh" .
jar=android-all-instrumented-example.jar
item=org/robolectric/android-all-instrumented/example/$jar
echo "$(printf 'good' | sha256sum | cut -d ' ' -f 1)  $item" > robolectric.sha256
sleep() { echo "$1" >> waits; }
curl() {
    local dest=${@: -2:1} url=${!#}
    echo "$url" >> fetches
    if [[ $url == https://maven-central.storage-download.googleapis.com/* ]]; then
        return 22
    fi
    printf '%s' "$payload" > "$dest"
}
export -f curl sleep
export payload=good
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good && $(wc -l < fetches) == 2 ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(wc -l < fetches) == 2 ]]
echo corrupt > "cache/maven/$item"
if payload=bad bash prepare-robolectric.sh cache > output 2>&1; then
    echo 'Accepted an invalid runtime' >&2
    exit 1
fi
[[ $(cat "cache/maven/$item") == corrupt ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good ]]

cat > gradlew <<'GRADLE'
#!/usr/bin/env bash
echo "$LUNA_MAVEN_MIRROR" >> attempts
if [[ $result == transient && $LUNA_MAVEN_MIRROR == false ]]; then exit 0; fi
echo 'Unrelated output containing HTTP status code 429'
echo '* What went wrong:'
case "$result" in
    transient) echo 'Could not GET artifact. Received status code 429 from server' ;;
    plugin) echo 'Plugin Repositories (could not resolve plugin artifact)' ;;
    test) echo 'There were failing tests.' ;;
    missing) echo 'Could not GET artifact. Received status code 404 from server' ;;
esac
echo '* Try:'
exit 42
GRADLE
chmod +x gradlew
result=transient bash "$scripts/ci-gradle.sh" :check > output 2>&1
[[ $(cat attempts) == $'true\nfalse' ]]
for result in plugin test missing; do
    : > attempts
    : > waits
    status=0
    result=$result bash "$scripts/ci-gradle.sh" :check > output 2>&1 || status=$?
    [[ $status == 42 ]]
    if [[ $result == plugin ]]; then
        [[ $(cat attempts) == $'true\nfalse\ntrue' && $(cat waits) == $'10\n30' ]]
    else
        [[ $(cat attempts) == true && ! -s waits ]]
    fi
done
echo 'CI download and retry tests passed.'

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
