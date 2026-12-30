"""Split a cyclic three- or four-policy manifest into pair-balanced blocks."""

import re
import sys
from pathlib import Path

from play_style_evidence import read_json, write_json

# Subtract any two columns modulo three. Each difference occurs twice.
# Every prefix of length three or greater includes at least two policies.
BLOCKS = ("00100", "00212", "01122", "01001", "02010", "02221")
# Four slopes over GF(4), with column three translated to avoid homogeneous triples.
# Seat five identifies the block. Pair balance holds over the complete set of seeds.
FOUR_BLOCKS = ("0010", "0133", "0221", "0302")
UINT64 = re.compile(r"0|[1-9][0-9]{0,19}")


def _valid_seed(seed):
    return isinstance(seed, str) and UINT64.fullmatch(seed) is not None and int(seed) < 2**64


def _validate_seeds(seeds, block_count):
    if not isinstance(seeds, list) or not all(_valid_seed(seed) for seed in seeds):
        raise ValueError("Seeds must be canonical decimal uint64 strings")
    if not seeds or len(seeds) % block_count or len(set(seeds)) != len(seeds):
        raise ValueError(f"Supply a positive multiple of {block_count} unique seeds")


def _validate_lineups(template):
    counts = template["playerCounts"]
    if not isinstance(counts, list) or not counts or not all(
            isinstance(n, int) and n in (3, 4, 5) for n in counts):
        raise ValueError("Expected player counts between three and five")
    if template["seatRotationMode"] != "CYCLIC" or len(set(counts)) != len(counts):
        raise ValueError("Expected cyclic rotation with distinct player counts")
    groups = template["factionSets"]
    if not isinstance(groups, list) or not groups or not all(
            isinstance(group, list) and len(group) in counts for group in groups):
        raise ValueError("Every faction set size must be listed in playerCounts")


def balanced_manifests(template):
    policies = template["policies"]
    seeds = template["seeds"]
    if len(policies) not in (3, 4) or len({p["artifactDigest"] for p in policies}) != len(policies):
        raise ValueError("Select three or four distinct policy artifacts")
    blocks = BLOCKS if len(policies) == 3 else FOUR_BLOCKS
    _validate_seeds(seeds, len(blocks))
    _validate_lineups(template)
    seat_count = max(template["playerCounts"])

    def seat(index, policy):
        return {"seatIndex": index, "policyId": policy["id"],
                "policyVersion": policy["version"], "policyDigest": policy["artifactDigest"]}

    result = []
    for block, offsets in enumerate(blocks):
        tables = []
        for shift in range(len(policies)):
            if len(policies) == 3:
                indices = [(int(offset) + shift) % 3 for offset in offsets]
            else:
                indices = [int(offset) ^ shift for offset in offsets] + [block]
            seats = [seat(i, policies[index]) for i, index in enumerate(indices[:seat_count])]
            tables.append({"id": f"block-{block}-shift-{shift}", "seats": seats})
        result.append(dict(template, seeds=seeds[block::len(blocks)], tables=tables))
    return result


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: balanced_opponents.py MANIFEST.json NEW_OUTPUT_DIRECTORY")
    manifests = balanced_manifests(read_json(sys.argv[1]))
    directory = Path(sys.argv[2])
    try:
        directory.mkdir()
    except FileExistsError:
        sys.exit("Output directory already exists. Choose a new directory.")
    for number, manifest in enumerate(manifests):
        write_json(directory / f"block-{number}.json", manifest)
