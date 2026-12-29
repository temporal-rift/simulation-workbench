"""Split a cyclic three-policy manifest into six pair-balanced experiment blocks."""

import sys
from pathlib import Path

from play_style_evidence import read_json, write_json

# Subtract any two columns modulo three. Each difference occurs twice.
# Every prefix of length three or greater includes at least two policies.
BLOCKS = ("00100", "00212", "01122", "01001", "02010", "02221")


def balanced_manifests(template):
    policies = template["policies"]
    seeds = template["seeds"]
    if len(policies) != 3 or len({p["artifactDigest"] for p in policies}) != 3:
        raise ValueError("Select exactly three distinct policy artifacts")
    if not seeds or len(seeds) % len(BLOCKS) or len(set(map(int, seeds))) != len(seeds):
        raise ValueError("Supply a positive multiple of six unique seeds")
    counts = set(template["playerCounts"])
    if template["seatRotationMode"] != "CYCLIC" or not counts or not counts <= {3, 4, 5}:
        raise ValueError("Expected cyclic rotation for three to five players")

    def seat(index, policy):
        return {"seatIndex": index, "policyId": policy["id"],
                "policyVersion": policy["version"], "policyDigest": policy["artifactDigest"]}

    result = []
    for block, offsets in enumerate(BLOCKS):
        tables = []
        for shift in range(3):
            seats = [seat(i, policies[(int(offset) + shift) % 3])
                     for i, offset in enumerate(offsets[:max(counts)])]
            tables.append({"id": f"block-{block}-shift-{shift}", "seats": seats})
        result.append(dict(template, seeds=seeds[block::len(BLOCKS)], tables=tables))
    return result


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: balanced_opponents.py MANIFEST.json NEW_OUTPUT_DIRECTORY")
    manifests = balanced_manifests(read_json(sys.argv[1]))
    directory = Path(sys.argv[2])
    directory.mkdir()
    for number, manifest in enumerate(manifests):
        write_json(directory / f"block-{number}.json", manifest)
