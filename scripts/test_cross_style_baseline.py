import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import cross_style_baseline as baseline
import same_target_voids as voids


def discovery():
    return {"items": [
        {"id": "faction-spread", "version": "1.0.0", "artifactDigest": "spread-digest"},
        {"id": "faction-greedy", "version": "2.0.0", "artifactDigest": "greedy-digest"},
    ]}


def bundles():
    return {"items": [{"rulesArtifact": {"digest": "rules"}, "contentArtifact": {"digest": "content"},
                       "effectiveRulesDigest": "effective-rules", "effectiveContentDigest": "content",
                       "services": {"game": 1}, "contracts": {"session-api": "1.0.0"}}]}


def presets(*names):
    return {"policyParameterSpaceVersion": 1, "presets": [
        {"name": name, "version": "1.0.0", "factionCoverage": [],
         "policy": {"id": "faction-search", "version": "1.0.0",
                    "artifactDigest": f"{name}-digest", "parameters": {}}}
        for name in names]}


def case_row(name, game, seats, state="SUCCEEDED", table="greedy"):
    return {"runId": "run", "caseId": name, "seed": "1", "playerCount": len(seats), "state": state,
            "tableId": table, "seats": [{"seatIndex": seat, "faction": faction,
                                          "policyId": "faction-greedy", "policyVersion": "2.0.0",
                                          "policyDigest": "greedy-digest"}
                                         for seat, faction in enumerate(seats)], "result": {},
            "gameId": game}


def event_row(case, game, kind, payload):
    return {"caseId": case, "gameId": game, "type": kind, "payload": payload}


def assigned(game, player, faction):
    return {"gameId": game, "playerId": player, "faction": faction}


def played(game, era, player, action, target=None):
    event, outcome, target_player = target or (None, None, None)
    return {"gameId": game, "eraNumber": era, "roundNumber": 1, "playerId": player,
            "faction": "WEAVERS", "specialAction": action,
            "sourceEventId": None, "sourceOutcomeId": None,
            "targetEventId": event, "targetOutcomeId": outcome, "targetPlayerId": target_player}


def declared(game, era, player, target=None):
    event, outcome, target_player = target if target is not None else (None, None, None)
    return {"gameId": game, "eraNumber": era, "roundNumber": 1, "playerId": player, "mode": "RALLY",
            "targetEventId": event, "targetOutcomeId": outcome, "targetPlayerId": target_player}


def scored(game, era, updates):
    return {"gameId": game, "eraNumber": era,
            "updates": [{"playerId": player, "faction": faction, "pointsDelta": 0,
                         "reason": reason, "newTotal": 0}
                        for player, faction, reason in updates]}


