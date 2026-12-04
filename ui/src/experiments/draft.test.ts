import { beforeEach, describe, expect, it } from 'vitest'
import type { StoredExperimentManifest } from '../api/generated'
import { experimentTemplates, laneBundles, manifest } from '../test/fixtures'
import {
  BUNDLES_FIELD,
  alignToLanes,
  applyTemplate,
  bundleFromLane,
  clearDraft,
  draftToManifest,
  emptyDraft,
  errorWithin,
  fingerprint,
  incomparableFields,
  hasUnsentDraft,
  loadDraft,
  localProblems,
  manifestToDraft,
  overrideValue,
  saveDraft,
  seedList,
} from './draft'

beforeEach(() => window.sessionStorage.clear())

describe('the draft and its manifest', () => {
  it('round-trips a manifest', () => {
    expect(draftToManifest(manifestToDraft(manifest()))).toEqual(manifest())
  })

  it('sorts player counts and reads seeds typed in any separator', () => {
    const draft = { ...emptyDraft(), seeds: '42, 43\n44  45', playerCounts: [5, 3] }

    expect(seedList(draft.seeds)).toEqual(['42', '43', '44', '45'])
    expect(draftToManifest(draft).playerCounts).toEqual([3, 5])
  })

  it('leaves incomplete numbers for the service to refuse, instead of inventing them', () => {
    const sent = draftToManifest({ ...emptyDraft(), concurrency: '', caseWallTimeoutSeconds: 'abc' })

    expect(sent.concurrency).toBeUndefined()
    expect(sent.caseWallTimeoutSeconds).toBeNaN()
  })

  it('assigns each seat of a table the policy chosen for it, for as many seats as the largest player count', () => {
    const draft = manifestToDraft(manifest())
    draft.tables[0]!.seats = ['random@v1', 'faction-greedy@v1', '', '', '']

    expect(draftToManifest(draft).tables[0]!.seats).toEqual([
      { seatIndex: 0, policyId: 'random', policyVersion: 'v1' },
      { seatIndex: 1, policyId: 'faction-greedy', policyVersion: 'v1' },
      { seatIndex: 2, policyId: '', policyVersion: '' },
    ])
  })

  it('reads a manifest frozen before seat tables as one uniform table for each of its policies', () => {
    const frozen = {
      ...manifest(),
      schemaVersion: 1 as const,
      tables: undefined,
      policies: [
        {
          id: 'random',
          version: 'v1',
          artifactDigest: 'a'.repeat(64),
          parameters: {},
          seatAssignment: [{ seatIndex: 0, policyId: 'random', policyVersion: 'v1' }],
        },
      ],
    }
    const draft = manifestToDraft(frozen as never)

    expect(draft.tables).toEqual([{ id: 'random', seats: ['random@v1', 'random@v1', 'random@v1', '', ''] }])
  })

  it('finds the parameters that are not a JSON object before anything is sent', () => {
    const draft = manifestToDraft(manifest())
    draft.policies[0]!.parameters = '[1]'

    expect(localProblems(draft, null)).toEqual({ 'policies[0].parameters': 'Parameters must be a JSON object, for example {}.' })
    expect(localProblems(manifestToDraft(manifest()), laneBundles())).toEqual({})
  })

  it('asks for a bundle on every variant that has none', () => {
    const draft = manifestToDraft(manifest())
    draft.variants[1]!.bundle = null

    expect(localProblems(draft, laneBundles())).toEqual({ 'variants[1]': 'Choose the bundle this variant runs.' })
  })

  it('refuses a selected bundle no lane serves as selected, including under changed provenance', () => {
    const draft = manifestToDraft(manifest())
    const rebuilt = laneBundles()
    rebuilt[1]!.services.gameService.sourceRevision = 'fedcba9'
    const stale = 'No configured lane serves this bundle as selected. Choose the bundle again.'

    expect(localProblems(draft, rebuilt)).toEqual({ 'variants[1]': stale })
    expect(localProblems(draft, [])).toEqual({ 'variants[0]': stale, 'variants[1]': stale })
    expect(localProblems(draft, null)).toEqual({})
  })

  it('sends the selected bundles exactly, with the services and contracts they share', () => {
    const [baseline, candidate] = laneBundles()
    const draft = manifestToDraft(manifest())
    draft.variants[0]!.bundle = bundleFromLane(baseline!)
    draft.variants[1]!.bundle = bundleFromLane(candidate!)

    const sent = draftToManifest(draft)

    expect(sent.variants.map((variant) => [variant.effectiveRulesDigest, variant.effectiveContentDigest])).toEqual([
      [baseline!.effectiveRulesDigest, baseline!.effectiveContentDigest],
      [candidate!.effectiveRulesDigest, candidate!.effectiveContentDigest],
    ])
    expect(sent.variants[0]!.rulesArtifact).toEqual(baseline!.rulesArtifact)
    expect(sent.services).toEqual(baseline!.services)
    expect(sent.contracts).toEqual(baseline!.contracts)
  })

  it('names every field in which the selected bundles differ and blocks sending them', () => {
    const [baseline, candidate] = laneBundles()
    const draft = manifestToDraft(manifest())
    draft.variants[0]!.bundle = bundleFromLane(baseline!)
    draft.variants[1]!.bundle = bundleFromLane({
      ...candidate!,
      services: { ...candidate!.services, readService: { imageDigest: candidate!.services.readService.imageDigest, sourceRevision: 'fedcba9' } },
      contracts: { 'session-api': '3.1.0', 'action-api': '7.1.0' },
    })

    expect(incomparableFields(draft)).toEqual(['contracts.action-api', 'contracts.session-api', 'services.readService.sourceRevision'])
    expect(localProblems(draft, null)[BUNDLES_FIELD]).toBe(
      'The selected bundles are not comparable: they differ in contracts.action-api, contracts.session-api, services.readService.sourceRevision.',
    )
  })

  it('fills a template with one slot per variant, assigning distinct bundles while they last', () => {
    const template = experimentTemplates()[1]!
    const filled = applyTemplate({ ...emptyDraft(), name: 'mine' }, template, laneBundles().slice(0, 1))

    expect(filled.name).toBe('mine')
    expect(filled.variants.map((variant) => variant.label)).toEqual(['baseline', 'candidate'])
    expect(filled.variants[0]!.bundle?.effectiveRulesDigest).toBe(laneBundles()[0]!.effectiveRulesDigest)
    expect(filled.variants[1]!.bundle).toBeNull()
    expect(filled.seeds).toBe('42')
    expect(filled.playerCounts).toEqual([3, 4, 5])
    expect(filled.factionSets).toHaveLength(16)
    expect(filled.policies).toEqual([{ id: 'random', version: 'v1', artifactDigest: '9'.repeat(64), parameters: '{}' }])
    expect(filled.tables).toEqual([{ id: 'random', seats: Array.from({ length: 5 }, () => 'random@v1') }])
    expect([filled.concurrency, filled.caseWallTimeoutSeconds, filled.maxRejectedCandidatesPerWindow]).toEqual(['3', '3600', '10'])
  })

  it('changes its fingerprint when the draft changes', () => {
    const before = fingerprint(draftToManifest(manifestToDraft(manifest())))
    const edited = manifestToDraft(manifest())
    edited.name = 'renamed'

    expect(fingerprint(draftToManifest(edited))).not.toBe(before)
  })
})

