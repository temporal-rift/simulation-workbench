#!/usr/bin/env python3
"""Flat control of a recorded cross-style baseline, from its exported rows alone.

Usage: python scripts/verify_cross_style_flat_control.py ENGINE.json CASES.jsonl EVENTS.jsonl OUTPUT.json
ENGINE.json holds {"maxEras": N, "reasonPoints": [{"scoreReason": R, "points": P}]} at the recorded rule values.
CASES.jsonl rows come from cross-style-cases.sql; EVENTS.jsonl rows come from cross-style-evidence.sql.

Every score reason a seat recorded in an era is priced at the recorded value (a joined record split, the
NO_SCORE_CHANGE marker skipped), summed per seat and compared with the case's recorded final score. The seats with
the highest total are then compared with the recorded winners: a difference is explained only when the highest total
is tied and the recorded winner is one of the tied seats, the case where the recorded winner came from a tiebreak
instead of the total.
"""

import argparse
import itertools
import json
import sys
from pathlib import Path

NO_SCORE_CHANGE = "NO_SCORE_CHANGE"


def read_jsonl(path):
    with Path(path).open(encoding="utf-8") as handle:
        for line in handle:
            if line.strip():
                yield json.loads(line)


def price(engine):
    return {item["scoreReason"]: item["points"] for item in engine["reasonPoints"]}


def seat_totals(case, events, prices, unpriced):
    """The priced total of every seat of the case, from its ScoresUpdated events."""
    seat_of_faction = {seat["faction"]: seat["seatIndex"] for seat in case["seats"]}
    seat_of_player = {}
    for event in events:
        if event["type"] == "FactionAssigned":
            seat_of_player[event["payload"]["playerId"]] = seat_of_faction.get(event["payload"]["faction"])
    totals = {seat["seatIndex"]: 0 for seat in case["seats"]}
    eras = case["result"]["eras"]
    for event in events:
        if event["type"] != "ScoresUpdated" or event["payload"]["eraNumber"] > eras:
            continue
        for update in event["payload"]["updates"]:
            seat = seat_of_player.get(update["playerId"])
            for reason in update["reason"].split(","):
                if reason == NO_SCORE_CHANGE:
                    continue
                if reason not in prices:
                    unpriced.add(reason)
                elif seat is not None:
                    totals[seat] += prices[reason]
    return totals


def check_case(case, events, prices, report):
    result = case["result"]
    totals = seat_totals(case, events, prices, report["unpricedReasons"])
    recorded = {score["seatIndex"]: score["score"] for score in result["finalScores"]}
    if totals != recorded:
        report["scoreMismatches"] += 1
        report["scoreMismatchCases"].append(case["caseId"])
    best = max(totals.values())
    highest = {seat for seat, total in totals.items() if total == best}
    winners = {winner["seatIndex"] for winner in result["winners"]}
    if highest != winners:
        if winners and len(highest) > 1 and winners <= highest:
            report["winnerDifferencesSettledByTie"] += 1
        else:
            report["winnerDifferencesUnexplained"] += 1
            report["unexplainedCases"].append(case["caseId"])


def verify(engine, cases, events):
    prices = price(engine)
    report = {"cases": 0, "succeededCases": 0, "scoreMismatches": 0, "scoreMismatchCases": [],
              "winnerDifferencesSettledByTie": 0, "winnerDifferencesUnexplained": 0, "unexplainedCases": [],
              "unpricedReasons": set(), "casesWithoutEvents": 0, "byTable": {}}
    wanted = {}
    for case in cases:
        report["cases"] += 1
        if case["state"] == "SUCCEEDED" and case.get("gameId"):
            report["succeededCases"] += 1
            report["byTable"][case["tableId"]] = report["byTable"].get(case["tableId"], 0) + 1
            wanted[case["caseId"]] = case
    for case_id, rows in itertools.groupby(events, key=lambda row: row["caseId"]):
        case = wanted.pop(case_id, None)
        if case is not None:
            check_case(case, list(rows), prices, report)
    report["casesWithoutEvents"] = len(wanted)
    report["unpricedReasons"] = sorted(report["unpricedReasons"])
    report["byTable"] = dict(sorted(report["byTable"].items()))
    report["flatControlHolds"] = (report["scoreMismatches"] == 0 and not report["unpricedReasons"]
                                  and report["casesWithoutEvents"] == 0
                                  and report["winnerDifferencesUnexplained"] == 0)
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine")
    parser.add_argument("cases")
    parser.add_argument("events")
    parser.add_argument("output")
    args = parser.parse_args(argv)
    engine = json.loads(Path(args.engine).read_text(encoding="utf-8"))
    report = verify(engine, list(read_jsonl(args.cases)), read_jsonl(args.events))
    Path(args.output).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: value for key, value in report.items()
                      if key not in ("scoreMismatchCases", "unexplainedCases")}, indent=2))
    return 0 if report["flatControlHolds"] else 1


if __name__ == "__main__":
    sys.exit(main())
