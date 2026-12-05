import { useQuery } from '@tanstack/react-query'
import { useId } from 'react'
import type { ParameterSpace } from '../api/generated'
import { useApiClient, variantRulesQuery } from '../api/queries'
import { Field } from '../components/Field'
import { errorAt, overridePath, type DraftOverride, type DraftVariant, type FieldErrors } from './draft'
import type { EditDraft } from './ExperimentForm'
import { describeParameter, gridValues, initialOverride, isBooleanParameter, isChoiceParameter, isListParameter, isNumericParameter, suggestedLists, withBundleBaselines } from './parameterSpace'

interface Props {
  readonly index: number
  readonly variant: DraftVariant
  /** The parameter space overrides are chosen from. */
  readonly space: ParameterSpace
  readonly edit: EditDraft
  readonly errors: FieldErrors
  /** The effective rules digest of this variant, or undefined while the service is working it out. */
  readonly rulesDigest: string | undefined
}

/**
 * The parameters a variant changes from its baseline. Each row names a parameter of the space and a value: a number is
 * typed with the values on its step grid offered, a list is typed as JSON with its allowed lists offered, and a switch
 * or a choice is picked from its values. The service says on the row why a value is refused.
 */
export function VariantOverrides(props: Props) {
  const { index, variant, space } = props
  const client = useApiClient()
  const digest = variant.bundle?.rulesArtifact.digest
  const baseline = useQuery(variantRulesQuery(client, {
    rulesArtifact: { digest: digest ?? '' },
    parameterSpaceVersion: space.version,
    overrides: {},
  }, digest !== undefined))
  if (!baseline.data) {
    return (
      <>
        {baseline.isError ? (
          <div>
            <p className="field-error">Could not load the bundle rules for variant {index + 1}.</p>
            <button type="button" onClick={() => void baseline.refetch()}>Retry loading bundle rules</button>
          </div>
        ) : <p className="hint">Loading bundle rules for variant {index + 1}…</p>}
        {variant.overrides.length > 0 && <OverrideFields {...props} baselineLoaded={false} />}
      </>
    )
  }
  return <OverrideFields {...props} space={withBundleBaselines(space, baseline.data.rules.properties)} baselineLoaded />
}

function OverrideFields({ index, variant, space, edit, errors, rulesDigest, baselineLoaded }: Props & { readonly baselineLoaded: boolean }) {
  const used = new Set(variant.overrides.map((override) => override.key))
  const unused = space.parameters.filter((parameter) => !used.has(parameter.key))
  const groupError = errorAt(errors, `variants[${index}].overrides`) ?? errorAt(errors, `variants[${index}].parameterSpaceVersion`)

  function add() {
    const parameter = unused[0]
    if (parameter) {
      edit((d) => {
        const target = d.variants[index]!
        target.parameterSpaceVersion = space.version
        target.overrides.push(initialOverride(parameter))
      })
    }
  }

  return (
    <fieldset className="overrides">
      <legend>Overrides of variant {index + 1}</legend>
      {variant.overrides.length === 0 ? (
        <p className="hint">No overrides: this variant runs the baseline rules of its bundle.</p>
      ) : (
        variant.overrides.map((override, row) => (
          <OverrideRow
            key={override.key}
            index={index}
            row={row}
            override={override}
            space={space}
            baselineLoaded={baselineLoaded}
            unused={unused.map((parameter) => parameter.key)}
            edit={edit}
            error={errorAt(errors, overridePath(index, override.key))}
          />
        ))
      )}
      {groupError && <p className="field-error">{groupError}</p>}
      {baselineLoaded && (
        <button type="button" onClick={add} disabled={unused.length === 0}>
          Add override
        </button>
      )}
      <dl className="facts">
        <div>
          <dt>Rules digest of variant {index + 1}</dt>
          <dd>{rulesDigest ? <code>{rulesDigest}</code> : 'Checking the rules…'}</dd>
        </div>
      </dl>
    </fieldset>
  )
}

interface RowProps {
  readonly index: number
  readonly row: number
  readonly override: DraftOverride
  readonly space: ParameterSpace
  readonly unused: readonly string[]
  readonly baselineLoaded: boolean
  readonly edit: EditDraft
  readonly error: string | undefined
}

function OverrideRow({ index, row, override, space, unused, baselineLoaded, edit, error }: RowProps) {
  const listId = useId()
  const parameter = space.parameters.find((candidate) => candidate.key === override.key)
  const choices = [override.key, ...unused].sort()
  return (
    <div className="override-row">
      <Field label={`Parameter ${row + 1}`}>
        {(props) => (
          <select
            {...props}
            value={override.key}
            disabled={!baselineLoaded}
            onChange={(event) => {
              const chosen = space.parameters.find((candidate) => candidate.key === event.target.value)
              if (chosen) {
                edit((d) => {
                  d.variants[index]!.overrides[row] = initialOverride(chosen)
                })
              }
            }}
          >
            {choices.map((key) => (
              <option key={key} value={key}>
                {key}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label={`Value of parameter ${row + 1}`} error={error} hint={baselineLoaded && parameter ? describeParameter(parameter) : undefined}>
        {(props) => {
          const setValue = (value: string | boolean) => edit((d) => void (d.variants[index]!.overrides[row]!.value = value))
          if (parameter !== undefined && isBooleanParameter(parameter)) {
            return (
              <select {...props} value={String(override.value)} onChange={(event) => setValue(event.target.value === 'true')}>
                <option value="false">false</option>
                <option value="true">true</option>
              </select>
            )
          }
          if (parameter !== undefined && isChoiceParameter(parameter)) {
            return (
              <select {...props} value={String(override.value)} onChange={(event) => setValue(event.target.value)}>
                {parameter.values.map((value) => (
                  <option key={value} value={value}>
                    {value}
                  </option>
                ))}
              </select>
            )
          }
          const suggestions = parameter === undefined ? [] : isListParameter(parameter) ? suggestedLists(parameter) : isNumericParameter(parameter) ? gridValues(parameter) : []
          return (
            <>
              <input
                {...props}
                type="text"
                inputMode={parameter !== undefined && isListParameter(parameter) ? 'text' : 'decimal'}
                autoComplete="off"
                spellCheck={false}
                list={listId}
                value={String(override.value)}
                onChange={(event) => setValue(event.target.value)}
              />
              <datalist id={listId}>
                {suggestions.map((value) => (
                  <option key={value} value={value} />
                ))}
              </datalist>
            </>
          )
        }}
      </Field>
      <button
        type="button"
        onClick={() =>
          edit((d) => {
            const target = d.variants[index]!
            target.overrides.splice(row, 1)
            if (target.overrides.length === 0) {
              target.parameterSpaceVersion = null
            }
          })
        }
      >
        Remove override {row + 1} of variant {index + 1}
      </button>
    </div>
  )
}