describe('variant overrides', () => {
  const threshold = 'game.rules.win-score-threshold'
  const switchKey = 'game.rules.scoring.expose-requires-declared-event'
  const withOverrides = () => {
    const draft = manifestToDraft(manifest())
    draft.variants[1]!.parameterSpaceVersion = 1
    draft.variants[1]!.overrides = [{ key: threshold, kind: 'number', value: '22' }]
    return draft
  }

  it('sends the overrides and the digest the service computed for them, not the baseline digest', () => {
    const sent = draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)])

    expect(sent.variants[1]).toMatchObject({ parameterSpaceVersion: 1, overrides: { [threshold]: 22 }, effectiveRulesDigest: 'f'.repeat(64) })
    expect(sent.variants[0]).not.toHaveProperty('overrides')
    expect(sent.variants[0]!.effectiveRulesDigest).toBe(manifest().variants[0]!.effectiveRulesDigest)
  })

  it('sends a value that is not a number as null, for the service to refuse on its row', () => {
    const draft = withOverrides()
    draft.variants[1]!.overrides[0]!.value = '2x'

    expect(draftToManifest(draft).variants[1]!.overrides).toEqual({ [threshold]: null })
  })

  it('reports a value that is not a number, and rules the service has not answered, on the rows they belong to', () => {
    const draft = withOverrides()
    draft.variants[1]!.overrides.push({ key: 'game.rules.probability.push-shift.II', kind: 'number', value: '' })

    expect(localProblems(draft, laneBundles(), [undefined, undefined])).toEqual({
      'variants[1].overrides.game.rules.probability.push-shift.II': 'Enter a number.',
      'variants[1].overrides': 'The rules of this variant are not known yet.',
    })
    expect(localProblems(withOverrides(), laneBundles(), [undefined, 'f'.repeat(64)])).toEqual({})
  })

  it('sends a switch as the boolean it is set to and finds nothing to correct in it', () => {
    const draft = withOverrides()
    draft.variants[1]!.overrides = [{ key: switchKey, kind: 'switch', value: false }]

    expect(draftToManifest(draft, [undefined, 'f'.repeat(64)]).variants[1]!.overrides).toEqual({ [switchKey]: false })
    expect(localProblems(draft, laneBundles(), [undefined, 'f'.repeat(64)])).toEqual({})
  })

  it('keeps a switch of a frozen variant a boolean when the draft is copied from it', () => {
    const frozen = draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)])
    frozen.variants[1]!.overrides = { [threshold]: 22, [switchKey]: true }

    const copied = manifestToDraft(frozen as StoredExperimentManifest)

    expect(copied.variants[1]!.overrides).toEqual([
      { key: threshold, kind: 'number', value: '22' },
      { key: switchKey, kind: 'switch', value: true },
    ])
  })

  it('reads a typed value as a number and a switch as itself', () => {
    const number = (value: string) => overrideValue({ kind: 'number', value })
    const flag = (value: boolean) => overrideValue({ kind: 'switch', value })
    expect([number('22'), number(' 1.5 '), number(''), number('2x'), flag(true), flag(false)]).toEqual([22, 1.5, undefined, undefined, true, false])
  })

  it('reads a choice as its name and a typed list as JSON, with null for absent', () => {
    const list = (value: string) => overrideValue({ kind: 'list', value })
    expect(overrideValue({ kind: 'choice', value: 'BLOCKS_ERASURE' })).toBe('BLOCKS_ERASURE')
    expect(overrideValue({ kind: 'choice', value: '' })).toBeUndefined()
    expect([list('[3, 1, 0]'), list('["A","B"]'), list('null'), list('[2,'), list('[true]'), list('[[1]]'), list('2')]).toEqual([
      [3, 1, 0],
      ['A', 'B'],
      null,
      undefined,
      undefined,
      undefined,
      undefined,
    ])
  })

  it('sends a choice and a list as the values they are and reports a list that is not one', () => {
    const draft = withOverrides()
    draft.variants[1]!.overrides = [
      { key: 'game.rules.tapestry.protection', kind: 'choice', value: 'BLOCKS_ERASURE' },
      { key: 'game.rules.standings.awards', kind: 'list', value: '[3, 1, 0]' },
      { key: 'game.rules.scoring.exclusive-credit-groups.eraser-credit', kind: 'list', value: 'null' },
    ]

    expect(draftToManifest(draft, [undefined, 'f'.repeat(64)]).variants[1]!.overrides).toEqual({
      'game.rules.tapestry.protection': 'BLOCKS_ERASURE',
      'game.rules.standings.awards': [3, 1, 0],
      'game.rules.scoring.exclusive-credit-groups.eraser-credit': null,
    })
    draft.variants[1]!.overrides[1]!.value = '[3, 1'
    expect(localProblems(draft, laneBundles(), [undefined, 'f'.repeat(64)])).toEqual({
      'variants[1].overrides.game.rules.standings.awards': 'Enter a list such as [2, 1], or null.',
    })
  })

  it('keeps the kind of every value of a frozen variant when the draft is copied from it', () => {
    const frozen = draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)])
    frozen.variants[1]!.overrides = { mode: 'ABSORBS', awards: [2, 1], group: null }

    const copied = manifestToDraft(frozen as StoredExperimentManifest)

    expect(copied.variants[1]!.overrides).toEqual([
      { key: 'mode', kind: 'choice', value: 'ABSORBS' },
      { key: 'awards', kind: 'list', value: '[2,1]' },
      { key: 'group', kind: 'list', value: 'null' },
    ])
  })

  it('round-trips the overrides of a frozen variant', () => {
    const frozen = draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)])

    const back = manifestToDraft(frozen)

    expect(back.variants[1]).toMatchObject({ parameterSpaceVersion: 1, overrides: [{ key: threshold, value: '22' }] })
    expect(back.variants[0]).toMatchObject({ parameterSpaceVersion: null, overrides: [] })
  })

  it('rebases a copied variant with overrides onto the lane bundle it was copied from', () => {
    const frozen = draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)])
    const copied = manifestToDraft(frozen)

    const aligned = alignToLanes(copied, laneBundles())

    expect(aligned.variants[1]!.bundle).toEqual(bundleFromLane(laneBundles()[1]!))
    expect(localProblems(aligned, laneBundles(), [undefined, 'f'.repeat(64)])).toEqual({})
    expect(alignToLanes(aligned, laneBundles())).toBe(aligned)
  })

  it('leaves a variant without overrides, and a bundle no lane serves, as they are', () => {
    const plain = manifestToDraft(manifest())
    const unserved = withOverrides()
    unserved.variants[1]!.bundle!.contentArtifact.digest = '0'.repeat(64)
    unserved.variants[1]!.bundle!.effectiveRulesDigest = '0'.repeat(64)

    expect(alignToLanes(plain, laneBundles())).toBe(plain)
    expect(alignToLanes(unserved, laneBundles())).toBe(unserved)
  })

  it('keeps a copied variant unserved when its services or contracts no longer match the lane', () => {
    const copied = manifestToDraft(draftToManifest(withOverrides(), [undefined, 'f'.repeat(64)]))
    copied.variants[1]!.bundle!.contracts['session-api'] = '0.0.1'

    expect(alignToLanes(copied, laneBundles())).toBe(copied)
  })

  it('fills variants a draft kept before overrides existed', () => {
    window.sessionStorage.setItem(
      'workbench.experiment-draft.v3',
      JSON.stringify({ draft: { name: 'old', variants: [{ label: 'baseline', bundle: null }] } }),
    )

    expect(loadDraft()?.draft.variants).toEqual([{ label: 'baseline', bundle: null, parameterSpaceVersion: null, overrides: [] }])
  })
})

