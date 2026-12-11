import { Icon } from '../layout/Icon'
import './settings.css'
import type { EvaluationRequest } from '../api/settings'
import { route } from '../layout/Navigation'
import { useCallback, useState } from 'react'
import { settings } from '../api/settings'
import type { ClassSpec, Model, Scheduler } from '../api/settings'
import { label, Result, status, useResource } from '../layout/Resource'

const explain = (e: unknown) => (e instanceof Error ? e.message : 'Запрос не выполнен.')
const names: Record<string, string> = {
  windowSeconds: 'Окно наблюдения, с',
  smoothingFactor: 'Коэффициент сглаживания',
  absoluteRatePerHour: 'Изменение чтений в час',
  relativeRate: 'Относительное изменение частоты',
  shareDelta: 'Изменение доли региона',
  minimumReads: 'Мин. число чтений',
  consecutiveWindows: 'Последовательных окон',
  idleSeconds: 'Время простоя, с',
  minimumPauseSeconds: 'Минимальная пауза, с',
  reviewSeconds: 'Период проверки, с',
  batchSize: 'Размер пакета',
  maxConcurrent: 'Параллельных вычислений',
  latencyWeight: 'Вес задержки',
  storageWeight: 'Вес хранения',
  networkWeight: 'Вес сети',
  syncWeight: 'Вес синхронизации',
  cpuWeight: 'Вес CPU',
  migrationWeight: 'Вес переноса',
  availabilityWeight: 'Вес доступности',
  budgetWeight: 'Вес бюджета',
  riskCoefficient: 'Коэффициент риска',
  addReplicaThreshold: 'Порог создания копии',
  deleteReplicaThreshold: 'Порог удаления копии',
  compressionChangeThreshold: 'Порог смены сжатия',
  minimumCompressionRatio: 'Минимальная степень сжатия',
  latencyBeta: 'β задержки',
  storageBeta: 'β хранения',
  networkBeta: 'β сети',
  syncBeta: 'β синхронизации',
  cpuBeta: 'β CPU',
  migrationBeta: 'β переноса',
  robustLatencyEnabled: 'Учитывать разброс задержки',
  useAvailabilityPenalty: 'Штраф доступности',
  useBudgetPenalty: 'Штраф бюджета',
  budgetLimit: 'Лимит бюджета',
  hotK: 'Коэффициент горячего спроса',
  hotThreshold: 'Порог горячего спроса',
  minHistoryObjectHours: 'Минимум объект-часов истории',
  latencySlaMs: 'Целевая задержка, мс',
  availabilityRequirement: 'Требуемая доступность',
}
function Fields({
  values,
  change,
}: {
  values: Record<string, unknown>
  change: (key: string, value: number | boolean) => void
}) {
  return (
    <div className="field-grid">
      {Object.entries(values).map(([k, v]) =>
        typeof v === 'boolean' ? (
          <label className="settings-switch check" key={k}>
            <input type="checkbox" checked={v} onChange={(e) => change(k, e.target.checked)} />
            {names[k] ?? k}
          </label>
        ) : typeof v === 'number' ? (
          <label key={k}>
            {names[k] ?? k}
            <input
              type="number"
              step="any"
              required
              defaultValue={v}
              onChange={(e) => {
                if (e.target.value !== '') change(k, e.target.valueAsNumber)
              }}
            />
          </label>
        ) : null,
      )}
    </div>
  )
}
function SchedulerForm({
  version,
  initial,
  saved,
}: {
  version: number
  initial: Scheduler
  saved: () => void
}) {
  const [value, setValue] = useState(initial),
    [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  return (
    <form
      className="settings-card settings-form"
      onSubmit={async (e) => {
        e.preventDefault()
        setBusy(true)
        setResult('')
        try {
          await settings.saveScheduler(version, value)
          saved()
        } catch (error) {
          setResult(explain(error))
        } finally {
          setBusy(false)
        }
      }}
    >
      <div className="settings-heading">
        <h2>Повторный расчёт</h2>
        <small>Версия {version}</small>
      </div>
      <p>Публикация, потеря копии и нарушение ограничений требуют проверки при любых настройках.</p>
      <fieldset>
        <legend>Дополнительные события</legend>
        {['INTENSITY', 'GEOGRAPHY', 'IDLE', 'PERIODIC', 'ENVIRONMENT'].map((cause) => (
          <label key={cause} className="settings-switch check">
            <input
              type="checkbox"
              checked={value.enabled.includes(cause)}
              onChange={(e) =>
                setValue({
                  ...value,
                  enabled: e.target.checked
                    ? [...value.enabled, cause]
                    : value.enabled.filter((s) => s !== cause),
                })
              }
            />
            {label(cause)}
          </label>
        ))}
      </fieldset>
      <fieldset>
        <legend>Параметры расчёта</legend>
        <Fields values={value} change={(k, v) => setValue({ ...value, [k]: Number(v) })} />
      </fieldset>
      <button className="primary" disabled={busy} type="submit">
        Сохранить настройки расчёта
      </button>
      {result && <p role="alert">{result}</p>}
    </form>
  )
}
function ModelForm({ version, initial, saved }: { version: number; initial: Model; saved: () => void }) {
  const [value, setValue] = useState(initial),
    [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  return (
    <form
      className="settings-card settings-form"
      onSubmit={async (e) => {
        e.preventDefault()
        setBusy(true)
        setResult('')
        try {
          await settings.saveModel(version, value)
          saved()
        } catch (error) {
          setResult(explain(error))
        } finally {
          setBusy(false)
        }
      }}
    >
      <div className="settings-heading">
        <h2>Математическая модель</h2>
        <small>Версия {version}</small>
      </div>
      <Fields values={value} change={(k, v) => setValue({ ...value, [k]: Number(v) })} />
      <details className="settings-disclosure">
        <summary>Веса, пороги и коэффициенты модели</summary>
        <Fields
          values={value.parameters}
          change={(k, v) => setValue({ ...value, parameters: { ...value.parameters, [k]: v } })}
        />
      </details>
      <button className="primary" disabled={busy} type="submit">
        Сохранить параметры модели
      </button>
      {result && <p role="alert">{result}</p>}
    </form>
  )
}
function ClassForm({ initial, saved }: { initial?: ClassSpec; saved: () => void }) {
  const [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  return (
    <form
      className="settings-card settings-form"
      onSubmit={async (e) => {
        e.preventDefault()
        setBusy(true)
        setResult('')
        const data = new FormData(e.currentTarget)
        try {
          const demand: unknown = JSON.parse(String(data.get('demand')) || '{}')
          if (
            !demand ||
            Array.isArray(demand) ||
            typeof demand !== 'object' ||
            Object.values(demand).some((v) => typeof v !== 'number' || v < 0)
          )
            throw new Error('Укажите неотрицательное число чтений для каждого региона.')
          await settings.saveClass({
            id: initial?.id,
            expectedVersion: initial?.version,
            name: String(data.get('name')).trim(),
            minReplicas: Number(data.get('min')),
            maxReplicas: Number(data.get('max')),
            allowedRegions: String(data.get('regions'))
              .split(',')
              .map((x) => x.trim())
              .filter(Boolean),
            demandProfile: demand as Record<string, number>,
          })
          saved()
        } catch (error) {
          setResult(explain(error))
        } finally {
          setBusy(false)
        }
      }}
    >
      <div className="settings-heading">
        <h2>{initial ? 'Редактирование класса' : 'Новый класс хранения'}</h2>
        {initial && <small>Версия {initial.version}</small>}
      </div>
      <div className="field-grid">
        <label>
          Название
          <input name="name" defaultValue={initial?.name} required maxLength={100} />
        </label>
        <label>
          Минимум копий
          <input name="min" type="number" min="1" defaultValue={initial?.minReplicas ?? 1} required />
        </label>
        <label>
          Максимум копий
          <input name="max" type="number" min="1" defaultValue={initial?.maxReplicas ?? 1} required />
        </label>
        <label>
          Разрешённые регионы через запятую
          <input
            name="regions"
            aria-describedby="region-guidance"
            defaultValue={initial?.allowedRegions.join(', ')}
            placeholder="A, B, C"
          />
          <small id="region-guidance">Оставьте поле пустым, чтобы разрешить все регионы.</small>
        </label>
        <label>
          Начальный спрос, чтений в час по регионам
          <input
            name="demand"
            defaultValue={JSON.stringify(initial?.demandProfile ?? {})}
            placeholder={'{"A":10,"B":3}'}
          />
        </label>
      </div>
      <div className="actions">
        <button className="primary" disabled={busy} type="submit">
          {initial ? 'Сохранить класс' : 'Создать класс'}
        </button>
        {initial && (
          <button
            disabled={busy}
            type="button"
            className="settings-destructive"
            onClick={async () => {
              if (!confirm('Архивировать этот неиспользуемый класс?')) return
              setBusy(true)
              try {
                await settings.archiveClass(initial.id, initial.version)
                saved()
              } catch (error) {
                setResult(explain(error))
              } finally {
                setBusy(false)
              }
            }}
          >
            Архивировать
          </button>
        )}
      </div>
      {result && <p role="alert">{result}</p>}
    </form>
  )
}
const awaitingJobs = (page: EvaluationRequest) =>
  page.status === 'PENDING' || page.items.some((item) => !item.jobId && item.status === 'PENDING')

function EvaluationResults({ id }: { id: string }) {
  const [after, setAfter] = useState('')
  const load = useCallback((signal: AbortSignal) => settings.scan(id, after, signal), [id, after])
  const results = useResource(load, awaitingJobs)
  return (
    <section aria-label="Результаты пересчёта">
      <Result resource={results}>
        {(page) => (
          <>
            <p role="status">
              {status(page.status)} · {id}
            </p>
            {page.items.length === 0 && page.status === 'SCANNED' && <p>В выборке нет текущих редакций.</p>}
            {page.items.map((item) => (
              <div key={item.revisionId} className="row">
                <span>
                  Редакция <code>{item.revisionId}</code> · {status(item.status)}
                </span>
                {item.jobId && <a href={route('operations', { id: item.jobId })}>Открыть расчёт</a>}
              </div>
            ))}
            <div className="actions">
              {after && (
                <button type="button" onClick={() => setAfter('')}>
                  К началу
                </button>
              )}
              {page.nextAfter && (
                <button type="button" onClick={() => setAfter(page.nextAfter!)}>
                  Следующая страница
                </button>
              )}
            </div>
          </>
        )}
      </Result>
    </section>
  )
}

export function Evaluate({ revisionId }: { revisionId?: string }) {
  const [scope, setScope] = useState<'revisionId' | 'classId'>('revisionId'),
    [id, setId] = useState(revisionId ?? ''),
    [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  const [request, setRequest] = useState(() => crypto.randomUUID())
  const [accepted, setAccepted] = useState('')
  return (
    <form
      className="settings-card settings-form"
      onSubmit={async (e) => {
        e.preventDefault()
        setBusy(true)
        try {
          const evaluation = await settings.evaluate(
            request,
            scope === 'revisionId' ? { revisionId: id } : { classId: id },
          )
          setResult('')
          setAccepted(evaluation.requestId)
          setRequest(crypto.randomUUID())
        } catch (error) {
          setResult(explain(error))
        } finally {
          setBusy(false)
        }
      }}
    >
      <h2>Ручной пересчёт</h2>
      {!revisionId && (
        <label>
          Область
          <select
            value={scope}
            onChange={(e) => {
              setScope(e.target.value as typeof scope)
              setRequest(crypto.randomUUID())
            }}
          >
            <option value="revisionId">Редакция</option>
            <option value="classId">Класс</option>
          </select>
        </label>
      )}
      <label>
        Идентификатор
        <input
          required
          value={id}
          readOnly={!!revisionId}
          onChange={(e) => {
            setId(e.target.value)
            setRequest(crypto.randomUUID())
          }}
        />
      </label>
      <button className="primary" type="submit" disabled={busy}>
        Запустить расчёт
      </button>
      {result && <p role="status">{result}</p>}
      {accepted && <EvaluationResults key={accepted} id={accepted} />}
    </form>
  )
}
export function Policies() {
  const [tab, setTab] = useState('classes'),
    [selected, setSelected] = useState<string | null>(null)
  return (
    <>
      <h1>Политики хранения</h1>
      <div className="tabs" role="group" aria-label="Разделы политик">
        {[
          ['classes', 'Классы объектов'],
          ['scheduler', 'Настройки расчёта'],
          ['model', 'Модель'],
          ['manual', 'Ручной пересчёт'],
        ].map(([id, title]) => (
          <button key={id} aria-pressed={tab === id} onClick={() => setTab(id)}>
            {title}
          </button>
        ))}
      </div>
      {tab === 'classes' && <ClassList selected={selected} select={setSelected} />}{' '}
      {tab === 'scheduler' && <SchedulerSettings />} {tab === 'model' && <ModelSettings />}{' '}
      {tab === 'manual' && <Evaluate />}
    </>
  )
}
function ClassList({
  selected,
  select,
}: {
  selected: string | null
  select: (value: string | null) => void
}) {
  const resource = useResource(settings.classes)
  return (
    <Result resource={resource}>
      {({ items }) => (
        <section className="settings-stack">
          <div className="settings-heading">
            <h2>Классы хранения</h2>
            <button
              className="primary"
              type="button"
              aria-expanded={selected === ''}
              onClick={() => select(selected === '' ? null : '')}
            >
              <Icon name="plus" /> Новый класс
            </button>
          </div>
          {selected === '' && (
            <ClassForm
              saved={() => {
                select(null)
                resource.retry()
              }}
            />
          )}
          {items.length ? (
            <div className="settings-list">
              {items.map((item) => (
                <div className="settings-item" key={item.id}>
                  <button
                    type="button"
                    className="settings-item-toggle"
                    aria-expanded={selected === item.id}
                    onClick={() => select(selected === item.id ? null : item.id)}
                  >
                    <span className="settings-symbol">
                      <Icon name="layers" />
                    </span>
                    <span className="settings-item-name">
                      <strong>{item.name}</strong>
                      <small>
                        {item.allowedRegions.length
                          ? 'Регионы ' + item.allowedRegions.join(', ')
                          : 'Все регионы'}
                      </small>
                    </span>
                    <span className="settings-value">
                      Копии ·{' '}
                      {item.minReplicas === item.maxReplicas
                        ? item.minReplicas
                        : item.minReplicas + '–' + item.maxReplicas}
                    </span>
                    <Icon name="chevronRight" />
                  </button>
                  {selected === item.id && (
                    <ClassForm
                      initial={item}
                      saved={() => {
                        select(null)
                        resource.retry()
                      }}
                    />
                  )}
                </div>
              ))}
            </div>
          ) : (
            <p className="settings-empty">Классы хранения ещё не созданы.</p>
          )}
        </section>
      )}
    </Result>
  )
}
function SchedulerSettings() {
  const r = useResource(settings.scheduler)
  return (
    <Result resource={r}>
      {(v) => <SchedulerForm key={v.version} version={v.version} initial={v.settings} saved={r.retry} />}
    </Result>
  )
}
function ModelSettings() {
  const r = useResource(settings.model)
  return (
    <Result resource={r}>
      {(v) => <ModelForm key={v.version} version={v.version} initial={v.settings} saved={r.retry} />}
    </Result>
  )
}
