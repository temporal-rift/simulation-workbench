-- Cross-style baseline: restores one recording into a workbench database.
-- Run by restore-cross-style-baseline.sh after it loaded the recording's files into the restore_* staging tables.
-- One transaction: the run, its experiment and baseline rules document, its cases, one succeeded attempt per case
-- and the retained events of each succeeded game. Everything not exported is derived deterministically:
--   case_key, attempt_id and event_id  md5 of the case id (and the event's line in the export), read as a uuid
--   lane_fit                           the sha256 of the text 'restored', since no lane played the case again
--   source, partition_no, offset_no    'restored', 0 and the event's line in the export, so a game's events are read
--                                      back in the order the export wrote them
--   payload artifact digest            the sha256 of the payload text, as for any retained event
-- Seats, results and payloads keep their exported text exactly, so re-running the export scripts on the restored
-- database writes the exported files again byte for byte.

\set ON_ERROR_STOP on
BEGIN;

-- The small files arrive base64-encoded on one line, the case and event rows as one document per line.
CREATE TEMPORARY TABLE restore_files ON COMMIT DROP AS
SELECT convert_from(decode((SELECT doc FROM restore_final), 'base64'), 'UTF8')::json AS final_doc,
       convert_from(decode((SELECT doc FROM restore_experiment), 'base64'), 'UTF8')::json AS experiment_doc,
       convert_from(decode((SELECT doc FROM restore_baseline), 'base64'), 'UTF8') AS baseline_document;

CREATE TEMPORARY TABLE restore_context ON COMMIT DROP AS
SELECT (f.final_doc ->> 'runId')::uuid AS run_id,
       (f.final_doc ->> 'experimentId')::uuid AS experiment_id,
       f.final_doc ->> 'state' AS run_state,
       (f.final_doc ->> 'createdAt')::timestamptz AS run_created_at,
       (f.final_doc ->> 'startedAt')::timestamptz AS run_started_at,
       (f.final_doc ->> 'finishedAt')::timestamptz AS run_finished_at,
       (e.experiment_doc ->> 'experimentId')::uuid AS manifest_experiment_id,
       (e.experiment_doc -> 'manifest')::text AS manifest_json,
       e.experiment_doc ->> 'manifestDigest' AS manifest_digest,
       (e.experiment_doc ->> 'createdAt')::timestamptz AS experiment_created_at,
       e.experiment_doc -> 'manifest' ->> 'name' AS experiment_name,
       (e.experiment_doc -> 'manifest' ->> 'concurrency')::int AS concurrency,
       json_array_length(e.experiment_doc -> 'manifest' -> 'variants') AS variants,
       e.experiment_doc -> 'manifest' -> 'variants' -> 0 ->> 'label' AS variant_label,
       e.experiment_doc -> 'manifest' -> 'variants' -> 0 -> 'rulesArtifact' ->> 'digest' AS rules_artifact_digest,
       e.experiment_doc -> 'manifest' -> 'variants' -> 0 ->> 'effectiveRulesDigest' AS rules_digest,
       e.experiment_doc -> 'manifest' -> 'variants' -> 0 ->> 'effectiveContentDigest' AS content_digest,
       e.baseline_document AS baseline_document
FROM restore_files f, restore_files e;

DO $$
DECLARE c restore_context;
BEGIN
    SELECT * INTO c FROM restore_context;
    IF c.run_state <> 'COMPLETED' THEN
        RAISE EXCEPTION 'the recording run is %, not COMPLETED', c.run_state;
    END IF;
    IF c.experiment_id <> c.manifest_experiment_id THEN
        RAISE EXCEPTION 'the run names experiment %, the experiment file is %', c.experiment_id, c.manifest_experiment_id;
    END IF;
    IF c.variants <> 1 THEN
        RAISE EXCEPTION 'the manifest holds % variants; the restore handles exactly one', c.variants;
    END IF;
    IF encode(sha256(convert_to(c.baseline_document, 'UTF8')), 'hex') <> c.rules_artifact_digest THEN
        RAISE EXCEPTION 'the rules document is not the artifact % the manifest pins', c.rules_artifact_digest;
    END IF;
    IF EXISTS (SELECT 1 FROM run WHERE run_id = c.run_id) OR EXISTS (SELECT 1 FROM experiment WHERE experiment_id = c.experiment_id) THEN
        RAISE EXCEPTION 'run % or experiment % already exists in this database', c.run_id, c.experiment_id;
    END IF;
    IF EXISTS (SELECT 1 FROM restore_cases WHERE (doc::json ->> 'runId')::uuid <> c.run_id) THEN
        RAISE EXCEPTION 'a case row belongs to another run than %', c.run_id;
    END IF;
END $$;

INSERT INTO experiment (experiment_id, manifest_digest, manifest_json, name, created_at)
SELECT experiment_id, manifest_digest, manifest_json, experiment_name, experiment_created_at FROM restore_context;

INSERT INTO experiment_baseline (experiment_id, rules_artifact_digest, document)
SELECT experiment_id, rules_artifact_digest, baseline_document FROM restore_context;

INSERT INTO run (run_id, experiment_id, state, concurrency, created_at, started_at, finished_at)
SELECT run_id, experiment_id, run_state, concurrency, run_created_at, run_started_at, run_finished_at FROM restore_context;

INSERT INTO run_case (case_id, run_id, case_key, ordinal, variant_label, rules_digest, content_digest, lane_fit,
                      seed, player_count, seats_json, state, result_json, table_id)
SELECT (r.doc::json ->> 'caseId')::uuid,
       c.run_id,
       md5('case-key:' || (r.doc::json ->> 'caseId'))::uuid,
       r.line - 1,
       c.variant_label,
       c.rules_digest,
       c.content_digest,
       encode(sha256(convert_to('restored', 'UTF8')), 'hex'),
       r.doc::json ->> 'seed',
       (r.doc::json ->> 'playerCount')::int,
       (r.doc::json -> 'seats')::text,
       r.doc::json ->> 'state',
       CASE WHEN json_typeof(r.doc::json -> 'result') = 'null' THEN NULL ELSE (r.doc::json -> 'result')::text END,
       r.doc::json ->> 'tableId'
FROM restore_cases r, restore_context c;

INSERT INTO case_attempt (attempt_id, case_id, ordinal, state, game_id, started_at, finished_at)
SELECT md5('attempt:' || (r.doc::json ->> 'caseId'))::uuid,
       (r.doc::json ->> 'caseId')::uuid,
       1,
       'SUCCEEDED',
       (r.doc::json ->> 'gameId')::uuid,
       c.run_started_at,
       c.run_finished_at
FROM restore_cases r, restore_context c
WHERE r.doc::json ->> 'state' = 'SUCCEEDED' AND r.doc::json ->> 'gameId' IS NOT NULL;

INSERT INTO evidence_artifact (digest, media_type, content, created_at)
SELECT DISTINCT ON (encode(sha256(convert_to((ev.doc::json -> 'payload')::text, 'UTF8')), 'hex'))
       encode(sha256(convert_to((ev.doc::json -> 'payload')::text, 'UTF8')), 'hex'),
       'application/json',
       convert_to((ev.doc::json -> 'payload')::text, 'UTF8'),
       c.run_finished_at
FROM restore_events ev, restore_context c
ON CONFLICT (digest) DO NOTHING;

INSERT INTO evidence_event (scope_id, game_id, source, event_id, attempt_id, event_type, partition_no, offset_no,
                            payload_artifact, observed_at)
SELECT (ev.doc::json ->> 'caseId')::uuid,
       (ev.doc::json ->> 'gameId')::uuid,
       'restored',
       md5('event:' || (ev.doc::json ->> 'caseId') || ':' || ev.line)::uuid,
       md5('attempt:' || (ev.doc::json ->> 'caseId'))::uuid,
       ev.doc::json ->> 'type',
       0,
       ev.line,
       encode(sha256(convert_to((ev.doc::json -> 'payload')::text, 'UTF8')), 'hex'),
       c.run_finished_at
FROM restore_events ev, restore_context c;

COMMIT;
