# Scoring models and re-scoring

Two synchronous operations, neither of which stores anything, judge a scoring design before a service implements it.
Both price **score reasons** the way the game does: a points table per reason, the same shape as the served
`game.rules.scoring.score-deltas`, plus escalations for reasons whose points grow within a run. A value evaluated here
maps one to one to the served configuration. They require `simulation:read`.

| Operation | What it does |
|---|---|
| `POST /api/v1/scoring-models/evaluations` | Plays the scoring layer alone from per-era rates and sweeps the sensitivity of the win ratios |
| `POST /api/v1/runs/{runId}/rescorings` | Re-scores the score reasons recorded in a run's cases under an engine |

## The engine

A `ScoringEngine` holds:

- `maxEras` (1-10): the race ends after this era; the highest total wins and ties share.
- `reasonPoints` (1-64 items, unique `scoreReason`): flat points, -50 to 50, per occurrence of a reason.
- `escalations` (0-8 items, unique `name`): reasons whose points grow within a run. An escalation has `scoreReasons`
  (each occurrence of any of them extends the run), `base` (the points of the first occurrence of a run), `increment`
  (-20 to 20, added for each further occurrence) and `resetOn` (`MISSED`, `VOIDED` or `NOT_PLACED`: the seat-era bet
  outcomes that end the run).

There is no win threshold and there are no objectives. A seat is scored era by era:

1. Every occurrence of a score reason in the seat-era is scored one by one; a joined record counts each reason
   separately and a repeated reason counts each time.
2. An occurrence of an escalated reason extends that escalation's run to *n* and scores `base + increment × (n − 1)`.
   Any other occurrence scores its `reasonPoints`.
3. After the era's reasons are scored, every escalation whose `resetOn` holds the seat-era's bet outcome resets its run
   to 0.
4. Banked points never change.

Points are kept in exact millionths of a point, so equal totals stay equal however they were reached.

A reason may be priced flat or escalated, never both, and no reason may belong to two escalations. A reason repeated in
`reasonPoints`, a reason priced both ways, a reason in two escalations or a repeated escalation `name` is refused with
`400 INVALID_REQUEST` and a `field` naming the value.

### The seat-era bet outcome

