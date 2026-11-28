#!/usr/bin/env python3
"""Find same-target void groups by crossing commitments with settlements.

Usage: python scripts/same_target_voids.py CASES.jsonl EVENTS.jsonl OUTPUT.json
CASES.jsonl rows come from cross-style-cases.sql; EVENTS.jsonl rows from
cross-style-evidence.sql. Commitments are the faction's signature bet or an
Activist declaration of record; settlements are ScoresUpdated updates.
A commitment is voided when its seat-era lists no win or miss reason of its
faction. A group shares (game, era, target) with voided commitments from at
least two distinct seats, where target is the (event, outcome, player) triple;
fully target-less commitments cannot form a group. A group is verifiable when
every voided seat has settlement records for that era, otherwise its evidence
is incomplete. Erasure is attributed only when an Eraser commitment in the same
game and era shares the group's exact target and that Eraser's seat-era records
ANNIHILATED_OUTCOME.
"""

import sys
from collections import defaultdict

from play_style_evidence import read_jsonl, write_json

BET_REASONS = {
    "ERASERS": ({"ANNIHILATED_OUTCOME"}, {"ANNIHILATION_WASTED"}),
    "PROPHETS": ({"EVENT_RESOLVED_AS_WRITTEN", "FULFILLMENT_SUCCEEDED"},
                 {"EVENT_RESOLVED_DIFFERENTLY_THAN_WRITTEN"}),
    "REVISIONISTS": ({"SECRET_OUTCOME_WON"}, {"SECRET_OUTCOME_MISSED"}),
    "WEAVERS": ({"CHAIN_LINK_ADDED"}, {"CHAIN_LINK_MISSED"}),
    "ACTIVISTS": ({"DECLARED_OUTCOME_WON", "DECLARED_OUTCOME_WON_WITH_RALLY"},
                  {"DECLARED_OUTCOME_MISSED", "DECLARED_OUTCOME_MISSED_WITH_RALLY"}),
}
BET_ACTIONS = {"ERASERS": "ANNIHILATE", "PROPHETS": "FORESIGHT",
               "REVISIONISTS": "REWRITE", "WEAVERS": "THREAD"}


def _index_cases(cases):
    indexed = {}
    for case in cases:
        if case["state"] != "SUCCEEDED" or not case.get("gameId"):
            continue
        indexed[case["caseId"]] = {"game": case["gameId"], "table": case["tableId"],
                                   "seats": {seat["faction"]: seat["seatIndex"] for seat in case["seats"]}}
    return indexed


def _collect(rows):
    factions, commitments, settlements = {}, [], defaultdict(set)
    eraser_targets = defaultdict(set)
    for row in rows:
        payload = row["payload"]
        if row["type"] == "FactionAssigned":
            factions[(row["gameId"], payload["playerId"])] = payload["faction"]
        elif row["type"] in ("SpecialActionPlayed", "ActivistDeclarationRecorded"):
            action = payload.get("specialAction")
            if row["type"] == "SpecialActionPlayed" and action not in BET_ACTIONS.values():
                continue
            commitments.append({"case": row["caseId"], "game": row["gameId"], "player": payload["playerId"],
                                "era": payload["eraNumber"], "action": action,
                                "target": (payload.get("targetEventId"), payload.get("targetOutcomeId"),
                                           payload.get("targetPlayerId"))})
            if action == "ANNIHILATE":
                eraser_targets[(row["gameId"], payload["eraNumber"], payload["playerId"])].add(
                    commitments[-1]["target"])
        elif row["type"] == "ScoresUpdated":
            for update in payload["updates"]:
                for reason in update["reason"].split(","):
                    settlements[(row["gameId"], update["playerId"], payload["eraNumber"])].add(reason)
    erasures = {(game, era, target)
                for (game, player, era), reasons in settlements.items()
                if "ANNIHILATED_OUTCOME" in reasons
                for target in eraser_targets.get((game, era, player), ())}
    return factions, commitments, settlements, erasures


def _voided(commitments, factions, settlements):
    voided = []
    for commitment in commitments:
        faction = factions.get((commitment["game"], commitment["player"]))
        if faction is None or commitment["action"] != BET_ACTIONS.get(faction):
            continue
        wins, misses = BET_REASONS[faction]
        reasons = settlements.get((commitment["game"], commitment["player"], commitment["era"]), set())
        if not (reasons & wins) and not (reasons & misses):
            voided.append(commitment)
    return voided


def find_groups(cases, rows):
    seats_of = _index_cases(cases)
    factions, commitments, settlements, erasures = _collect(rows)
    buckets = defaultdict(list)
    for commitment in _voided(commitments, factions, settlements):
        case = seats_of.get(commitment["case"])
        if case is None or case["game"] != commitment["game"]:
            continue
        if all(part is None for part in commitment["target"]):
            continue
        buckets[(commitment["game"], commitment["era"]) + commitment["target"]].append(commitment)
    groups = []
    for (game, era, event, outcome, player), members in sorted(
            buckets.items(), key=lambda item: (item[0][0], item[0][1],
                                               tuple("" if part is None else str(part)
                                                     for part in item[0][2:]))):
        players = sorted({member["player"] for member in members})
        if len(players) < 2:
            continue
        seat_of = seats_of[members[0]["case"]]["seats"]
        game_factions = {player: factions[(game, player)] for player in players
                         if (game, player) in factions}
        if any(faction not in seat_of for faction in game_factions.values()):
            continue
        verifiable = all(settlements.get((game, player, era)) for player in players)
        table = seats_of[members[0]["case"]]["table"]
        erasure = (game, era, (event, outcome, player)) in erasures
        groups.append({"game": game, "table": table, "era": era, "targetEvent": event,
                       "targetOutcome": outcome, "targetPlayer": player,
                       "seats": sorted(seat_of[faction] for faction in game_factions.values()),
                       "players": players, "verifiable": verifiable,
                       "erasureAttributed": erasure and verifiable})
    return groups


def summarize(groups, cases):
    verifiable = [group for group in groups if group["verifiable"]]
    by_table = {}
    for group in groups:
        cell = by_table.setdefault(group["table"], {"groups": 0, "verifiableGroups": 0,
                                                    "incompleteGroups": 0, "erasureAttributedGroups": 0})
        cell["groups"] += 1
        cell["verifiableGroups"] += group["verifiable"]
        cell["incompleteGroups"] += not group["verifiable"]
        cell["erasureAttributedGroups"] += group["verifiable"] and group["erasureAttributed"]
    return {"games": len(_index_cases(cases)), "groups": len(groups),
            "verifiableGroups": len(verifiable), "incompleteGroups": len(groups) - len(verifiable),
            "erasureAttributedGroups": sum(1 for group in verifiable if group["erasureAttributed"]),
            "byTable": dict(sorted(by_table.items()))}


def analyze(cases, rows):
    groups = find_groups(cases, rows)
    return {"groups": groups, "summary": summarize(groups, cases)}


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    write_json(sys.argv[3], analyze(read_jsonl(sys.argv[1]), read_jsonl(sys.argv[2])))