class SameTargetVoidsTest(unittest.TestCase):
    def test_only_signature_bets_with_an_outcome_form_groups(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "ACTIVISTS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "ACTIVISTS")),
                event_row("c1", "g1", "ActivistDeclarationRecorded", declared("g1", 1, "p1", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "ACTIVISTS", "OTHER")]))]
        tapestry = event_row("c1", "g1", "SpecialActionPlayed",
                             played("g1", 1, "p0", "TAPESTRY", ("e", "o", None)))
        thread = event_row("c1", "g1", "SpecialActionPlayed",
                           played("g1", 1, "p0", "THREAD", ("e", "o", None)))
        self.assertEqual(voids.find_groups(cases, [*rows, tapestry]), [])
        group, = voids.find_groups(cases, [*rows, tapestry, thread])
        self.assertTrue(group["verifiable"])

    def test_verifiable_group_without_erasure(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER")]))]
        result = voids.analyze(cases, rows)
        self.assertEqual(result["summary"],
                         {"games": 1, "groups": 1, "verifiableGroups": 1,
                          "incompleteGroups": 0, "erasureAttributedGroups": 0,
                          "byTable": {"greedy": {"groups": 1, "verifiableGroups": 1,
                                                 "incompleteGroups": 0, "erasureAttributedGroups": 0}}})
        group, = result["groups"]
        self.assertEqual((group["game"], group["table"], group["era"], group["seats"]),
                         ("g1", "greedy", 1, [0, 1]))
        self.assertTrue(group["verifiable"])
        self.assertFalse(group["erasureAttributed"])

    def test_erasure_attributed_only_with_outcome_in_era(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
        base = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None)))]
        settled_win = base + [event_row("c1", "g1", "ScoresUpdated",
                                        scored("g1", 1, [("p0", "WEAVERS", "CHAIN_LINK_ADDED"),
                                                         ("p1", "PROPHETS", "OTHER")]))]
        # p0 lists its faction's win reason, so it is not voided and no two-player group forms.
        self.assertEqual(voids.analyze(cases, settled_win)["groups"], [])
        voided_pair = base + [event_row("c1", "g1", "ScoresUpdated",
                                        scored("g1", 1, [("p0", "WEAVERS", "OTHER"),
                                                         ("p1", "PROPHETS", "OTHER")]))]
        group, = voids.analyze(cases, voided_pair)["groups"]
        self.assertTrue(group["verifiable"])
        self.assertFalse(group["erasureAttributed"])
        group, = voids.analyze(cases, base)["groups"]
        self.assertFalse(group["verifiable"])

    def test_erasure_attributed_when_third_seat_records_annihilated_outcome(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS", "ERASERS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p2", "ERASERS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed",
                          played("g1", 1, "p2", "ANNIHILATE", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER"),
                                           ("p2", "ERASERS", "ANNIHILATED_OUTCOME")]))]
        group, = voids.analyze(cases, rows)["groups"]
        self.assertEqual(group["seats"], [0, 1])
        self.assertTrue(group["verifiable"])
        self.assertTrue(group["erasureAttributed"])

    def test_erasure_not_attributed_when_targets_differ(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS", "ERASERS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p2", "ERASERS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed",
                          played("g1", 1, "p2", "ANNIHILATE", ("other", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER"),
                                           ("p2", "ERASERS", "ANNIHILATED_OUTCOME")]))]
        group, = voids.analyze(cases, rows)["groups"]
        self.assertTrue(group["verifiable"])
        self.assertFalse(group["erasureAttributed"])

    def test_compound_settlement_reasons_settle_the_bet(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "CHAIN_LINK_ADDED,PARADOX_STABILIZED"),
                                           ("p1", "PROPHETS", "EVENT_RESOLVED_AS_WRITTEN,OTHER")]))]
        self.assertEqual(voids.analyze(cases, rows)["groups"], [])

    def test_non_bet_specials_never_form_groups(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "MIMIC", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "SEAL", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER")]))]
        self.assertEqual(voids.analyze(cases, rows)["groups"], [])

    def test_player_targeted_voids_group_by_target_player(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "REVISIONISTS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "REVISIONISTS")),
                event_row("c1", "g1", "SpecialActionPlayed",
                          played("g1", 1, "p0", "THREAD", (None, None, "px"))),
                event_row("c1", "g1", "SpecialActionPlayed",
                          played("g1", 1, "p1", "REWRITE", (None, None, "px"))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "REVISIONISTS", "OTHER")]))]
        group, = voids.analyze(cases, rows)["groups"]
        self.assertEqual((group["targetEvent"], group["targetOutcome"], group["targetPlayer"]),
                         (None, None, "px"))
        self.assertTrue(group["verifiable"])
        self.assertFalse(group["erasureAttributed"])

    def test_settled_targetless_and_single_commitments_form_no_group(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT")),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "CHAIN_LINK_ADDED"),
                                           ("p1", "PROPHETS", "OTHER")]))]
        self.assertEqual(voids.analyze(cases, rows)["summary"]["groups"], 0)

    def test_same_player_id_in_two_games_uses_each_game_faction(self):
        cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"]),
                 case_row("c2", "g2", ["ERASERS", "PROPHETS"])]
        rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c1", "g1", "ScoresUpdated",
                          scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER")])),
                event_row("c2", "g2", "FactionAssigned", assigned("g2", "p0", "ERASERS")),
                event_row("c2", "g2", "FactionAssigned", assigned("g2", "p1", "PROPHETS")),
                event_row("c2", "g2", "SpecialActionPlayed",
                          played("g2", 1, "p0", "ANNIHILATE", ("e", "o", None))),
                event_row("c2", "g2", "SpecialActionPlayed", played("g2", 1, "p1", "FORESIGHT", ("e", "o", None))),
                event_row("c2", "g2", "ScoresUpdated",
                          scored("g2", 1, [("p0", "ERASERS", "OTHER"), ("p1", "PROPHETS", "OTHER")]))]
        groups = {group["game"]: group for group in voids.analyze(cases, rows)["groups"]}
        self.assertEqual(set(groups), {"g1", "g2"})
        self.assertEqual(groups["g1"]["seats"], [0, 1])
        self.assertEqual(groups["g2"]["seats"], [0, 1])

    def test_cli_round_trip(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cases = [case_row("c1", "g1", ["WEAVERS", "PROPHETS"])]
            rows = [event_row("c1", "g1", "FactionAssigned", assigned("g1", "p0", "WEAVERS")),
                    event_row("c1", "g1", "FactionAssigned", assigned("g1", "p1", "PROPHETS")),
                    event_row("c1", "g1", "SpecialActionPlayed",
                              played("g1", 1, "p0", "THREAD", ("e", "o", None))),
                    event_row("c1", "g1", "SpecialActionPlayed", played("g1", 1, "p1", "FORESIGHT", ("e", "o", None))),
                    event_row("c1", "g1", "ScoresUpdated",
                              scored("g1", 1, [("p0", "WEAVERS", "OTHER"), ("p1", "PROPHETS", "OTHER")]))]
            (root / "cases.jsonl").write_text("\n".join(map(json.dumps, cases)) + "\n", encoding="utf-8")
            (root / "events.jsonl").write_text("\n".join(map(json.dumps, rows)) + "\n", encoding="utf-8")
            subprocess.run([sys.executable, str(Path(voids.__file__)), str(root / "cases.jsonl"),
                            str(root / "events.jsonl"), str(root / "out.json")], check=True)
            result = json.loads((root / "out.json").read_text(encoding="utf-8"))
            self.assertEqual(result["summary"]["verifiableGroups"], 1)
            self.assertNotIn(b"\r\n", (root / "out.json").read_bytes())


class CrossStyleBaselineTest(unittest.TestCase):
    def test_tables_share_seeds_rotations_and_pins(self):
        manifest = baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 3, 9300000, 3)
        self.assertEqual([table["id"] for table in manifest["tables"]],
                         ["spread", "greedy", "mixed-1", "mixed-2", "mixed-3"])
        self.assertEqual(manifest["seeds"], ["9300000", "9300001", "9300002"])
        self.assertEqual(manifest["playerCounts"], [3])
        self.assertEqual(len(manifest["factionSets"]), 10)
        variant, = manifest["variants"]
        self.assertEqual(variant["label"], "p3-recording")
        self.assertEqual(variant["parameterSpaceVersion"], 3)
        self.assertEqual(variant["overrides"], {"game.rules.victory.normal-victory": False,
                                                "game.rules.victory.weaver-chain-length": 3})
        for table in manifest["tables"][:2]:
            self.assertEqual({seat["policyDigest"] for seat in table["seats"]},
                             {manifest["policies"][0 if table["id"] == "spread" else 1]["artifactDigest"]})

    def test_mixed_tables_rotate_every_preset_through_every_seat(self):
        manifest = baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 4, 9300000, 2)
        mixed = [table for table in manifest["tables"] if table["id"].startswith("mixed-")]
        self.assertEqual(len(mixed), 3)
        for seat in range(4):
            self.assertCountEqual([table["seats"][seat]["policyDigest"] for table in mixed],
                                  ["a-digest", "b-digest", "c-digest"])
        self.assertEqual(manifest["seeds"], ["9400000", "9400001"])

    def test_sizes_do_not_share_seeds(self):
        three = baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 3, 9300000, 3)
        four = baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 4, 9300000, 3)
        five = baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 5, 9300000, 3)
        self.assertFalse(set(three["seeds"]) & set(four["seeds"]))
        self.assertFalse(set(three["seeds"]) & set(five["seeds"]))

    def test_invalid_inputs_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "exactly one"):
            baseline.build_manifest({"items": []}, bundles(), presets("a", "b", "c"), 3, 9300000, 3)
        with self.assertRaisesRegex(ValueError, "lane bundle"):
            baseline.build_manifest(discovery(), {"items": []}, presets("a", "b", "c"), 3, 9300000, 3)
        with self.assertRaisesRegex(ValueError, "exactly 3 presets"):
            baseline.build_manifest(discovery(), bundles(), presets("a", "b"), 3, 9300000, 3)
        with self.assertRaisesRegex(ValueError, "exactly 3 presets"):
            baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c", "d"), 3, 9300000, 3)
        with self.assertRaisesRegex(ValueError, "distinct artifact digests"):
            baseline.build_manifest(discovery(), bundles(), presets("a", "b", "b"), 3, 9300000, 3)
        with self.assertRaisesRegex(ValueError, "at least 2 blocks"):
            baseline.parse_blocks(["3:1"])
        with self.assertRaisesRegex(ValueError, "3, 4 or 5"):
            baseline.build_manifest(discovery(), bundles(), presets("a", "b", "c"), 6, 9300000, 3)

    def test_cli_writes_one_manifest_per_size(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, data in (("policies", discovery()), ("bundles", bundles()), ("presets", presets("a", "b", "c"))):
                (root / f"{name}.json").write_text(json.dumps(data), encoding="utf-8")
            subprocess.run([sys.executable, str(Path(baseline.__file__)), str(root / "policies.json"),
                            str(root / "bundles.json"), str(root / "presets.json"), str(root / "out"),
                            "--blocks", "3:2", "--blocks", "4:2"], check=True)
            self.assertTrue((root / "out" / "recording-3p.json").is_file())
            self.assertTrue((root / "out" / "recording-4p.json").is_file())
            five = json.loads((root / "out" / "recording-5p.json").read_text(encoding="utf-8"))
            self.assertEqual(len(five["seeds"]), 40)


import cross_style_report as report


def cohort(table, players, metrics):
    return {"tableId": table, "playerCount": players, "factionSet": None, "seatIndex": None,
            "caseCounts": {"succeeded": 3, "requested": 3}, "metrics": metrics}


def win_metric(faction, value, low, high):
    return {"name": "faction_win_rate", "statistic": "RATE", "dimensions": {"faction": faction},
            "value": value, "numerator": value, "denominator": 1, "unit": "games",
            "status": "AVAILABLE", "interval": None if low is None else {"level": 0.95, "lower": low,
            "upper": high, "method": "BLOCK_BOOTSTRAP"}, "unknownCount": 0}


def reason_metric(faction, reason, value):
    return {"name": "reason_occurrences_per_era", "statistic": "MEAN",
            "dimensions": {"faction": faction, "scoreReason": reason},
            "value": value, "numerator": value, "denominator": 1, "unit": "occurrences per seat-era",
            "status": "AVAILABLE", "interval": {"level": 0.95, "lower": value, "upper": value,
            "method": "BLOCK_BOOTSTRAP"}, "unknownCount": 0}


import verify_rescore_inputs as rescore_check


def engine():
    return {"maxEras": 5, "reasonPoints": [{"scoreReason": "WIN", "points": 1},
                                           {"scoreReason": "MISS", "points": -1}]}


def settled_case(name, game, table, factions, eras, end, updates):
    cases = [{"runId": "run", "caseId": name, "seed": "1", "playerCount": len(factions), "state": "SUCCEEDED",
              "tableId": table, "seats": [{"seatIndex": i, "faction": f} for i, f in enumerate(factions)],
              "result": {"eras": eras, "endReason": end}, "gameId": game}]
    rows = [event_row(name, game, "FactionAssigned", assigned(game, f"p{i}", f))
            for i, f in enumerate(factions)]
    rows.append(event_row(name, game, "ScoresUpdated",
                          {"gameId": game, "eraNumber": eras,
                           "updates": [{"playerId": f"p{i}", "faction": f, "pointsDelta": 0,
                                        "reason": reason, "newTotal": 0}
                                       for i, (f, reason) in enumerate(updates)]}))
    return cases, rows


class RescoreInputsTest(unittest.TestCase):
    def test_judged_truncated_and_unpriced_are_distinguished(self):
        judged, rows_j = settled_case("c1", "g1", "spread", ["WEAVERS"], 5, "TIMELINE_STABILIZED",
                                      [("WEAVERS", "WIN")])
        short, rows_s = settled_case("c2", "g2", "spread", ["WEAVERS"], 3, "TIMELINE_COLLAPSED",
                                     [("WEAVERS", "MISS")])
        truncated, rows_t = settled_case("c3", "g3", "spread", ["WEAVERS"], 3, "TIMELINE_STABILIZED",
                                         [("WEAVERS", "MISS")])
        unfunded, rows_u = settled_case("c4", "g4", "spread", ["WEAVERS"], 5, "TIMELINE_STABILIZED",
                                        [("WEAVERS", "MYSTERY")])
        result = rescore_check.verify(engine(), judged + short + truncated + unfunded,
                                      rows_j + rows_s + rows_t + rows_u)
        self.assertEqual(result["games"], 4)
        self.assertEqual(result["judged"], 3)
        self.assertEqual(result["truncated"], 1)
        self.assertEqual(result["unpricedReasons"], ["MYSTERY"])
        self.assertFalse(result["readable"])
        self.assertEqual(result["byTable"]["spread"]["truncated"], 1)

    def test_no_score_change_does_not_block_readability(self):
        cases, rows = settled_case("c1", "g1", "spread", ["WEAVERS"], 5, "TIMELINE_STABILIZED",
                                   [("WEAVERS", "NO_SCORE_CHANGE")])
        result = rescore_check.verify(engine(), cases, rows)
        self.assertTrue(result["readable"])
        self.assertEqual(result["unpricedReasons"], [])

    def test_clean_run_is_readable(self):
        cases, rows = settled_case("c1", "g1", "spread", ["WEAVERS"], 5, "TIMELINE_STABILIZED",
                                   [("WEAVERS", "WIN")])
        result = rescore_check.verify(engine(), cases, rows)
        self.assertTrue(result["readable"])
        self.assertEqual((result["judged"], result["truncated"]), (1, 0))


class CrossStyleReportTest(unittest.TestCase):
    def test_win_ratio_splits_ties_and_scales_to_even_share(self):
        seats = ["ERASERS", "PROPHETS", "WEAVERS"]
        cases = [case_row("c1", "g1", seats), case_row("c2", "g2", seats)]
        cases[0]["result"]["winners"] = [{"seatIndex": 0}, {"seatIndex": 1}]
        cases[1]["result"]["winners"] = [{"seatIndex": 0}]
        cases[1]["seed"] = "2"
        cells = {cell["faction"]: cell for cell in report.win_ratios(cases, 3)["greedy"]}
        self.assertEqual({f: c["value"] for f, c in cells.items()},
                         {"ERASERS": 2.25, "PROPHETS": 0.75, "WEAVERS": 0})
        self.assertEqual(cells["ERASERS"]["precision"], "imprecise")
        self.assertEqual(cells["WEAVERS"]["precision"], "inconclusive")
        self.assertIsNone(cells["WEAVERS"]["interval"])

    def test_precision_flags_and_measures(self):
        rep = {"runId": "run", "manifestDigest": "digest",
               "cohorts": [cohort("spread", 3, [win_metric("ERASERS", 0.4, 0.35, 0.45),
                                                win_metric("WEAVERS", 0.0, 0.0, 0.0),
                                                win_metric("PROPHETS", 0.5, 0.3, 0.7),
                                                win_metric("REVISIONISTS", 0.2, None, None),
                                                reason_metric("ERASERS", "ANNIHILATED_OUTCOME", 3),
                                                reason_metric("WEAVERS", "CHAIN_LINK_MISSED", 5),
                                                reason_metric("PROPHETS", "CORRUPTED_OPPONENT_CARD", 2)])]}
        voids = {"groups": [], "summary": {"games": 10, "groups": 2, "verifiableGroups": 1,
                                           "incompleteGroups": 1, "erasureAttributedGroups": 0,
                                           "byTable": {"spread": {"groups": 2, "verifiableGroups": 1,
                                                                  "incompleteGroups": 1,
                                                                  "erasureAttributedGroups": 0}}}}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            case_rows = [case_row("c1", "g1", ["WEAVERS"], table="spread"),
                         case_row("c2", "g2", ["WEAVERS"], table="spread"),
                         case_row("c3", "g3", ["WEAVERS"], table="spread")]
            for case in case_rows:
                case["result"] = {"eras": 5, "endReason": "TIMELINE_STABILIZED", "winners": []}
            case_rows[1]["result"].update(eras=3, endReason="TIMELINE_COLLAPSED")
            case_rows[2]["result"].update(eras=3)
            for size in (3, 4, 5):
                (root / f"report-{size}.json").write_text(json.dumps(rep), encoding="utf-8")
                (root / f"voids-{size}.json").write_text(json.dumps(voids), encoding="utf-8")
                (root / f"events-{size}.jsonl").write_text("", encoding="utf-8")
                rows = (json.dumps(dict(case, playerCount=size)) for case in case_rows)
                (root / f"cases-{size}.jsonl").write_text("\n".join(rows) + "\n", encoding="utf-8")
            args = []
            for flag, stem in (("--report", "report"), ("--voids", "voids"), ("--events", "events"),
                               ("--cases", "cases")):
                for size in (3, 4, 5):
                    ext = "jsonl" if stem in ("events", "cases") else "json"
                    args += [flag, f"{size}:{root / f'{stem}-{size}.{ext}'}"]
            self.assertEqual(report.main(args + [str(root / "out")]), 0)
            data = json.loads((root / "out" / "campaign-report.json").read_text(encoding="utf-8"))
            flags = {m["faction"]: m["precision"] for m in data["tables"]["3"]["spread"]["winRatios"]}
            self.assertEqual(flags, {"WEAVERS": "inconclusive"})
            md = (root / "out" / "campaign-report.md").read_text(encoding="utf-8")
            self.assertIn("inconclusive", md)
            self.assertIn("WEAVERS 0.000 no interval inconclusive", md)
            self.assertIn("exposure:", md)
            self.assertIn("truncations:", md)
            measures = data["measures"]["3"]["spread"]
            self.assertEqual([m["value"] for m in measures["annihilateCredit"]["kept"]], [3])
            self.assertEqual([m["value"] for m in measures["resolvedLinkMisses"]["missed"]], [5])
            self.assertEqual([m["value"] for m in measures["confirmedCorruptCredit"]["occurrences"]], [2])
            self.assertEqual(measures["sameTargetVoids"]["groups"], 2)
            self.assertTrue(any("unverified" in gap for gap in data["gaps"]))
            trunc = data["truncations"]["3"]["spread"]
            self.assertEqual(trunc, {"games": 3, "shortGames": 2, "collapsedShort": 1, "truncated": 1})
            self.assertIn("truncations: 1 ", (root / "out" / "campaign-report.md").read_text(encoding="utf-8"))

    def test_parse_sized_rejects_missing_or_malformed_sizes(self):
        with self.assertRaisesRegex(ValueError, "exactly one file per player count"):
            report.parse_sized(["3:a", "3:b", "4:c", "5:d"])
        with self.assertRaisesRegex(ValueError, "exactly one file per player count"):
            report.parse_sized(["3:a", "4:b"])
        with self.assertRaisesRegex(ValueError, "N:path"):
            report.parse_sized(["3", "4:c", "5:d"])
        self.assertEqual(report.parse_sized(["5:e", "3:a", "4:c"]),
                         {3: "a", 4: "c", 5: "e"})

    def test_truncation_and_exposure_counts_come_from_case_rows(self):
        cases = [dict(case_row("c1", "g1", ["WEAVERS"], table="spread"),
                      result={"eras": 5, "endReason": "TIMELINE_STABILIZED"}),
                 dict(case_row("c2", "g2", ["WEAVERS"], table="spread"),
                      result={"eras": 3, "endReason": "TIMELINE_COLLAPSED"}),
                 dict(case_row("c3", "g3", ["WEAVERS"], table="spread"),
                      result={"eras": 3, "endReason": "TIMELINE_STABILIZED"}),
                 dict(case_row("c4", "g4", ["WEAVERS", "PROPHETS"], table="mixed-1"),
                      result={"eras": 5, "endReason": "TIMELINE_STABILIZED"})]
        self.assertEqual(report.truncation_counts(cases)["spread"],
                         {"games": 3, "shortGames": 2, "collapsedShort": 1, "truncated": 1})
        exposure = report.exposure_counts(cases)
        self.assertEqual(exposure["spread"]["WEAVERS"], {"greedy-digest": 3})
        self.assertEqual(exposure["mixed-1"]["PROPHETS"], {"greedy-digest": 1})

    def test_chain_timing_counts_completions_per_era(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rows = [{"type": "ScoresUpdated", "payload": {"eraNumber": 3, "updates": [
                {"playerId": "p", "faction": "WEAVERS", "pointsDelta": 0,
                 "reason": "CHAIN_COMPLETED,CHAIN_LINK_ADDED", "newTotal": 0}]}}]
            (root / "events.jsonl").write_text("\n".join(map(json.dumps, rows)) + "\n", encoding="utf-8")
            timing = report.chain_timing(str(root / "events.jsonl"))
            self.assertEqual(timing, {3: 1})


if __name__ == "__main__":
    unittest.main()
