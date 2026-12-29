import unittest
from collections import Counter
from itertools import combinations, permutations, product

from balanced_opponents import balanced_manifests


class BalancedOpponentsTest(unittest.TestCase):
    def setUp(self):
        self.template = dict(seatRotationMode="CYCLIC", playerCounts=[3, 4, 5],
                             policies=[dict(id=p, version="1", artifactDigest=p) for p in "abc"],
                             seeds=list(map(str, range(12))),
                             factionSets=[group for n in (3, 4, 5)
                                          for group in combinations("AEPRW", n)])

    def test_all_ordered_pairs_for_every_lineup(self):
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
                for left, right in product("abc", repeat=2):
                    self.assertEqual(counts[a, b, left, right], 4 * n)
        self.assertEqual(games, 1980)

    def test_rejects_unbalanced_inputs(self):
        for seeds in ([], ["1"] * 6, ["1", "2"]):
            with self.assertRaises(ValueError):
                balanced_manifests(dict(self.template, seeds=seeds))
        with self.assertRaises(ValueError):
            balanced_manifests(dict(self.template, policies=self.template["policies"][:2]))