The bet outcome is used only by `resetOn`. A seat-era is `WON` when it lists a win reason of its faction and `MISSED`
when it lists only a miss reason. It is `VOIDED` when the bet was placed but recorded neither, and `NOT_PLACED` when no
bet was placed (a bet reason listed in such an era settles nothing). A bet is placed by the plays that the bet metrics
count as placing it (see [Bet survival](evidence-and-reports.md#bet-survival-analysis-version-4)).

| Faction | Win reasons | Miss reasons |
|---|---|---|
| Erasers | `ANNIHILATED_OUTCOME` | `ANNIHILATION_WASTED` |
| Prophets | `EVENT_RESOLVED_AS_WRITTEN`, `FULFILLMENT_SUCCEEDED` | `EVENT_RESOLVED_DIFFERENTLY_THAN_WRITTEN` |
| Revisionists | `SECRET_OUTCOME_WON` | `SECRET_OUTCOME_MISSED` |
| Weavers | `CHAIN_LINK_ADDED` | `CHAIN_LINK_MISSED` |
| Activists | `DECLARED_OUTCOME_WON`, `DECLARED_OUTCOME_WON_WITH_RALLY` | `DECLARED_OUTCOME_MISSED`, `DECLARED_OUTCOME_MISSED_WITH_RALLY` |

### A worked example: the approved design as an engine

The approved design pays the Prophet `FULFILLMENT_SUCCEEDED` 14 against `EVENT_RESOLVED_AS_WRITTEN` 7, charges an
Activist miss −4 in Rally mode and −2 in Momentum mode, grows the Weaver's links (base 6, increment 3, reset only by a
voided bet) and the Activist's streak (base 6, increment 2, reset by a miss or an era without a bet), and retires the
chain completion and break. As an engine, with every value of the design:

```json
{
  "maxEras": 5,
  "reasonPoints": [
    { "scoreReason": "ANNIHILATED_OUTCOME", "points": 6 },
    { "scoreReason": "ANNIHILATION_WASTED", "points": -1 },
    { "scoreReason": "EVENT_RESOLVED_AS_WRITTEN", "points": 7 },
    { "scoreReason": "FULFILLMENT_SUCCEEDED", "points": 14 },
    { "scoreReason": "EVENT_RESOLVED_DIFFERENTLY_THAN_WRITTEN", "points": -4 },
    { "scoreReason": "SECRET_OUTCOME_WON", "points": 6 },
    { "scoreReason": "SECRET_OUTCOME_MISSED", "points": -2 },
    { "scoreReason": "CHAIN_LINK_MISSED", "points": 0 },
    { "scoreReason": "CHAIN_COMPLETED", "points": 0 },
    { "scoreReason": "CHAIN_BROKEN", "points": 0 },
    { "scoreReason": "DECLARED_OUTCOME_MISSED_WITH_RALLY", "points": -4 },
    { "scoreReason": "DECLARED_OUTCOME_MISSED", "points": -2 },
    { "scoreReason": "CORRUPTED_OPPONENT_CARD", "points": 2 },
    { "scoreReason": "MIMIC_CONTRIBUTED_TO_WIN", "points": 1 },
    { "scoreReason": "MIMIC_NEVER_TRACED", "points": 4 },
    { "scoreReason": "EXPOSE_SIGNATURE_REVEALED", "points": 2 }
  ],
  "escalations": [
    { "name": "weaver-link", "scoreReasons": ["CHAIN_LINK_ADDED"], "base": 6, "increment": 3,
      "resetOn": ["VOIDED"] },
    { "name": "activist-streak",
      "scoreReasons": ["DECLARED_OUTCOME_WON", "DECLARED_OUTCOME_WON_WITH_RALLY"], "base": 6, "increment": 2,
      "resetOn": ["MISSED", "VOIDED", "NOT_PLACED"] }
  ]
}
```

The paradox and other reasons the design leaves at today's values are listed in `reasonPoints` in the same way, at
the values the run's variant configures: a re-score needs every reason the variant configures, so a complete request
lists them all.

A Weaver that records `CHAIN_LINK_ADDED` in eras 1, 2 and 4, `CHAIN_LINK_MISSED` in era 3 and a voided bet in era 5
scores 6, 9, 0, 12 and 0, and its run is 0 after era 5. An Activist that wins in eras 1 and 2, misses in Rally mode in
era 3 and wins in era 4 scores 6, 8, −4 and 6. A seat-era that records `CHAIN_LINK_ADDED,CHAIN_COMPLETED` adds the
link's points and nothing for the completion, whatever the run's variant paid for it.

## Evaluating a model

`POST /api/v1/scoring-models/evaluations` plays `gamesPerPlayerCount` games (1 000-200 000, default 20 000) of the
scoring layer alone for each requested player count. It is an analysis model, not a game engine: it never plays cards or
resolves events.

The request holds the `engine`, the `factions` at the table (at three and four players each game draws its set
uniformly from the combinations of them, at five players all five must be named, and a player count above the number of
factions is refused with `field` `playerCounts`), the `playerCounts`, a `seed`, an optional `sweep` (at most 64 items)
and exactly one `SeatEraRates` item per requested player count and faction (`field` `rates` for a missing, surplus or
repeated one).

### Reading the inputs from a report

A `SeatEraRates` item describes one seat-era of one faction at one player count:

| Field | Meaning | Read it from |
|---|---|---|
| `betReasons` | Chance that the seat-era's bet settles with each of the faction's own bet reasons | `reason_occurrences_per_era` of that faction and reason, in the cohort of the player count |
| `voidedRate` | Chance that a placed bet records no bet reason | `bet_voided_rate_per_era` of that faction |
| `otherReasons` | Mean occurrences per seat-era of every other reason, including reasons configured at 0 points | `reason_occurrences_per_era` of that faction and reason |

The rest, `1 − Σ betReasons − voidedRate`, is `NOT_PLACED`. Both metrics belong to
[analysis version 6](evidence-and-reports.md#reason-occurrences-and-voided-bets-analysis-version-6), so a report of a
recording run gives a model request directly. The rates of the model are measured with the priority bots; the same
run is then re-scored (below) to confirm the model on real games.

### Playing a modelled game

Each seat-era draws exactly one of: one of the seat's bet reasons, `VOIDED`, or `NOT_PLACED`, in the order the
`betReasons` are listed. A drawn bet reason is scored by the engine, and its class in the table above gives the outcome
used for resets. Each `otherReasons` item then adds `perEra × points` of its reason as an expected value, so an
`otherReasons` reason must be priced flat: a reason that belongs to an escalation, or that is a bet reason of any
faction, is refused with `field` `rates[i].otherReasons[j].scoreReason`. A bet reason that is not a bet reason of the
item's faction, a reason in `rates` that the engine does not price, and `betReasons` rates plus `voidedRate` above 1
(`field` `rates[i]`) are refused too. Every game lasts `maxEras`.

The stream of a game derives from the seed, the player count and the game index only, and the results are summed as
exact integers, so equal requests give byte-identical responses on any number of threads. A shared win counts 1/*k* to
each of its *k* winners. A cell's `ratio` is the faction's wins over the games it was seated in, times the player
count, so 1 is an even share; `lower` and `upper` are its 95% interval, from the sample variance of each game's win
share.

### Sweeps

Each sweep item moves one value by `+step` and by `−step` over the same games as the base evaluation, so the reported
`ratioChange` of every cell is the effect of the value, not noise. `parameter` is one of:

- `maxEras`;
- `reasonPoints.<REASON>`;
- `escalations.<name>.base` and `escalations.<name>.increment`;
- `rates.<playerCount>.<FACTION>.betReasons.<REASON>`;
- `rates.<playerCount>.<FACTION>.voidedRate`;
- `rates.<playerCount>.<FACTION>.otherReasons.<REASON>`.

Moving a `betReasons` rate or `voidedRate` takes the difference from `NOT_PLACED`, or gives it back to it. A sweep is
refused with `field` `sweep[i].parameter` when its path names something the request does not contain, and with
`sweep[i].step` when the step is zero, is not an integer for an integer value, moves the value out of its range, or
makes the rates sum above 1 or a rate fall below 0.

### One bet reason per seat-era

The model assumes at most one bet reason per seat-era. Under the default rules every faction meets it: a Weaver adds at
most one chain link per era, Annihilate and Rewrite are once-per-era specials, an Activist receives at most one
declaration score per era, and a Prophet writes at most `game.rules.foresight.writings-per-era` outcomes per era
(default 1). A writing counts only in the era it was written in, so an event that cascades into a later era does not
bring its writing along. The assumption fails only if those settings are raised, for example `writings-per-era` above 1
for Prophets, and the rules give no other way to record two bet reasons in one era. Then a faction's
`reason_occurrences_per_era` for its bet reasons sum to more than its placement rate (`bets_scored` per seat-game
divided by the eras played), and the difference is the mean excess of occurrences per seat-era over one bet reason,
which the model does not play (to read a share of seat-eras with more than one, count those seat-eras directly). The difference also absorbs a bet reason listed in an era where no bet was placed, which
settles nothing in the re-score but still occurs, so read a non-zero difference as an upper bound of the excess. Check
it on a recording run before reading a model result for such a faction. This is read from the rules and the game's
scoring code; it is not measured on a run.

## Re-scoring a run

`POST /api/v1/runs/{runId}/rescorings` re-scores the succeeded cases of one `variantLabel` and `tableId` of a run under
an `engine`, storing nothing.

- Every occurrence of a score reason recorded in a seat-era is scored by the engine, one by one. The recorded points are
  not used at all, so there is no "other" score kept at its recorded value.
- The seat-era bet outcome is derived as the bet metrics derive it and only drives resets.
- The race is judged after `maxEras`. A case whose game ended earlier by a timeline collapse or at its final era is
  judged where it ended; any other earlier end is `TRUNCATED`, enters no ratio and is counted in `truncatedCases`.
  Judge an engine on a recording variant (see [the recording variant](experiments.md#the-recording-variant)), where
  normal victory never ends a game early. A run with unfinished cases is re-scored over its succeeded cases and returns
  `complete: false`. A cell's interval is a block bootstrap over seeds.
- Before any case is read, the engine must price exactly what the run's variant configures: a configured reason the
  engine leaves unpriced is refused with `field` `engine`, the message naming every such reason, and a priced reason
  the variant does not configure is refused with `field` `engine.reasonPoints[i].scoreReason` or
  `engine.escalations[i].scoreReasons[j]`. A recorded reason that the variant does not configure fails the request the
  same way and is never counted as 0.
- An unknown run, or a `variantLabel` or `tableId` the run does not contain, is `404 RESOURCE_NOT_FOUND`.

A design that retires a score is re-scored by pricing it at 0 in `reasonPoints`: the reason is still recorded, so it is
still listed, and it adds nothing.

### Era placement, credit groups, a floor, seed selection and intervals

The optional fields of `simulation-api` 9.2.0 change how the same recorded actions are judged; a request without them
answers exactly as before.

- **Standings.** `engine.standings.format` is `TOTAL` (default: the highest total of the era scores wins) or
  `ERA_PLACEMENT`: each era ranks the seats with a positive era score, seats tied on a score share the sum of the awards
  of the places they occupy equally (`awards` defaults to `[2, 1]`, non-increasing, unlisted places award 0), and the
  highest accumulated match points win at the same endpoint. Match points are exact: scores 5, 5, 5 award 1, 1, 1 and
  6, 3, 3, 0 award 2, 0.5, 0.5, 0. An era without a positive score awards nothing. Ties for the highest standing split
  the win equally in both formats.
- **Control and difference.** With placement every cell also reports the highest-total result on the exact same judged
  cases and priced era scores (`control`) and the paired difference, placement ratio minus control ratio (`difference`).
  A player count reports `winnerChangedCases` (the placement winners differ from the control's), `sharedWinCases` and
  `fractionalWinCases`. The control's `lower` and `upper` are computed as the cell's own are.
- **Exclusive groups.** `engine.exclusiveGroups` credits, per seat-era, only the first listed reason that occurred, once
  at its flat price; every other occurrence of the group scores 0. A grouped reason needs a flat price, belongs to one
  group and to no escalation, and a repeated reason is refused at `engine.exclusiveGroups[i].reasons[j]`. Bet outcomes
  still come from the recorded reasons.
- **Minimum era score.** `engine.minimumEraScore` raises a priced seat-era to that floor before the seats are ranked and
  before the era is added to the total: a floor of 0 turns an era priced at -3 into 0.
- **Seeds.** `seeds` is `ALL` (default), `EVEN` or `ODD`, by zero-based position in the run's ascending list of distinct
  seeds, counted before any filter by case state, variant or table. For seeds 100 to 119 `ODD` selects 101, 103, to 119,
  for the cells and the case counts alike.
- **Block bootstrap.** `blockBootstrap` (`seed`, `resamples` 1,000 to 100,000, default 20,000) adds 95% percentile
  `interval`s over resamples of whole seed blocks. Placement, control and difference of a player count use the same
  resamples; the difference is computed within each resample before the percentiles are taken. A cell supported by
  fewer than two distinct seeds reports null intervals. Equal requests give equal intervals.
- **Sweeps** replay the same recording under the requested standings, groups, floor and seed selection.
- An expected-count evaluation (`evaluateScoringModel`) replays no recorded era, so it refuses `standings`
  `ERA_PLACEMENT`, `exclusiveGroups` and `minimumEraScore` with `INVALID_REQUEST`.

## Restoring the recorded cross-style baseline

The cross-style baseline's campaign server is gone; what remains is the output of the export scripts, one recording per
player count: `recording-{3,4,5}-cases.jsonl` (`cross-style-cases.sql`), `recording-{3,4,5}-events.jsonl`
(`cross-style-evidence.sql`, only `FactionAssigned`, `SpecialActionPlayed`, `ActivistDeclarationRecorded` and
`ScoresUpdated` of the succeeded game of each case), the experiment, run final and manifest files and a `SHA256SUMS`
over all of them. Those facts are everything `rescoreRun` reads: the bet outcome of a seat-era comes from the
specials played, the declarations and the score records, and the seats of a game from the faction assignments. The
variant's rules (maximum eras and the configured reasons) come from the baseline rules document the manifests pin; it is
not part of the export, but its sha256 is the digest the manifests carry, so the restore checks it.

```bash
# 1. Start the workbench once against an empty database so that it migrates the schema, then stop it.
# 2. Restore the three runs under their original run ids:
scripts/restore-cross-style-baseline.sh RECORDING_DIR RULES_DOCUMENT POSTGRES_CONTAINER
# 3. Verify the flat control of each recording against the handed-over rows:
python scripts/verify_cross_style_flat_control.py examples/cross-style-baseline/1.0.0/rescore-engine.json     RECORDING_DIR/recording-3-cases.jsonl RECORDING_DIR/recording-3-events.jsonl flat-control-3.json
```

The restore script checks every file against `SHA256SUMS` first, loads each recording in one transaction and checks the
case counts (3,000, 4,000 and 5,000 succeeded cases) and seeds (9,600,000 to 9,600,019, 9,700,000 to 9,700,039 and
9,800,000 to 9,800,199). It then runs the two export scripts on the restored database: their output must equal the
handed-over case and event files byte for byte, so nothing was lost. Columns the export never held are derived
deterministically (see the header of `cross-style-restore.sql`). Restoring into a database that already holds one of the
runs or experiments fails; use a fresh database.

The flat control prices every recorded reason at the recorded rule values and compares the sums with the recorded final
scores: no case may differ. The seats with the highest total may differ from the recorded winners only where the highest
total is tied and the recorded winner is one of the tied seats, which can only be a game settled by the tiebreak after the
total.
