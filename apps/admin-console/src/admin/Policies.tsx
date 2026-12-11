import { localizeMessage, useI18n } from '../i18n'
import { Icon } from '../layout/Icon'
import './settings.css'
import type { EvaluationRequest } from '../api/settings'
import { route } from '../layout/Navigation'
import { useCallback, useState } from 'react'
import { settings } from '../api/settings'
import type { ClassSpec, Model, Scheduler } from '../api/settings'
import { label, Result, status, useResource } from '../layout/Resource'

const explain = (e: unknown) => (e instanceof Error ? e.message : 'Запрос не выполнен.')
const names = {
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
} as const
function Fields({
  values,
  change,
}: {
  values: Record<string, unknown>
  change: (key: string, value: number | boolean) => void
}) {
  const { t } = useI18n()
  const fieldName = (key: string) =>
    Object.hasOwn(names, key) ? t(names[key as keyof typeof names]) : key
  return (
    <div className="field-grid">
      {Object.entries(values).map(([k, v]) =>
        typeof v === 'boolean' ? (
          <label className="settings-switch check" key={k}>
            <input type="checkbox" checked={v} onChange={(e) => change(k, e.target.checked)} />
            {fieldName(k)}
          </label>
        ) : typeof v === 'number' ? (
          <label key={k}>
            {fieldName(k)}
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
  const { t, locale } = useI18n()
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
        <h2>{t('Повторный расчёт')}</h2>
        <small>{t('Версия {version}', { version })}</small>
      </div>
      <p>{t('Публикация, потеря копии и нарушение ограничений требуют проверки при любых настройках.')}</p>
      <fieldset>
        <legend>{t('Дополнительные события')}</legend>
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
            {label(cause, locale)}
          </label>
        ))}
      </fieldset>
      <fieldset>
        <legend>{t('Параметры расчёта')}</legend>
        <Fields values={value} change={(k, v) => setValue({ ...value, [k]: Number(v) })} />
      </fieldset>
      <button className="primary" disabled={busy} type="submit">
        {t('Сохранить настройки расчёта')}
      </button>
      {result && <p role="alert">{localizeMessage(result, locale)}</p>}
    </form>
  )
}
function ModelForm({ version, initial, saved }: { version: number; initial: Model; saved: () => void }) {
  const { t, locale } = useI18n()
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
        <h2>{t('Математическая модель')}</h2>
        <small>{t('Версия {version}', { version })}</small>
      </div>
      <Fields values={value} change={(k, v) => setValue({ ...value, [k]: Number(v) })} />
      <details className="settings-disclosure">
        <summary>{t('Веса, пороги и коэффициенты модели')}</summary>
        <Fields
          values={value.parameters}
          change={(k, v) => setValue({ ...value, parameters: { ...value.parameters, [k]: v } })}
        />
      </details>
      <button className="primary" disabled={busy} type="submit">
        {t('Сохранить параметры модели')}
      </button>
      {result && <p role="alert">{localizeMessage(result, locale)}</p>}
    </form>
  )
}
function ClassForm({ initial, saved }: { initial?: ClassSpec; saved: () => void }) {
  const { t, locale } = useI18n()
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
          let demand: unknown
          try {
            demand = JSON.parse(String(data.get('demand')) || '{}')
          } catch {
            throw new Error('Укажите начальный спрос в формате JSON.')
          }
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
        <h2>{t(initial ? 'Редактирование класса' : 'Новый класс хранения')}</h2>
        {initial && <small>{t('Версия {version}', { version: initial.version })}</small>}
      </div>
      <div className="field-grid">
        <label>
          {t('Название')}
          <input name="name" defaultValue={initial?.name} required maxLength={100} />
        </label>
        <label>
          {t('Минимум копий')}
          <input name="min" type="number" min="1" defaultValue={initial?.minReplicas ?? 1} required />
        </label>
        <label>
          {t('Максимум копий')}
          <input name="max" type="number" min="1" defaultValue={initial?.maxReplicas ?? 1} required />
        </label>
        <label>
          {t('Разрешённые регионы через запятую')}
          <input
            name="regions"
            aria-describedby="region-guidance"
            defaultValue={initial?.allowedRegions.join(', ')}
            placeholder="A, B, C"
          />
          <small id="region-guidance">{t('Оставьте поле пустым, чтобы разрешить все регионы.')}</small>
        </label>
        <label>
          {t('Начальный спрос, чтений в час по регионам')}
          <input
            name="demand"
            defaultValue={JSON.stringify(initial?.demandProfile ?? {})}
            placeholder={'{"A":10,"B":3}'}
          />
        </label>
      </div>
      <div className="actions">
        <button className="primary" disabled={busy} type="submit">
          {t(initial ? 'Сохранить класс' : 'Создать класс')}
        </button>
        {initial && (
          <button
            disabled={busy}
            type="button"
            className="settings-destructive"
            onClick={async () => {
              if (!confirm(t('Архивировать этот неиспользуемый класс?'))) return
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
            {t('Архивировать')}
          </button>
        )}
      </div>
      {result && <p role="alert">{localizeMessage(result, locale)}</p>}
    </form>
  )
}
const awaitingJobs = (page: EvaluationRequest) =>
  page.status === 'PENDING' || page.items.some((item) => !item.jobId && item.status === 'PENDING')

function EvaluationResults({ id }: { id: string }) {
  const { t, locale } = useI18n()
  const [after, setAfter] = useState('')
  const load = useCallback((signal: AbortSignal) => settings.scan(id, after, signal), [id, after])
  const results = useResource(load, awaitingJobs)
  return (
    <section aria-label={t('Результаты пересчёта')}>
      <Result resource={results}>
        {(page) => (
          <>
            <p role="status">
              {status(page.status, locale)} · {id}
            </p>
            {page.items.length === 0 && page.status === 'SCANNED' && (
              <p>{t('В выборке нет текущих редакций.')}</p>
            )}
            {page.items.map((item) => (
              <div key={item.revisionId} className="row">
                <span>
                  {t('Редакция')} <code>{item.revisionId}</code> · {status(item.status, locale)}
                </span>
                {item.jobId && <a href={route('operations', { id: item.jobId })}>{t('Открыть расчёт')}</a>}
              </div>
            ))}
            <div className="actions">
              {after && (
                <button type="button" onClick={() => setAfter('')}>
                  {t('К началу')}
                </button>
              )}
              {page.nextAfter && (
                <button type="button" onClick={() => setAfter(page.nextAfter!)}>
                  {t('Следующая страница')}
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
  const { t, locale } = useI18n()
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
      <h2>{t('Ручной пересчёт')}</h2>
      {!revisionId && (
        <label>
          {t('Область')}
          <select
            value={scope}
            onChange={(e) => {
              setScope(e.target.value as typeof scope)
              setRequest(crypto.randomUUID())
            }}
          >
            <option value="revisionId">{t('Редакция')}</option>
            <option value="classId">{t('Класс')}</option>
          </select>
        </label>
      )}
      <label>
        {t('Идентификатор')}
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
        {t('Запустить расчёт')}
      </button>
      {result && <p role="status">{localizeMessage(result, locale)}</p>}
      {accepted && <EvaluationResults key={accepted} id={accepted} />}
    </form>
  )
}
export function Policies() {
  const { t } = useI18n()
  const [tab, setTab] = useState('classes'),
    [selected, setSelected] = useState<string | null>(null)
  return (
    <>
      <h1>{t('Политики хранения')}</h1>
      <div className="tabs" role="group" aria-label={t('Разделы политик')}>
        {([
          ['classes', 'Классы объектов'],
          ['scheduler', 'Настройки расчёта'],
          ['model', 'Модель'],
          ['manual', 'Ручной пересчёт'],
        ] as const).map(([id, title]) => (
          <button key={id} aria-pressed={tab === id} onClick={() => setTab(id)}>
            {t(title)}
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
  const { t } = useI18n()
  const resource = useResource(settings.classes)
  return (
    <Result resource={resource}>
      {({ items }) => (
        <section className="settings-stack">
          <div className="settings-heading">
            <h2>{t('Классы хранения')}</h2>
            <button
              className="primary"
              type="button"
              aria-expanded={selected === ''}
              onClick={() => select(selected === '' ? null : '')}
            >
              <Icon name="plus" /> {t('Новый класс')}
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
                          ? t('Регионы {regions}', { regions: item.allowedRegions.join(', ') })
                          : t('Все регионы')}
                      </small>
                    </span>
                    <span className="settings-value">
                      {t('Копии · {count}', {
                        count: item.minReplicas === item.maxReplicas
                          ? item.minReplicas
                          : item.minReplicas + '–' + item.maxReplicas,
                      })}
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
            <p className="settings-empty">{t('Классы хранения ещё не созданы.')}</p>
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
