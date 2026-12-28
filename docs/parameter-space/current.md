# Parameter space

Workbench serves a single rules catalog. Use `GET /api/v1/parameter-spaces` to discover its revision and
`GET /api/v1/parameter-spaces/6` to inspect the keys, service owners, baseline values, ranges and constraints.
The [catalog](../../src/main/resources/parameter-spaces/parameter-space.json) defines the grid.

## Preparing an experiment

Select a published rules bundle and preview the variant before creating the experiment. An empty preview
keeps the bundle's rules digest. A setting equal to its baseline drops out of the override list.

For example, set `game.rules.seal-max-uses-per-game` to 3 to allow one more Seal than the default.
Set `game.rules.probability.objective-mark-thread-shift` to 10 to double the default Thread shift.
Thread shifts must be positive. Changing Push also derives the corresponding negative Suppress shift.
Check the full grid constraints when changing hand and deal sizes, card weights or probability shifts.

Only the current catalog is available for new variants. A setting outside the catalog is rejected.
A successful preview does not qualify a bot to play. Each policy must support the complete round plan.

## The policy parameter space

The parameters of the parameterized bundle `faction-search` are served separately, as the **policy parameter space**
(`GET /api/v1/policy-parameter-spaces`), version 1: each parameter's default, range and step (see
[bot policies](../bot-policies.md)) and, for each faction, the **searched subset** a hunt of that faction varies: 12 to 16
parameters, always including the preferences for Scan, Intercept, Decoy, Trace and Obscure, plus the faction's own
specials, the shifters it supports its bet with and its own thresholds. Every other parameter stays at its
`faction-spread` default; a Weavers hunt, for example, does not search the preference for Seal.
