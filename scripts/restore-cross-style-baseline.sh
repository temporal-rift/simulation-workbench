#!/usr/bin/env bash
# Restores the recorded cross-style baseline into a workbench database, so rescoreRun can address its three runs by
# their original run ids.
#
# Usage: restore-cross-style-baseline.sh RECORDING_DIR RULES_DOCUMENT POSTGRES_CONTAINER
#   RECORDING_DIR     the handed-over files: recording-{3,4,5}-{cases,events}.jsonl, -experiment.json, -final.json
#                     and SHA256SUMS
#   RULES_DOCUMENT    the baseline rules document the manifests pin (its sha256 must equal the digest of their
#                     rulesArtifact, which the restore checks)
#   POSTGRES_CONTAINER the container of the workbench database, whose schema the workbench has already migrated;
#                     set PSQL_COMMAND to reach another database, for example "psql -h localhost -U u -d db"
#
# Steps: verify every file against SHA256SUMS, load each recording into staging tables, restore it in one
# transaction (cross-style-restore.sql), check the case and seed counts and re-run the two export scripts on the
# restored database, which must write the handed-over case and event files again byte for byte. A recording that
# fails those checks is removed again (cross-style-remove.sql) and the script stops, so a failed restore never
# leaves an unchecked recording behind. A recording already in the database is only checked, so a run that stopped
# half way can be started again.
set -euo pipefail

dir="$1"
rules="$2"
postgres="$3"
root="$(cd "$(dirname "$0")" && pwd)"
psql_command="${PSQL_COMMAND:-docker exec -i $postgres psql -U temporal_rift -d temporal_rift}"
sql() { $psql_command -q -v ON_ERROR_STOP=1 "$@"; }

# Players, cases, seed base and seed blocks of each recording.
expected() {
  case "$1" in
    3) echo "3000 9600000 20" ;;
    4) echo "4000 9700000 40" ;;
    5) echo "5000 9800000 200" ;;
  esac
}

(cd "$dir" && sha256sum --check --strict SHA256SUMS)

load() {
  local n="$1"
  sql <<'DDL'
DROP TABLE IF EXISTS restore_cases, restore_events, restore_final, restore_experiment, restore_baseline;
CREATE TABLE restore_cases (line bigserial PRIMARY KEY, doc text NOT NULL);
CREATE TABLE restore_events (line bigserial PRIMARY KEY, doc text NOT NULL);
CREATE TABLE restore_final (doc text NOT NULL);
CREATE TABLE restore_experiment (doc text NOT NULL);
CREATE TABLE restore_baseline (doc text NOT NULL);
DDL
  # One document per line: the CSV quote and delimiter are control characters a JSON line never holds.
  local copy="WITH (FORMAT csv, QUOTE E'\\x01', DELIMITER E'\\x02')"
  sql -c "\\copy restore_cases(doc) FROM STDIN $copy" < "$dir/recording-$n-cases.jsonl"
  sql -c "\\copy restore_events(doc) FROM STDIN $copy" < "$dir/recording-$n-events.jsonl"
  base64 -w0 "$dir/recording-$n-final.json" | sql -c "\\copy restore_final(doc) FROM STDIN"
  base64 -w0 "$dir/recording-$n-experiment.json" | sql -c "\\copy restore_experiment(doc) FROM STDIN"
  base64 -w0 "$rules" | sql -c "\\copy restore_baseline(doc) FROM STDIN"
}

check() {
  local n="$1" run="$2" cases base blocks
  read -r cases base blocks <<< "$(expected "$n")"
  local found
  found="$(sql -At -v "run_id=$run" <<'QUERY'
SELECT count(*) || ' ' || count(*) FILTER (WHERE state = 'SUCCEEDED') || ' ' || count(DISTINCT seed) || ' '
       || min(seed::bigint) || ' ' || max(seed::bigint) FROM run_case WHERE run_id = :'run_id'::uuid;
QUERY
)"
  local want="$cases $cases $blocks $base $((base + blocks - 1))"
  if [[ "$found" != "$want" ]]; then
    echo "recording $n: cases/succeeded/seeds/first/last is '$found', expected '$want'" >&2
    return 1
  fi
  echo "recording $n: $cases succeeded cases, seeds $base to $((base + blocks - 1))"
}

roundtrip() {
  local n="$1" run="$2"
  for kind in cases evidence; do
    local file="$dir/recording-$n-${kind/evidence/events}.jsonl" written
    written="$(sql -At -v "run_id=$run" < "$root/cross-style-$kind.sql" | sha256sum | cut -d' ' -f1)"
    if [[ "$written" != "$(sha256sum "$file" | cut -d' ' -f1)" ]]; then
      echo "recording $n: the restored $kind do not export back to $(basename "$file")" >&2
      return 1
    fi
  done
  echo "recording $n: the exports of the restored database equal the handed-over files"
}

restored() {
  [[ "$(sql -At -v "run_id=$1" <<'QUERY'
SELECT count(*) FROM run WHERE run_id = :'run_id'::uuid;
QUERY
)" != 0 ]]
}

verify() { check "$1" "$2" && roundtrip "$1" "$2"; }

for n in 3 4 5; do
  run="$(sed -n 's/.*"runId" *: *"\([^"]*\)".*/\1/p' "$dir/recording-$n-final.json" | head -n 1)"
  if restored "$run"; then
    echo "recording $n: already restored, checking it"
    verify "$n" "$run"
    continue
  fi
  load "$n"
  sql < "$root/cross-style-restore.sql"
  sql -c "DROP TABLE restore_cases, restore_events, restore_final, restore_experiment, restore_baseline"
  if ! verify "$n" "$run"; then
    echo "recording $n: removing it again" >&2
    sql -v "run_id=$run" < "$root/cross-style-remove.sql"
    exit 1
  fi
done
