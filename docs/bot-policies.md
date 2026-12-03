# Bot policies

## Bot policies

Three baseline policies play every normal decision window. Each decision uses one frozen
`EntitledObservation` per seat: the seat's own faction and hand (in action rounds every card with its
playability, and the playable ones as candidates), the visible events (printed weights, the current era's
public band once published, plus an exact weight only when the seat earned it, for example through Scan), the
other participants' identifiers, the board, and the open window. The board holds the current era's public
Activist declarations, the latest public round summary, the seat's own accepted submissions of the era, the
game's public Weaver chain (its length, the pending link, and the event of each confirmed link), the events that
have cascaded in the game, the public scores of the seat and of every other participant, and the open paradoxes;
every board fact is settled before the window opens, and timers and revisions are never read. Each visible event
also says whether it is stalled. The observation also carries the table's rules, the paradox rules every
player knows before the game starts (whether Detonate contests Stabilize, what Stabilize, Detonate and a cascade
cost, the Tapestry protection mode, whether Chain Conflict is on, the standings format, the chain length that completes a Weaver chain and the number of
distinct cascaded events that collapse the timeline), read from the case's effective rules. A lane that does not
serve the confirmed link events or the cascaded events reads as having none. Observer evidence, opposing hands or credentials, and
execution-control state have no field on the type, so they cannot influence a choice. An observation without
board facts keeps the canonical text it had before the board existed, so retained evidence still compares equal; an
observation without table rules reads as the served defaults and compares equal to a reproduction that attaches them.

| Bundle | Id / version | Behavior |
|---|---|---|
| `random` | `random` / `1.0.0` | Uniform seeded draw over the canonically ordered candidates, pass or decline included |
| `faction-greedy` | `faction-greedy` / `1.0.0` | One recipe for every faction: reads the board, skips wasted actions and specials the table reports unavailable, backs its own commitment, does not feed another player's declaration, plays its faction's counter on its trigger, and chooses paradox cards by its stake and the table's costs |
| `faction-spread` | `faction-spread` / `1.0.0` | `faction-greedy` with its bets spread over the era's events instead of piled on one outcome, and counterplay against a public chain (see below) |

A manifest references a bundle by `id`, `version`, and `artifactDigest`. The digest is the SHA-256 of the bundle's
`id`, `version` and behavior revision, a short constant held in `BaselinePolicies`; it never depends on prose, so the
descriptions above can change without moving it. The baselines accept no parameters. An unknown id/version
or any parameter yields `INVALID_EXPERIMENT`; a wrong digest yields `MANIFEST_MISMATCH`. A manifest that pins a digest
an earlier release served is therefore refused until it names the current one, which the policy catalog lists.

**Changing a bot.** Each bundle's decisions over a fixed set of observations and seeds (every faction, every window,
and the board situations the bots react to) are hashed and recorded in `BundleBehaviorPinningTest`. Any change of what a
bundle decides fails its test. The fix is to bump the bundle's revision in `BaselinePolicies` and record the new hash in
the same commit, which gives the bundle a new digest. `faction-greedy` and `faction-spread` share the recipe and the
paradox layer, so a change there moves both and both revisions are bumped.

Windows covered: seven-to-five hand selection, declaration or decline, action rounds (every card and
special target shape, or pass), paradox resolution (card or pass; an empty offer passes), and terminal
readiness. Candidates are enumerated in one canonical order from published submission shapes and entitled
state only; the services stay authoritative for legality, resolution, and scoring.

**Entropy.** Each stream is derived from the policy seed, seat, window key, and rejection count under its own
domain-separation label. Service entropy is never an input, so equal observation, version, and seed always give
the same choice.

**`faction-greedy` preferences.** Each faction has an affinity per card type and special action, and a lean
toward the highest or lowest known outcome weight (suppress-style actions by Erasers and raise-style actions by
the others aim at the leading outcome). Activists prefer declaring over declining; reactive paradox cards rank
by faction (for example Stabilize for Prophets and Weavers, Detonate for Erasers). Players are targeted by seeded
tie-break only, since opponents' factions and hands are hidden. Because it sees only printed weights, every seat aims
at the same printed leader, and counters such as Tapestry, Reweave, Seal, Fulfillment, Expose, Mimic and Corrupt
rank below ordinary cards and are rarely played.

**`faction-greedy` recipe.** It keeps the affinity table above and applies the same rules to every faction:

- *Read the board.* Outcomes rank by public band (none counts as `MEDIUM`), then by own Scan value, else printed
  weight; the rank is the share of outcomes strictly below, 0 to 100. No band edge is assumed.
