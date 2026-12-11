import { useState } from 'react'
import type { Routing } from '../api/settings'
import { settings } from '../api/settings'
import { Result, useResource } from '../layout/Resource'

const fields = {
  freshnessMs: 'Срок свежести, мс',
  minProbePauseMs: 'Мин. пауза между пробами, мс',
  probeBytes: 'Размер пробы, байт',
  probeBudgetBytes: 'Бюджет проб, байт',
  budgetWindowMs: 'Окно бюджета, мс',
} as const
function Form({ initial, saved }: { initial: Routing; saved: () => void }) {
  const [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  return (
    <form
      className="settings-card settings-form"
      onSubmit={async (event) => {
        event.preventDefault()
        const data = new FormData(event.currentTarget)
        setBusy(true)
        setResult('')
        try {
          const value = { ...initial, fallbackRegion: String(data.get('fallbackRegion')).trim() }
          for (const name of Object.keys(fields) as (keyof typeof fields)[])
            value[name] = Number(data.get(name))
          await settings.updateRouting(value)
          saved()
        } catch (e) {
          setResult(e instanceof Error ? e.message : 'Запрос не выполнен.')
        } finally {
          setBusy(false)
        }
      }}
    >
      <div className="settings-heading">
        <h2>Маршрутизация SDK</h2>
        <small>Версия {initial.version}</small>
      </div>
      <div className="field-grid">
        <label>
          Запасной регион
          <input name="fallbackRegion" required defaultValue={initial.fallbackRegion} />
        </label>
        {Object.entries(fields).map(([key, name]) => (
          <label key={key}>
            {name}
            <input
              type="number"
              min="1"
              step="1"
              name={key}
              required
              defaultValue={initial[key as keyof typeof fields]}
            />
          </label>
        ))}
      </div>
      <button className="primary" disabled={busy}>
        Сохранить настройки маршрутизации
      </button>
      {result && <p role="alert">{result}</p>}
    </form>
  )
}
export function RouteSettings() {
  const data = useResource(settings.routing)
  return (
    <Result resource={data}>
      {(value) => <Form key={value.version} initial={value} saved={data.retry} />}
    </Result>
  )
}
