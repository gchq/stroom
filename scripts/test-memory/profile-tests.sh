#!/usr/bin/env bash
#
# Runs Stroom's tests while recording memory use, then reports which test classes and tests
# used the most. Nothing in the build is changed: a Gradle init script adds a JUnit listener.
#
# Usage: scripts/test-memory/profile-tests.sh [options] [-- gradle args]
#
# Options:
#   --isolated        One test class per JVM, one JVM at a time. Slow, but each class's numbers
#                     are its own. Same as --workers 1 --fork-every 1.
#   --workers N       Gradle --max-workers (default: Gradle's default, the number of CPUs).
#   --fork-every N    Start a new test JVM after N test classes.
#   --heap SIZE       Max heap for each test JVM, e.g. 2g (default: the build's own setting).
#   --nmt             Turn on native memory tracking in the test JVMs, to see off-heap use.
#   --tmp-dir DIR     java.io.tmpdir for the test JVMs, e.g. a disk dir when /tmp is tmpfs.
#   --mem-limit SIZE  Run the whole build in a systemd scope capped at SIZE (e.g. 20G), so if
#                     it runs out the build is killed rather than the desktop freezing.
#   --daemon          Use the Gradle daemon (default: --no-daemon, so the run is self-contained).
#   --out DIR         Where to write the results (default: ~/stroom-test-memory/<time>).
#   --top N           Rows per table in the report (default 25).
#
# Gradle args default to "clean test". Examples:
#   scripts/test-memory/profile-tests.sh --mem-limit 24G               # as the dev runs it
#   scripts/test-memory/profile-tests.sh --isolated --nmt -- :stroom-lmdb:test
#   scripts/test-memory/profile-tests.sh --isolated -- test --tests '*LmdbDataStore*'
#
# Re-run the report alone with: scripts/test-memory/report.py <out dir>

set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_dir="$(cd "${script_dir}/../.." && pwd)"

workers=""
fork_every=""
heap=""
nmt=false
tmp_dir=""
mem_limit=""
daemon=false
out_dir=""
top=25

while [[ $# -gt 0 ]]; do
  case "$1" in
    --isolated) workers=1; fork_every=1; shift ;;
    --workers) workers="$2"; shift 2 ;;
    --fork-every) fork_every="$2"; shift 2 ;;
    --heap) heap="$2"; shift 2 ;;
    --nmt) nmt=true; shift ;;
    --tmp-dir) tmp_dir="$2"; shift 2 ;;
    --mem-limit) mem_limit="$2"; shift 2 ;;
    --daemon) daemon=true; shift ;;
    --out) out_dir="$2"; shift 2 ;;
    --top) top="$2"; shift 2 ;;
    -h|--help) sed -n '3,30p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    --) shift; break ;;
    *) break ;;
  esac
done
gradle_args=("$@")
if [[ ${#gradle_args[@]} -eq 0 ]]; then
  gradle_args=(clean test)
fi

# Outside the repo, as 'clean' deletes build dirs
out_dir="${out_dir:-${HOME}/stroom-test-memory/$(date +%Y%m%d_%H%M%S)}"
mkdir -p "${out_dir}/listener" "${out_dir}/jar"
out_dir="$(cd "${out_dir}" && pwd)"

# ---- Build the listener jar --------------------------------------------------------------
gradle_home="${GRADLE_USER_HOME:-${HOME}/.gradle}"
junit_version="$(grep -E '^junit-jupiter *=' "${repo_dir}/gradle/libs.versions.toml" \
  | sed -E 's/.*"([^"]+)".*/\1/')"
find_jar() {
  find "${gradle_home}/caches/modules-2/files-2.1/org.junit.platform/$1/${junit_version}" \
    -name "$1-${junit_version}.jar" 2>/dev/null | head -1
}
cp=""
for artifact in junit-platform-launcher junit-platform-engine junit-platform-commons; do
  jar="$(find_jar "${artifact}")"
  if [[ -z "${jar}" ]]; then
    echo "Can't find ${artifact} ${junit_version} in ${gradle_home}. Run a Gradle build first." >&2
    exit 1
  fi
  cp="${cp:+${cp}:}${jar}"
done
classes_dir="${out_dir}/jar/classes"
mkdir -p "${classes_dir}"
javac -nowarn -Xlint:none -d "${classes_dir}" -cp "${cp}" \
  "${script_dir}/src/stroom/testmem/MemProfileListener.java" 2>&1 \
  | grep -v 'apiguardian\|^warning\|^[0-9]* warning' || true
cp -r "${script_dir}/src/META-INF" "${classes_dir}/"
listener_jar="${out_dir}/jar/mem-profile-listener.jar"
jar --create --file "${listener_jar}" -C "${classes_dir}" .

# ---- Gradle command ----------------------------------------------------------------------
cmd=("${repo_dir}/gradlew" --init-script "${script_dir}/init.gradle"
  "-PmemProfileJar=${listener_jar}" "-PmemProfileDir=${out_dir}/listener" --continue)
[[ "${daemon}" == true ]] || cmd+=(--no-daemon)
[[ -n "${workers}" ]] && cmd+=("--max-workers=${workers}")
[[ -n "${fork_every}" ]] && cmd+=("-PmemProfileForkEvery=${fork_every}")
[[ -n "${workers}" ]] && cmd+=("-PmemProfileForks=${workers}")
[[ -n "${heap}" ]] && cmd+=("-PmemProfileHeap=${heap}")
[[ "${nmt}" == true ]] && cmd+=("-PmemProfileNmt=true")
if [[ -n "${tmp_dir}" ]]; then
  mkdir -p "${tmp_dir}"
  cmd+=("-PmemProfileTmpDir=$(cd "${tmp_dir}" && pwd)")
fi
cmd+=("${gradle_args[@]}")

if [[ -n "${mem_limit}" ]]; then
  if [[ "${daemon}" == true ]]; then
    echo "Note: with --daemon an already running daemon is outside the memory limit." >&2
  fi
  cmd=(systemd-run --user --scope --quiet -p "MemoryMax=${mem_limit}" -p MemorySwapMax=0
    "${cmd[@]}")
fi

printf '%q ' "${cmd[@]}" > "${out_dir}/command.txt"
echo "Results: ${out_dir}"
echo "Running: $(cat "${out_dir}/command.txt")"

# ---- Run with the sampler alongside --------------------------------------------------------
python3 "${script_dir}/sampler.py" "${out_dir}" 1 "${tmp_dir:-${TMPDIR:-/tmp}}" &
sampler_pid=$!
trap 'kill "${sampler_pid}" 2>/dev/null || true' EXIT

set +e
(cd "${repo_dir}" && "${cmd[@]}") 2>&1 | tee "${out_dir}/gradle.log"
status=${PIPESTATUS[0]}
set -e

kill "${sampler_pid}" 2>/dev/null || true
wait "${sampler_pid}" 2>/dev/null || true

echo
echo "Gradle exit status: ${status}"
python3 "${script_dir}/report.py" "${out_dir}" "${top}"
echo
echo "Report: ${out_dir}/report.txt (full rows in classes.csv and tests.csv)"
exit "${status}"
