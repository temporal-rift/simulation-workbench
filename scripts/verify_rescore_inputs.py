#!/usr/bin/env python3
"""Verify retained case evidence is readable by rescoreRun, without a workbench.

Usage: python scripts/verify_rescore_inputs.py ENGINE.json CASES.jsonl EVENTS.jsonl OUTPUT.json
ENGINE.json holds {"maxEras": N, "reasonPoints": [{"scoreReason": R, "points": P}]}.
CASES.jsonl rows come from cross-style-cases.sql; EVENTS.jsonl rows come from
cross-style-evidence.sql. The check mirrors the rescore read path: every game
needs a faction per seat, every recorded score reason must be priced by the
engine (otherwise rescore refuses the run), and a game counts as truncated
unless it reached the final era or ended in TIMELINE_COLLAPSED.
"""

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path

from play_style_evidence import read_json, read_jsonl, write_json


def _game_factions(rows):
    factions = {}
    for row in rows:
        if row["type"] != "FactionAssigned":
            continue
        factions[(row["gameId"], row["payload"]["playerId"])] = row["payload"]["faction"]
    return factions


def _game_settlements(rows):
    settlements = defaultdict(set)
    for row in rows:
        payload = row["payload"]
        if row["type"] != "ScoresUpdated":
            continue
        for update in payload["updates"]:
            for reason in update["reason"].split(","):
                settlements[(row["gameId"], update["playerId"], payload["eraNumber"])].add(reason)
    return settlements


def verify(engine, cases, rows):
    priced = {item["scoreReason"] for item in engine["reasonPoints"]}
    max_eras = engine["maxEras"]
    factions = _game_factions(rows)
    settlements = _game_settlements(rows)
    recorded_reasons = {reason for reasons in settlements.values() for reason in reasons}
    # Rescore itself filters NO_SCORE_CHANGE before pricing (RecordedGames).
    unpriced = sorted(recorded_reasons - priced - {"NO_SCORE_CHANGE"})
    case_games = {case["caseId"]: case["gameId"] for case in cases
                  if case["state"] == "SUCCEEDED" and case.get("gameId")}
    settled_games = {game for game, _, _ in settlements}
    uncovered_games = sorted(game for game in case_games.values() if game not in settled_games)
    missing_factions = sorted({player for (game, player, _) in settlements
                               if (game, player) not in factions})
    judged = truncated = 0
    by_table = defaultdict(lambda: {"games": 0, "judged": 0, "truncated": 0})
    for case in cases:
        if case["state"] != "SUCCEEDED" or not case.get("gameId"):
            continue
        result = case.get("result") or {}
        eras = result.get("eras", 0)
        cell = by_table[case["tableId"]]
        cell["games"] += 1
        if eras >= 1 and (eras >= max_eras or result.get("endReason") == "TIMELINE_COLLAPSED"):
            judged += 1
            cell["judged"] += 1
        else:
            truncated += 1
            cell["truncated"] += 1
    return {"games": sum(cell["games"] for cell in by_table.values()), "judged": judged,
            "truncated": truncated, "unpricedReasons": unpriced,
            "casesMissingFactions": missing_factions, "uncoveredGames": uncovered_games,
            "byTable": dict(sorted(by_table.items())),
            "readable": not unpriced and not missing_factions and not uncovered_games}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    parser.add_argument("cases", type=Path)
    parser.add_argument("events", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args(argv)
    result = verify(read_json(args.engine), read_jsonl(args.cases), read_jsonl(args.events))
    write_json(args.output, result)
    return 0


if __name__ == "__main__":
    sys.exit(main())
