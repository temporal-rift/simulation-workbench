import unittest

import verify_cross_style_flat_control as control

ENGINE = {"maxEras": 2, "reasonPoints": [{"scoreReason": "A", "points": 3}, {"scoreReason": "B", "points": 1}]}
PLAYERS = ("p0", "p1", "p2")


def case(scores, winners, case_id="c1"):
    seats = [{"seatIndex": index, "faction": faction}
             for index, faction in enumerate(("WEAVERS", "ERASERS", "PROPHETS"))]
    return {"caseId": case_id, "gameId": "g", "state": "SUCCEEDED", "tableId": "greedy", "seats": seats,
            "result": {"eras": 2,
                       "finalScores": [{"seatIndex": index, "score": score} for index, score in enumerate(scores)],
                       "winners": [{"seatIndex": seat} for seat in winners]}}


def events(*updates, case_id="c1"):
    rows = [{"caseId": case_id, "type": "FactionAssigned",
             "payload": {"playerId": player, "faction": faction}}
            for player, faction in zip(PLAYERS, ("WEAVERS", "ERASERS", "PROPHETS"))]
    for era, player, reason in updates:
        rows.append({"caseId": case_id, "type": "ScoresUpdated",
                     "payload": {"eraNumber": era, "updates": [{"playerId": player, "reason": reason}]}})
    return rows


class FlatControlTest(unittest.TestCase):
    def test_pricing_reproduces_the_final_scores_and_the_winner(self):
        rows = events((1, "p0", "A,B"), (2, "p1", "A"), (2, "p2", "NO_SCORE_CHANGE"))
        report = control.verify(ENGINE, [case([4, 3, 0], [0])], iter(rows))
        self.assertEqual(0, report["scoreMismatches"])
        self.assertEqual(0, report["winnerDifferencesUnexplained"])
        self.assertTrue(report["flatControlHolds"])

    def test_a_tied_highest_total_explains_a_different_recorded_winner(self):
        rows = events((1, "p0", "A"), (1, "p1", "A"))
        report = control.verify(ENGINE, [case([3, 3, 0], [1])], iter(rows))
        self.assertEqual(1, report["winnerDifferencesSettledByTie"])
        self.assertTrue(report["flatControlHolds"])

    def test_a_score_that_differs_from_the_recorded_one_is_a_mismatch(self):
        rows = events((1, "p0", "A"))
        report = control.verify(ENGINE, [case([4, 0, 0], [0])], iter(rows))
        self.assertEqual(1, report["scoreMismatches"])
        self.assertFalse(report["flatControlHolds"])

    def test_an_unpriced_reason_and_a_winner_outside_the_tie_are_reported(self):
        rows = events((1, "p0", "A"), (1, "p1", "OTHER"))
        report = control.verify(ENGINE, [case([3, 0, 0], [1])], iter(rows))
        self.assertEqual(["OTHER"], report["unpricedReasons"])
        self.assertEqual(1, report["winnerDifferencesUnexplained"])

    def test_a_case_without_a_recorded_winner_is_never_settled_by_a_tiebreak(self):
        report = control.verify(ENGINE, [case([0, 0, 0], [])], iter(events()))
        self.assertEqual(0, report["winnerDifferencesSettledByTie"])
        self.assertEqual(1, report["winnerDifferencesUnexplained"])
        self.assertFalse(report["flatControlHolds"])


if __name__ == "__main__":
    unittest.main()
