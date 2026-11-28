#!/usr/bin/env python3
"""Assemble the cross-style campaign report from run reports and void analysis.

Usage: python scripts/cross_style_report.py --report 3:REPORT.json --voids 3:VOIDS.json
       --events 3:EVENTS.jsonl --cases 3:CASES.jsonl
       --report 4:REPORT.json --voids 4:VOIDS.json --events 4:EVENTS.jsonl --cases 4:CASES.jsonl
       --report 5:REPORT.json --voids 5:VOIDS.json --events 5:EVENTS.jsonl --cases 5:CASES.jsonl OUTPUT_DIR
Reads pooled per-table cohorts (score-reason occurrences, voided-bet
rates, specials, paradox metrics, ending causes), same-target void groups with
per-table summaries, chain-completion timing from event payloads, and per-table
truncation counts plus per-faction per-digest exposure from case rows. Marks
win-ratio cells wider than the 0.10 half-width objective as imprecise and
[0, 0] bootstraps as inconclusive. The precision target applies to the reported
win ratio as is; no normalized shares are computed.
"""

import argparse
import random
import sys
from collections import Counter, defaultdict
from pathlib import Path

from analyze_play_styles import ANALYSIS_SEED, RESAMPLES, percentile
from play_style_evidence import read_json, read_jsonl, write_json

HALF_WIDTH_OBJECTIVE = 0.10
REPORT_METRICS = {"faction_win_rate", "reason_occurrences_per_era", "bet_voided_rate_per_era",
                  "special_attempts", "special_accepts", "special_submission_rejections",
                  "special_resolution_rejections", "bets_placed", "bets_scored",
                  "paradox_findings", "paradoxes_resolved", "paradoxes_cascaded",
                  "distinct_cascaded_events", "paradox_resolution_rate", "paradox_cascade_rate",
                  "ending_cause_rate", "no_winner_rate", "shared_win_rate", "eras"}


def parse_sized(values):
    parsed = {}
    for value in values:
        try:
            players, path = value.split(":", 1)
            players = int(players)
        except ValueError:
            raise ValueError(f"Expected N:path, got {value!r}")
        if players in parsed:
            raise ValueError("Need exactly one file per player count (3, 4 and 5)")
        if not path:
            raise ValueError(f"Expected N:path, got {value!r}")
        parsed[players] = path
    if set(parsed) != {3, 4, 5}:
        raise ValueError("Need exactly one file per player count (3, 4 and 5)")
    return parsed


def _interval(metric):
    interval = metric.get("interval") or {}
    return interval.get("lower"), interval.get("upper")


def _precision(metric):
    low, high = _interval(metric)
    if low is None:
        return "imprecise"
    if (high - low) / 2 > HALF_WIDTH_OBJECTIVE:
        return "imprecise"
    return "ok"


def _dimensions(metric):
    return metric.get("dimensions") or {}


def pooled_tables(report):
    tables = {}
    for cohort in report["cohorts"]:
        if cohort.get("factionSet") is not None or cohort.get("seatIndex") is not None:
            continue
        content = tables.setdefault(cohort["tableId"], {"playerCount": cohort["playerCount"],
                                                        "caseCounts": cohort.get("caseCounts", {}),
                                                        "metrics": [], "endingCauses": {},
                                                        "meanEras": None})
        for metric in cohort.get("metrics", []):
            if metric.get("name") not in REPORT_METRICS:
                continue
            if metric["name"] == "ending_cause_rate":
                content["endingCauses"][_dimensions(metric).get("endReason")] = metric.get("value")
            elif metric["name"] == "eras" and not _dimensions(metric):
                content["meanEras"] = metric.get("value")
            content["metrics"].append(metric)
    return tables


