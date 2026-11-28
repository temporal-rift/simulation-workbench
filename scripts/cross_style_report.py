#!/usr/bin/env python3
"""Assemble the cross-style campaign report from run reports and void analysis.

Usage: python scripts/cross_style_report.py --report 3:REPORT.json --voids 3:VOIDS.json
       --events 3:EVENTS.jsonl [--report 4:... --voids 4:... --events 4:...] OUTPUT_DIR
Reads pooled per-table cohorts (win ratios, score-reason occurrences, voided-bet
rates, specials, paradox metrics), same-target void groups, and chain-completion
timing from event payloads. Marks cells wider than the 0.10 half-width objective
as imprecise and [0, 0] bootstraps as inconclusive.
"""

import argparse
import json
import sys
from pathlib import Path

from play_style_evidence import read_json, read_jsonl, write_json

HALF_WIDTH_OBJECTIVE = 0.10
REPORT_METRICS = {"faction_win_rate", "reason_occurrences_per_era", "bet_voided_rate_per_era",
                  "special_attempts", "special_accepts", "special_submission_rejections",
                  "special_resolution_rejections", "bets_placed", "bets_scored",
                  "paradox_findings", "paradoxes_resolved", "paradoxes_cascaded",
                  "distinct_cascaded_events", "paradox_resolution_rate", "paradox_cascade_rate"}
CHAIN_REASONS = {"CHAIN_LINK_ADDED", "CHAIN_LINK_MISSED", "CHAIN_COMPLETED", "CHAIN_BROKEN"}
ERASER_CREDIT_REASONS = {"ANNIHILATED_OUTCOME", "ANNIHILATION_WASTED"}


def parse_sized(values):
    parsed = {}
    for value in values:
        try:
            players, path = value.split(":", 1)
            parsed[int(players)] = path
        except ValueError:
            raise ValueError(f"Expected N:path, got {value!r}")
    if set(parsed) != {3, 4, 5}:
        raise ValueError("Need exactly one file per player count (3, 4, 5)")
    return parsed


def _interval(metric):
    interval = metric.get("interval") or {}
    return interval.get("lower"), interval.get("upper")


def _precision(metric):
    low, high = _interval(metric)
    if low is None:
        return "imprecise"
    if low == 0 and high == 0 and metric.get("value") == 0:
        return "inconclusive"
    if (high - low) / 2 > HALF_WIDTH_OBJECTIVE:
        return "imprecise"
    return "ok"


def pooled_metrics(report):
    tables = {}
    for cohort in report["cohorts"]:
        if cohort.get("factionSet") is not None or cohort.get("seatIndex") is not None:
            continue
        table = tables.setdefault(cohort["tableId"], {"playerCount": cohort["playerCount"], "metrics": []})
        for metric in cohort.get("metrics", []):
            if metric.get("name") not in REPORT_METRICS:
                continue
            tables[cohort["tableId"]]["metrics"].append({**metric, "precision": _precision(metric)})
    return tables


def criterion_measures(tables, voids):
    eraser = [m for t in tables.values() for m in t["metrics"]
              if m["name"] == "reason_occurrences_per_era"
              and (m.get("dimensions") or {}).get("faction") == "ERASERS"
              and (m.get("dimensions") or {}).get("score_reason") in ERASER_CREDIT_REASONS]
    attempts = [m for t in tables.values() for m in t["metrics"]
                if m["name"] in ("special_attempts", "special_accepts")
                and (m.get("dimensions") or {}).get("specialAction") == "ANNIHILATE"]
    links = [m for t in tables.values() for m in t["metrics"]
             if m["name"] in ("reason_occurrences_per_era", "bets_placed", "bets_scored", "bet_voided_rate_per_era")
             and (m.get("dimensions") or {}).get("faction") == "WEAVERS"]
    corrupt = [m for t in tables.values() for m in t["metrics"]
               if m["name"] == "reason_occurrences_per_era"
               and (m.get("dimensions") or {}).get("score_reason") == "CORRUPTED_OPPONENT_CARD"]
    return {"annihilateCredit": {"occurrences": eraser, "attemptsAccepts": attempts},
            "resolvedLinkMisses": {"weaverBetMetrics": links},
            "confirmedCorruptCredit": {"occurrences": corrupt},
            "sameTargetVoids": voids.get("summary", {})}


