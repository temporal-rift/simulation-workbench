import unittest
from collections import Counter
from itertools import combinations, permutations, product

from balanced_opponents import balanced_manifests


class BalancedOpponentsTest(unittest.TestCase):
    def setUp(self):
        self.template = dict(seatRotationMode="CYCLIC", playerCounts=[3, 4, 5],
                             policies=[dict(id=p, version="1", artifactDigest=p) for p in "abc"],
                             seeds=list(map(str, range(12))),
                             factionSets=[list(group) for n in (3, 4, 5)
                                          for group in combinations("AEPRW", n)])

    def test_all_ordered_pairs_for_every_lineup(self):
        self.check_balance("abc", 4, 1980)

    def test_four_policy_comparison(self):
        self.template["policies"].append(dict(id="d", version="1", artifactDigest="d"))
        self.template["seeds"] = ["0", "1", "2", "3"]
        self.check_balance("abcd", 1, 880)

    def check_balance(self, artifacts, repetitions, expected_games):
        blocks = balanced_manifests(self.template)
        self.assertEqual(blocks, balanced_manifests(self.template))
        self.assertCountEqual([seed for b in blocks for seed in b["seeds"]], self.template["seeds"])
        games = 0
        for group in self.template["factionSets"]:
            n = len(group)
            counts = Counter()
            for block in blocks:
                for table in block["tables"]:
                    policies = [seat["policyId"] for seat in table["seats"][:n]]
                    self.assertGreater(len(set(policies)), 1)
                    for rotation in range(n):
                        assignment = dict(zip(group[rotation:] + group[:rotation], policies))
                        games += len(block["seeds"])
                        for a, b in permutations(group, 2):
                            counts[a, b, assignment[a], assignment[b]] += len(block["seeds"])
            for a, b in permutations(group, 2):
                for left, right in product(artifacts, repeat=2):
                    self.assertEqual(counts[a, b, left, right], repetitions * n)
        self.assertEqual(games, expected_games)

    def test_rejects_unbalanced_inputs(self):
        for seeds in ([], ["1"] * 6, ["1", "2"]):
            with self.assertRaises(ValueError):
                balanced_manifests(dict(self.template, seeds=seeds))
        with self.assertRaises(ValueError):
            balanced_manifests(dict(self.template, policies=self.template["policies"][:2]))
        with self.assertRaisesRegex(ValueError, "faction set size"):
            balanced_manifests(dict(self.template, playerCounts=[4, 5]))

    def test_seed_boundaries_match_the_manifest_contract(self):
        for invalid in ("012", "18446744073709551616", "-1", "1\n", "９", 12):
            with self.subTest(seed=invalid), self.assertRaisesRegex(ValueError, "uint64"):
                balanced_manifests(dict(self.template, seeds=["0", "1", "2", "3", "4", invalid]))
        seeds = ["0", "1", "2", "3", "4", "18446744073709551615"]
        blocks = balanced_manifests(dict(self.template, seeds=seeds))
        self.assertEqual([block["seeds"][0] for block in blocks], seeds)
