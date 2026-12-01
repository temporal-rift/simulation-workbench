-- Cross-style baseline: removes one restored recording, for the restore script to undo a recording that failed its
-- checks. Run with -v run_id=<uuid>. It deletes the retained events the restore wrote, the run with its cases and
-- attempts and the experiment once no run uses it. The event payloads stay: they are content-addressed, the restore
-- inserts them with ON CONFLICT DO NOTHING, and deleting them would scan the unindexed referencing tables once per row.

\set ON_ERROR_STOP on
BEGIN;

CREATE TEMPORARY TABLE restored_experiment ON COMMIT DROP AS
SELECT experiment_id FROM run WHERE run_id = :'run_id'::uuid;

DELETE FROM evidence_event
WHERE source = 'restored' AND scope_id IN (SELECT case_id FROM run_case WHERE run_id = :'run_id'::uuid);

DELETE FROM run WHERE run_id = :'run_id'::uuid;

DELETE FROM experiment
WHERE experiment_id IN (SELECT experiment_id FROM restored_experiment)
  AND NOT EXISTS (SELECT 1 FROM run WHERE run.experiment_id = experiment.experiment_id);

COMMIT;