- *Skip waste.* Once the service refuses a special in a window, it does not try it there again on the same event or
  participant. It never plays
  a Foresight on an event it wrote this era, a second Thread or Rewrite in an era (a Thread again only after its
  Tapestry absorbed an erasure), an Obscure in Round 3, a Reweave unless its Thread outcome fell to `LOW` with no
  Tapestry armed, a Tapestry below two confirmed links, a Fulfillment or Seal off its
  written outcome, a Mimic off its Rewrite outcome, an Expose or Corrupt against a participant the previous round's
  summary does not show playing a Probability Shifter card, or a raise toward a `LOW` outcome when the same card or
  special has another target.
- *Back its own commitment* (the declared, rewritten, threaded or written outcome): `+200` on a Push, Swing or Mimic
  toward it; *don't feed others*: `-200` toward another participant's declared outcome.
- *Play the counter on its trigger:* Tapestry, Reweave and Fulfillment (on a `HIGH` written outcome) at affinity 7,
  Seal at 6, Expose, Mimic and Corrupt at 5, all above ordinary cards.

It has no rule aimed at a faction. A change to any of these rules is a new behavior revision, made only for a defect
(a wasted action, an illegal choice, a counter that never fires), never to move a win ratio.

**Paradox choice and Tapestry.** On top of the recipe:

- *Paradox cards by stake and cost, not habit.* The observation carries the table's announced paradox rules (contest
  on or off, Stabilize, Detonate and cascade values, the Tapestry rule), read from the case's effective rules. For each
  affected event the bot values clearing as its stake (3 when an outcome of the event is its own commitment) plus the
  Stabilize value, and cascading as minus that stake plus the Detonate value while Detonate contests Stabilize, or plus
  the size of the cascade penalty while it does not. It plays Stabilize when clearing is positive and better, Detonate
  when cascading is positive, and otherwise the recipe's choice with Stabilize and Detonate excluded. It does not weigh an
  imminent collapse; only `faction-spread` reads the cascaded events.
- *Tapestry by protection mode.* Under `CONFLICT_STANDS` (the served default) a second Thread is always wasted and
  Reweave stays allowed with Tapestry armed. Under `ABSORBS` the recipe's own rule holds. Under `BLOCKS_ERASURE` the
  blocked Annihilate leaves the protected link pending, so a second Thread is wasted and Reweave is no escape while
  Tapestry is armed. Rules recorded with the retired boolean read as the mode it meant (`false` → `CONFLICT_STANDS`,
  `true` → `ABSORBS`), and a replay compares the rules by the mode they mean.

See `docs/balance-criteria/current.md`.

**`faction-spread`.** With `faction-greedy` every faction aims its leading action at the one top-ranked outcome of
the era, so at five players the Activist, Revisionist, Prophet and Weaver bet on the same outcome and the Eraser
annihilates it. `faction-spread` is a second reasonable bot, so a rule change counts only if it moves results the same
way under both. It is `faction-greedy` (same recipe, paradox layer, chain contest and availability filter, with
`faction-greedy` itself unchanged) with these differences:

- *Event favorite.* Within one event, the outcome with the highest public band, then own Scan value else printed
  weight; ties are drawn by seed.
- *Spread bets.* For Thread, Rewrite, Foresight, Reweave and the Rally/Momentum declaration, the target event is a
  seeded draw among the era's live events (not stalled, the action still open, not wasted or refused, and for Thread and
  Reweave not the event of a confirmed chain link), weighted by each event favorite's known weight; the bet names
  that event's favorite.
- *Prophet runner-up.* On the drawn event, Foresight names the favorite with probability 1/2 and the event's second
  outcome otherwise.
- *Eraser target.* Annihilate targets a seeded draw among event favorites weighted by known weight; the contest of a
  public chain of at least two confirmed links still comes first.
- *No feeding a public link.* A seat other than the Weaver's scores a Push or Swing toward the public pending link's
  outcome `-200`, as toward another participant's declared outcome, unless it is its own commitment.
- *Break a leading chain.* In paradox resolution a seat other than the Weaver's plays Detonate on a Chain Conflict when
  the active public chain has at least the chain length minus two confirmed links. A seat that leads the public scores
  (no other seat higher) also plays Detonate on an open paradox not yet cascaded when the distinct cascaded events
  already equal the collapse limit minus one. Otherwise the paradox layer decides.

Its draws come from the decision's policy entropy, so equal seed, seat, window, rejection count and observation give
equal decisions; a rejected candidate changes the stream, so the retry redraws.

**Unavailable specials.** The bot never proposes a special the table reports unavailable this round. The
observation marks each playable special with the reason the projection's per-round special availability gives (not
eligible this era or round, era or game budget used, jammed); the bot excludes every marked special before the rest
of its recipe decides, so it stops spending attempts on specials the game would refuse. The report is advisory: a special refused for its target or a prerequisite is still excluded and retried.