def win_ratios(cases, player_count):
    tallies = defaultdict(lambda: defaultdict(lambda: [0.0, 0]))
    for case in cases:
        if case["state"] != "SUCCEEDED":
            continue
        winners = case["result"]["winners"]
        winning_seats = {winner["seatIndex"] for winner in winners}
        for seat in case["seats"]:
            tally = tallies[case["tableId"], seat["faction"]][case["seed"]]
            if seat["seatIndex"] in winning_seats:
                tally[0] += player_count / len(winning_seats)
            tally[1] += 1

    by_table = defaultdict(list)
    for (table, faction), blocks in sorted(tallies.items()):
        block_totals = [blocks[seed] for seed in sorted(blocks, key=int)]
        numerator = sum(wins for wins, _ in block_totals)
        denominator = sum(seats for _, seats in block_totals)
        cell = {"faction": faction, "value": numerator / denominator,
                "independentBlocks": len(block_totals), "seatGames": denominator, "interval": None}
        if numerator and len(block_totals) >= 2:
            randomizer = random.Random(ANALYSIS_SEED)
            samples = []
            for _ in range(RESAMPLES):
                drawn = randomizer.choices(block_totals, k=len(block_totals))
                samples.append(sum(wins for wins, _ in drawn) / sum(seats for _, seats in drawn))
            cell["interval"] = {"level": 0.95, "lower": percentile(samples, 0.025),
                                "upper": percentile(samples, 0.975), "method": "BLOCK_BOOTSTRAP"}
        cell["precision"] = "inconclusive" if numerator == 0 else _precision(cell)
        by_table[table].append(cell)
    return by_table


def _reasons(table, factions, names):
    return [m for m in table["metrics"] if m["name"] == "reason_occurrences_per_era"
            and (factions is None or _dimensions(m).get("faction") in factions)
            and _dimensions(m).get("scoreReason") in names]


def _specials(table, action, names):
    return [m for m in table["metrics"] if m["name"] in names
            and _dimensions(m).get("specialAction") == action]


def _weaver_bets(table, names):
    return [m for m in table["metrics"] if m["name"] in names
            and _dimensions(m).get("faction") == "WEAVERS"]


def criterion_measures(table, voids_summary):
    return {"annihilateCredit": {
                "kept": _reasons(table, {"ERASERS"}, {"ANNIHILATED_OUTCOME"}),
                "wasted": _reasons(table, {"ERASERS"}, {"ANNIHILATION_WASTED"}),
                "attemptsAccepts": _specials(table, "ANNIHILATE", {"special_attempts", "special_accepts"})},
            "resolvedLinkMisses": {
                "missed": _reasons(table, {"WEAVERS"}, {"CHAIN_LINK_MISSED"}),
                "placedScoredVoided": _weaver_bets(
                    table, {"bets_placed", "bets_scored", "bet_voided_rate_per_era"})},
            "confirmedCorruptCredit": {
                "occurrences": _reasons(table, None, {"CORRUPTED_OPPONENT_CARD"})},
            "sameTargetVoids": voids_summary}


def chain_timing(events_path):
    timing = {}
    for row in read_jsonl(events_path):
        if row["type"] != "ScoresUpdated":
            continue
        for update in row["payload"]["updates"]:
            if "CHAIN_COMPLETED" in update["reason"].split(","):
                era = row["payload"]["eraNumber"]
                timing[era] = timing.get(era, 0) + 1
    return dict(sorted(timing.items()))


def truncation_counts(cases):
    counts = {}
    for case in cases:
        if case["state"] != "SUCCEEDED" or not case.get("gameId"):
            continue
        result = case.get("result") or {}
        cell = counts.setdefault(case["tableId"], {"games": 0, "shortGames": 0,
                                                    "collapsedShort": 0, "truncated": 0})
        cell["games"] += 1
        if (result.get("eras") or 0) < 5:
            cell["shortGames"] += 1
            if result.get("endReason") == "TIMELINE_COLLAPSED" and result.get("eras", 0) > 0:
                cell["collapsedShort"] += 1
            else:
                cell["truncated"] += 1
    return counts


def exposure_counts(cases):
    exposure = {}
    for case in cases:
        if case["state"] != "SUCCEEDED":
            continue
        for seat in case.get("seats", []):
            key = (case["tableId"], seat["faction"], seat["policyDigest"])
            exposure[key] = exposure.get(key, 0) + 1
    nested = {}
    for (table, faction, digest), count in sorted(exposure.items()):
        nested.setdefault(table, {}).setdefault(faction, {})[digest] = count
    return nested


def tapestry_use(table):
    return [m for m in table["metrics"]
            if m["name"].startswith("special_") and _dimensions(m).get("specialAction") == "TAPESTRY"]