def chain_timing(events_path):
    timing = {}
    for row in read_jsonl(events_path):
        if row["type"] != "ScoresUpdated":
            continue
        for update in row["payload"]["updates"]:
            for reason in update["reason"].split(","):
                if reason == "CHAIN_COMPLETED":
                    timing[row["payload"]["eraNumber"]] = timing.get(row["payload"]["eraNumber"], 0) + 1
    return dict(sorted(timing.items()))


def tapestry_use(tables):
    return [m for t in tables.values() for m in t["metrics"]
            if m["name"].startswith("special_") and (m.get("dimensions") or {}).get("specialAction") == "TAPESTRY"]


def gaps(data):
    gaps = []
    incomplete = sum(v["summary"]["incompleteGroups"] for v in data["voids"].values())
    if incomplete:
        gaps.append(f"{incomplete} same-target void groups lack settlement records for a voided seat; "
                    "their target attribution is unverified")
    inconclusive = [(size, table, m["dimensions"]["faction"])
                    for size, tables in data["tables"].items() for table, content in tables.items()
                    for m in content["metrics"]
                    if m["name"] == "faction_win_rate" and m["precision"] == "inconclusive"]
    for size, table, faction in inconclusive:
        gaps.append(f"{size}p {table} {faction}: win ratio [0, 0], inconclusive")
    imprecise = [(size, table) for size, tables in data["tables"].items() for table, content in tables.items()
                 for m in content["metrics"]
                 if m["name"] == "faction_win_rate" and m["precision"] == "imprecise"]
    for size, table in sorted(set(imprecise)):
        gaps.append(f"{size}p {table}: a win-ratio cell misses the 0.10 half-width objective")
    if not gaps:
        gaps.append("No structural gaps: every void group is verifiable and every win-ratio cell meets the objective "
                    "except the listed inconclusive ones")
    return gaps


def build(reports, voids_files, events_files):
    data = {"tables": {}, "voids": {}, "chainTiming": {}}
    for size in (3, 4, 5):
        report = read_json(reports[size])
        data["tables"][size] = pooled_metrics(report)
        data["voids"][size] = read_json(voids_files[size])
        data["chainTiming"][size] = chain_timing(events_files[size])
    measures = {size: criterion_measures(data["tables"][size], data["voids"][size]) for size in (3, 4, 5)}
    tapestry = {size: tapestry_use(data["tables"][size]) for size in (3, 4, 5)}
    return {"precisionObjective": HALF_WIDTH_OBJECTIVE, "tables": data["tables"],
            "criterionMeasures": measures, "chainCompletionTiming": data["chainTiming"],
            "tapestryUse": tapestry, "gaps": gaps(data)}


def render_markdown(data):
    lines = ["# Cross-style baseline campaign report", "",
             f"Precision objective: 95% interval half-width {data['precisionObjective']} on the win ratio, "
             "per faction, size and table.", ""]
    for size in (3, 4, 5):
        lines.append(f"## {size} players")
        for table, content in data["tables"][size].items():
            ratios = []
            for m in content["metrics"]:
                if m["name"] != "faction_win_rate":
                    continue
                interval = m.get("interval") or {}
                band = ("no interval" if interval.get("lower") is None
                        else f"[{interval['lower']:.3f}, {interval['upper']:.3f}]")
                flag = "" if m["precision"] == "ok" else " " + m["precision"]
                ratios.append(f"{m['dimensions']['faction']} {m['value']:.3f} {band}{flag}")
            lines.append(f"- {table}: " + "; ".join(ratios))
        summary = data["criterionMeasures"][size]["sameTargetVoids"]
        lines.append(f"- same-target void groups: {summary['groups']} "
                     f"({summary['verifiableGroups']} verifiable, {summary['incompleteGroups']} incomplete, "
                     f"{summary['erasureAttributedGroups']} erasure-attributed)")
        lines.append(f"- chain completions by era: {data['chainCompletionTiming'][size]}")
        lines.append("")
    lines.append("## Evidence gaps")
    lines.extend(f"- {gap}" for gap in data["gaps"])
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", action="append", default=[], help="N:path, one per size")
    parser.add_argument("--voids", action="append", default=[], help="N:path, one per size")
    parser.add_argument("--events", action="append", default=[], help="N:path, one per size")
    parser.add_argument("output", type=Path)
    args = parser.parse_args(argv)
    data = build(parse_sized(args.report), parse_sized(args.voids), parse_sized(args.events))
    args.output.mkdir(parents=True, exist_ok=True)
    write_json(args.output / "campaign-report.json", data)
    (args.output / "campaign-report.md").write_text(render_markdown(data), encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
