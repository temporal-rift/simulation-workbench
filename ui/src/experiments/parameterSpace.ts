import type {
  BooleanParameterDefinition,
  ChoiceParameterDefinition,
  EffectiveRules,
  ListItem,
  ListParameterDefinition,
  NumberParameterDefinition,
  ParameterDefinition,
  ParameterSpace,
} from '../api/generated'
import type { DraftOverride, OverrideKind } from './draft'

/** A parameter on a numeric grid. */
export type NumericParameter = NumberParameterDefinition & { type: 'NUMBER' }

/** An on/off parameter: its only values are `false` and `true`. */
export type BooleanParameter = BooleanParameterDefinition & { type: 'BOOLEAN' }

/** A parameter whose value is one of a set of names. */
export type ChoiceParameter = ChoiceParameterDefinition & { type: 'CHOICE' }

/** A parameter whose value is a list its rule allows, or, when it is optional, absent. */
export type ListParameter = ListParameterDefinition & { type: 'LIST' }

export function isNumericParameter(parameter: ParameterDefinition): parameter is NumericParameter {
  return parameter.type === 'NUMBER'
}

export function isBooleanParameter(parameter: ParameterDefinition): parameter is BooleanParameter {
  return parameter.type === 'BOOLEAN'
}

export function isChoiceParameter(parameter: ParameterDefinition): parameter is ChoiceParameter {
  return parameter.type === 'CHOICE'
}

export function isListParameter(parameter: ParameterDefinition): parameter is ListParameter {
  return parameter.type === 'LIST'
}

/** The numeric parameters of the space, each on its grid. */
export function numericParameters(space: ParameterSpace): NumericParameter[] {
  return space.parameters.filter(isNumericParameter)
}

function decimalPlaces(value: number): number {
  const text = String(value)
  const point = text.indexOf('.')
  return point < 0 ? 0 : text.length - point - 1
}

/**
 * Every value the parameter takes: from its minimum to its maximum in steps of its step. Computed on whole numbers
 * scaled by the finest decimal place, so steps of 0.25 do not drift.
 */
export function gridValues(parameter: NumberParameterDefinition): string[] {
  const scale = 10 ** Math.max(decimalPlaces(parameter.min), decimalPlaces(parameter.max), decimalPlaces(parameter.step))
  const step = Math.round(parameter.step * scale)
  if (step <= 0) {
    return []
  }
  const values: string[] = []
  for (let scaled = Math.round(parameter.min * scale); scaled <= Math.round(parameter.max * scale); scaled += step) {
    values.push(String(scaled / scale))
  }
  return values
}

/** A list value as it is typed and shown: JSON, `null` for absent. */
export function listText(value: readonly ListItem[] | null): string {
  return JSON.stringify(value)
}

/** The lists a list parameter offers as suggestions: each allowed list, or its baseline. */
export function suggestedLists(parameter: ListParameter): string[] {
  const lists = parameter.rule.kind === 'ALLOWED_LISTS' ? parameter.rule.lists.map(listText) : [listText(parameter.baseline)]
  return parameter.optional ? [...lists, listText(null)] : lists
}

function describeList(parameter: ListParameter): string {
  const rule = parameter.rule
  const allowed =
    rule.kind === 'NON_INCREASING_INTEGERS'
      ? `${rule.minLength} to ${rule.maxLength} whole numbers, the first from ${rule.firstMin} to ${rule.firstMax} and each later one from ${rule.min} up to the one before it`
      : rule.kind === 'ALLOWED_LISTS'
        ? `one of ${rule.lists.map(listText).join(', ')}`
        : 'a list the service accepts'
  return `Baseline ${listText(parameter.baseline)}; ${allowed}${parameter.optional ? ', or null to leave it out' : ''}.`
}

/** The parameter as a designer weighs it: where it stands and what it may become. */
export function describeParameter(parameter: ParameterDefinition): string {
  if (isBooleanParameter(parameter)) {
    return `Baseline ${parameter.baseline}, either false or true.`
  }
  if (isChoiceParameter(parameter)) {
    return `Baseline ${parameter.baseline}, one of ${parameter.values.join(', ')}.`
  }
  if (isListParameter(parameter)) {
    return describeList(parameter)
  }
  return `Baseline ${parameter.baseline}, from ${parameter.min} to ${parameter.max} in steps of ${parameter.step}.`
}

/** How a draft holds a value of the parameter. */
export function overrideKindOf(parameter: ParameterDefinition): OverrideKind {
  if (isBooleanParameter(parameter)) {
    return 'switch'
  }
  if (isChoiceParameter(parameter)) {
    return 'choice'
  }
  return isListParameter(parameter) ? 'list' : 'number'
}

/** A new override of the parameter, starting at its baseline: as text for a number or a list, as itself otherwise. */
export function initialOverride(parameter: ParameterDefinition): DraftOverride {
  const kind = overrideKindOf(parameter)
  if (isBooleanParameter(parameter)) {
    return { key: parameter.key, kind, value: parameter.baseline }
  }
  if (isListParameter(parameter)) {
    return { key: parameter.key, kind, value: listText(parameter.baseline) }
  }
  return { key: parameter.key, kind, value: String(parameter.baseline) }
}

/** Use the bundle's actual values while retaining the space's constraints and choices. */
export function withBundleBaselines(space: ParameterSpace, properties: EffectiveRules['properties']): ParameterSpace {
  const parameters = space.parameters.flatMap((parameter): ParameterDefinition[] => {
    const value = properties[parameter.key]
    if (isNumericParameter(parameter) && typeof value === 'number') {
      return [{ ...parameter, baseline: value }]
    }
    if (isBooleanParameter(parameter) && typeof value === 'boolean') {
      return [{ ...parameter, baseline: value }]
    }
    if (isChoiceParameter(parameter) && typeof value === 'string') {
      return [{ ...parameter, baseline: value }]
    }
    if (isListParameter(parameter)) {
      if (value === undefined && parameter.optional) {
        return [{ ...parameter, baseline: null }]
      }
      if (Array.isArray(value) && value.every((item) => typeof item === 'number' || typeof item === 'string')) {
        return [{ ...parameter, baseline: value }]
      }
    }
    return []
  })
  return { ...space, parameters }
}

/** The newest space the workbench serves, the one a new override is chosen from. */
export function newestSpace(spaces: readonly ParameterSpace[]): ParameterSpace | null {
  return spaces.reduce<ParameterSpace | null>((newest, space) => (newest === null || space.version > newest.version ? space : newest), null)
}

/** The space a variant's overrides were chosen from, or the newest one for a variant that has none yet. */
export function spaceOf(spaces: readonly ParameterSpace[], version: number | null): ParameterSpace | null {
  return (version === null ? null : spaces.find((space) => space.version === version)) ?? newestSpace(spaces)
}