def gaps(data):
    found = ["read-service source revision in the pinned manifests is the value served by the lane "
             "bundle, not a verified full commit SHA; the pinned image digests (sha256 of the jars) "
             "were verified instead, and the manifests are kept byte-identical to preserve the "
             "manifestDigest linkage with the reports",
             "The pilot precision calculation used faction win rates. Its projection does not establish "
             "precision for the normalized win ratios.",
             "The archived greedy 3p rescore covered 600 judged cases and zero truncations during the "
             "campaign. The case and selected-event exports support offline analysis. Restoring them "
             "as a run readable by rescoreRun has not been verified."]
    for size, tables in data["truncations"].items():
        truncated = sum(cell["truncated"] for cell in tables.values())
        if truncated:
            found.append(f"{size}p: {truncated} truncated games by case records")
    incomplete = sum(v["incompleteGroups"] for size in data["voids"].values() for v in size["byTable"].values())
    if incomplete:
        found.append(f"{incomplete} same-target void groups lack settlement records for a voided seat; "
                     "their target attribution is unverified")
    for size, tables in data["tables"].items():
        for table, content in tables.items():
            counts = content["caseCounts"]
            if counts.get("failed"):
                found.append(f"{size}p {table}: {counts['failed']} failed cases")
            for m in content["winRatios"]:
                faction = m["faction"]
                if m["precision"] == "inconclusive":
                    found.append(f"{size}p {table} {faction}: no observed wins; win ratio inconclusive")
                elif m["precision"] == "imprecise":
                    found.append(f"{size}p {table} {faction}: win ratio misses the 0.10 half-width objective")
    return found


def build(reports, voids_files, events_files, cases_files):
    data = {"tables": {}, "voids": {}, "measures": {}, "chainTiming": {}, "tapestryUse": {},
            "truncations": {}, "exposure": {}, "runs": {}}
    for size in (3, 4, 5):
        report, voids = read_json(reports[size]), read_json(voids_files[size])
        cases = read_jsonl(cases_files[size])
        data["runs"][size] = {"runId": report["runId"], "manifestDigest": report["manifestDigest"]}
        if any(case["runId"] != report["runId"] or case["playerCount"] != size for case in cases):
            raise ValueError(f"Case export does not match the {size}p run")
        data["tables"][size] = pooled_tables(report)
        expected = {table: content["caseCounts"]["succeeded"]
                    for table, content in data["tables"][size].items()}
        succeeded = Counter(case["tableId"] for case in cases if case["state"] == "SUCCEEDED")
        if (len({case["caseId"] for case in cases}) != len(cases)
                or dict(succeeded) != {table: count for table, count in expected.items() if count}):
            raise ValueError(f"Case export is incomplete or has duplicate cases for the {size}p run")
        data["voids"][size] = voids["summary"]
        data["chainTiming"][size] = chain_timing(events_files[size])
        data["truncations"][size] = truncation_counts(cases)
        data["exposure"][size] = exposure_counts(cases)
        ratios = win_ratios(cases, size)
        data["measures"][size] = {}
        data["tapestryUse"][size] = {}
        for table, content in data["tables"][size].items():
            content["winRatios"] = ratios.get(table, [])
            table_voids = voids["summary"]["byTable"].get(table, {})
            data["measures"][size][table] = criterion_measures(content, table_voids)
            data["tapestryUse"][size][table] = tapestry_use(content)
    data["gaps"] = gaps(data)
    return data


def _ratio_cell(metric):
    interval = metric.get("interval") or {}
    low, high = interval.get("lower"), interval.get("upper")
    if metric["precision"] == "inconclusive" or low is None:
        band = "no interval"
    else:
        band = f"[{low:.3f}, {high:.3f}]"
    flag = "" if metric["precision"] == "ok" else " " + metric["precision"]
    return f"{metric['faction']} {metric['value']:.3f} {band}{flag}"