describe('error placement', () => {
  it('finds an error on a list or anything inside it', () => {
    const errors = { 'seeds[1]': 'duplicate', name: 'too long' }

    expect(errorWithin(errors, 'seeds')).toBe('duplicate')
    expect(errorWithin(errors, 'name')).toBe('too long')
    expect(errorWithin(errors, 'policies')).toBeUndefined()
    expect(errorWithin({ seedsOther: 'x' }, 'seeds')).toBeUndefined()
  })
})

describe('draft persistence', () => {
  it('keeps the unsent draft for the tab and clears it', () => {
    saveDraft({ draft: { ...emptyDraft(), name: 'half' }, basedOn: { experimentId: 'e', name: 'base' } })

    expect(hasUnsentDraft()).toBe(true)
    expect(loadDraft()).toEqual({ draft: { ...emptyDraft(), name: 'half' }, basedOn: { experimentId: 'e', name: 'base' } })
    clearDraft()
    expect(loadDraft()).toBeNull()
  })

  it('ignores storage it cannot read and fills what an older draft lacks', () => {
    window.sessionStorage.setItem('workbench.experiment-draft.v3', 'not json')
    expect(loadDraft()).toBeNull()

    window.sessionStorage.setItem('workbench.experiment-draft.v3', JSON.stringify({ draft: { name: 'old' } }))
    expect(loadDraft()?.draft).toEqual({ ...emptyDraft(), name: 'old' })
  })

  it('never stores a credential', () => {
    saveDraft({ draft: emptyDraft(), basedOn: null })

    expect(JSON.stringify(Object.entries(window.sessionStorage))).not.toMatch(/token|bearer/i)
  })
})