**Window procedure.** The runner implements `ParticipantGateway` over the generated participant clients and drives
`DecisionWindowService`: every seat's observation is frozen and every choice computed before any submission, then
submissions go out in seat order. A rejected candidate is recorded and excluded. The budget counts
rejected candidates: while the seat's rejection count is still below the manifest's
`maxRejectedCandidatesPerWindow`, the policy reselects from a refreshed observation; once the count
reaches the budget, the seat instead submits an available pass or decline fallback, or returns
`POLICY_EXHAUSTED` (distinct from pass and decline) when none remains unexcluded. So a budget of `1`
means the first rejection goes straight to the fallback with no policy reselection, and a budget of
`2` means one policy reselection before the fallback; it never invents a legal choice. A missing acknowledgement is reconciled against accepted
state before any retry, so an accepted action is never spent twice; a seat whose accepted state never becomes current is reported as `ReconciliationPending`
(the runner must reconcile it before submitting again), and a seat shown not to have been spent after one
resubmission is reported as `NotAccepted`. Either way the results of the other seats are kept.

**Limitations.** Neither policy models authoritative resolution, scoring, or opponents, and terminal readiness has
no dedicated participant operation in the pinned contracts, so the gateway maps it to the runner's continuation
signal. Bot results characterize these baselines only and do not establish human balance.

## `faction-search`: a parameterized policy

`faction-search` 1.0.0 is `faction-spread` whose preferences, leans, thresholds and spread behaviors are parameters, so a
seat can play a strategy the standard bots never play. It serves two uses: finding a faction's best response (see
[search campaigns](search-campaigns.md)) and seating several fixed play styles at one table in an ordinary experiment.

**Parameters.** Every parameter is an integer on a declared grid (`GET /api/v1/policies` lists each one with its default,
range and step, and `GET /api/v1/policy-parameter-spaces` serves the space). A parameter left out reads as its default,
which is the value `faction-spread` holds, so a manifest that names none plays exactly as `faction-spread` does, decision
for decision and in the use of its entropy.

| Key | Meaning | Range |
|---|---|---|
| `affinity.card.<FACTION>.<CARD>` | How strongly the faction favors playing that card type | 0 to 8 |
| `affinity.special.<FACTION>.<ACTION>` | How strongly the faction favors that special action | 0 to 8 |
| `lean.support.<FACTION>` | The end of the known outcome weights Push and Swing aim at: 0 leading, 1 trailing, 2 neutral | 0 to 2 |
| `lean.suppress.<FACTION>` | The same for Suppress | 0 to 2 |
| `threshold.chainThreatLinks.<FACTION>` | Confirmed links from which the faction contests a Weaver chain | 1 to 4 |
| `threshold.tapestryLinks.<FACTION>` | Confirmed links a Weaver waits for before Tapestry | 1 to 4 |
| `threshold.stakeValue.<FACTION>` | What a commitment is worth when it chooses paradox cards | 0 to 8 |
| `threshold.commitmentBonus.<FACTION>`, `threshold.declaredByOtherPenalty.<FACTION>` | The bonus for backing its own commitment and the penalty for feeding another seat's declared outcome | 0 to 600 in steps of 100 |
| `threshold.protectAffinity.<FACTION>`, `threshold.guardAffinity.<FACTION>`, `threshold.counterAffinity.<FACTION>` | The affinity of protecting, guarding and countering plays when their trigger is present | 0 to 9 |
| `threshold.chainBreakMargin.<FACTION>` | Links short of completion at which a seat other than the Weaver's tears a Chain Conflict | 0 to 3 |
| `spread.betSpreading.<FACTION>`, `spread.contestChain.<FACTION>`, `spread.avoidPublicLink.<FACTION>`, `spread.detonate.<FACTION>` | Switches (0 or 1): spreading bets over events, contesting a leading chain, not feeding the public link, breaking a chain or finishing a collapse by Detonate | 0 to 1 |
| `spread.runnerUpPercent.<FACTION>` | How often the Prophet writes the runner-up (the default 50 is the single coin `faction-spread` draws) | 0 to 100 in steps of 25 |

Every parameter acts only on the seat that plays its faction, so one parameter set at a table changes the play of one
faction and leaves the others as `faction-spread` plays them.

**Identity.** The artifact digest of an entry hashes the bundle id, version, behavior revision and the parameters that
differ from their defaults, so two manifests that name the same values name the same digest, and a digest that does not
follow the parameters is refused with `MANIFEST_MISMATCH`. A manifest names the bundle once for each parameter set, and a
table seat that shares an id and version with another entry names the entry by `policyDigest`. A parameter outside the
schema, or a value outside its range or off its step, is refused with `INVALID_EXPERIMENT`; the baselines still accept no
parameter. A run's cases and reports carry the digest, so the cohorts of a table that seats several sets tell them apart.

**Limitations.** Results of bots that play `faction-search` characterize bot strategies only and say nothing about
balance among human players.