def render_markdown(data):
    lines = ["# Cross-style baseline campaign report", "",
             f"Precision objective: 95% interval half-width {HALF_WIDTH_OBJECTIVE} on the win ratio, "
             "per faction, size and table. A win ratio of 1 is an even share of wins. Shared wins "
             "are split equally, and intervals resample whole seed blocks.", ""]
    for size in (3, 4, 5):
        lines.append(f"## {size} players")
        for table, content in data["tables"][size].items():
            counts = content["caseCounts"]
            lines.append(f"### {table} ({counts.get('succeeded', '?')}/{counts.get('requested', '?')} succeeded)")
            ratios = [_ratio_cell(m) for m in content["winRatios"]]
            lines.append("- win ratios: " + "; ".join(ratios))
            if content["winRatios"]:
                lines.append(f"- independent seed blocks: {content['winRatios'][0]['independentBlocks']}")
            measures = data["measures"][size][table]
            kept = measures["annihilateCredit"]["kept"]
            kept_rate = sum(m.get("value", 0) for m in kept)
            kept_n = sum(m.get("numerator", 0) for m in kept)
            wasted = measures["annihilateCredit"]["wasted"]
            wasted_rate = sum(m.get("value", 0) for m in wasted)
            wasted_n = sum(m.get("numerator", 0) for m in wasted)
            lines.append(f"- Annihilate credit: {kept_rate:.3f}/seat-era kept ({kept_n:.0f} occurrences), "
                         f"{wasted_rate:.3f}/seat-era wasted ({wasted_n:.0f}); "
                         f"{len(measures['annihilateCredit']['attemptsAccepts'])} attempt/accept rows")
            missed = measures["resolvedLinkMisses"]["missed"]
            missed_rate = sum(m.get("value", 0) for m in missed)
            missed_n = sum(m.get("numerator", 0) for m in missed)
            lines.append(f"- resolved-link misses (WEAVERS CHAIN_LINK_MISSED): {missed_rate:.3f}/seat-era "
                         f"({missed_n:.0f} occurrences); "
                         f"{len(measures['resolvedLinkMisses']['placedScoredVoided'])} placed/scored/voided rows")
            corrupt = measures["confirmedCorruptCredit"]["occurrences"]
            corrupt_rate = sum(m.get("value", 0) for m in corrupt)
            corrupt_n = sum(m.get("numerator", 0) for m in corrupt)
            lines.append(f"- confirmed Corrupt credit (CORRUPTED_OPPONENT_CARD): {corrupt_rate:.3f}/seat-era "
                         f"({corrupt_n:.0f} occurrences)")
            summary = measures["sameTargetVoids"]
            lines.append(f"- same-target void groups: {summary.get('groups', 0)} "
                         f"({summary.get('verifiableGroups', 0)} verifiable, "
                         f"{summary.get('incompleteGroups', 0)} incomplete, "
                         f"{summary.get('erasureAttributedGroups', 0)} erasure-attributed)")
            endings = ", ".join(f"{reason} {rate:.3f}"
                                for reason, rate in sorted(content["endingCauses"].items()))
            lines.append(f"- endings: {endings}; mean eras {content['meanEras']}")
        lines.append(f"- chain completions by era: {data['chainTiming'][size]}")
        trunc = data["truncations"][size]
        truncated = sum(cell["truncated"] for cell in trunc.values())
        short = sum(cell["shortGames"] for cell in trunc.values())
        collapsed = sum(cell["collapsedShort"] for cell in trunc.values())
        lines.append(f"- truncations: {truncated} (games under 5 eras: {short}, of which collapsed: {collapsed}; "
                     "derived from recorded endings)")
        succeeded = [content["caseCounts"].get("succeeded", 0) for content in data["tables"][size].values()]
        requested = [content["caseCounts"].get("requested", 0) for content in data["tables"][size].values()]
        balanced = len(set(succeeded)) == 1 and succeeded == requested
        lines.append(f"- exposure: {sum(succeeded)}/{sum(requested)} succeeded; "
                     f"{'balanced across tables' if balanced else 'IMBALANCED across tables'}; "
                     "mixed rotation seats each preset once per seat position; "
                     "per-faction per-digest counts in the exposure field")
        lines.append("")
    lines.append("## Evidence gaps")
    lines.extend(f"- {gap}" for gap in data["gaps"])
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", action="append", default=[], help="N:path, one per size")
    parser.add_argument("--voids", action="append", default=[], help="N:path, one per size")
    parser.add_argument("--events", action="append", default=[], help="N:path, one per size")
    parser.add_argument("--cases", action="append", default=[], help="N:path, one per size")
    parser.add_argument("output", type=Path)
    args = parser.parse_args(argv)
    data = build(parse_sized(args.report), parse_sized(args.voids), parse_sized(args.events),
                 parse_sized(args.cases))
    args.output.mkdir(parents=True, exist_ok=True)
    write_json(args.output / "campaign-report.json", data)
    (args.output / "campaign-report.md").write_text(render_markdown(data), encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
