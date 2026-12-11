import { useCallback, useState } from 'react'
import { Icon } from '../layout/Icon'
import { EmptyList, StatusBadge } from '../layout/WorkspaceList'
import { api } from '../api/control'
import { ObjectActions } from '../admin/ObjectActions'
import { Evaluate } from '../admin/Policies'
import type { ConsoleAccess, Placement, StorageClass } from '../api/control'
import { route } from '../layout/Navigation'
import { bytes, date, label, pending, Result, useResource } from '../layout/Resource'

type Card = {
  access: ConsoleAccess
  bucket: string
  name: string
  objectKey: string
  tab: string
  prefix: string
  cursor: string
}
const tabNames = { file: 'Файл', placement: 'Размещение', jobs: 'Расчёты и операции' }
const activePlacement = (data: Placement) =>
  data.jobs.some((job) => pending(job.status)) ||
  (data.replicas.length < data.minReplicas && !data.jobs.some((job) => job.status === 'FAILED'))
function FileTab({ access, bucket, objectKey }: Pick<Card, 'access' | 'bucket' | 'objectKey'>) {
  const load = useCallback(
    (signal: AbortSignal) => api.metadata(bucket, objectKey, signal),
    [bucket, objectKey],
  )
  const metadata = useResource(load)
  return (
    <Result resource={metadata}>
      {(file) => (
        <>
          <h2>Сведения о файле</h2>
          <dl className="facts">
            <dt>Редакция</dt>
            <dd><code>{file.revisionId}</code></dd>
            <dt>Исходный размер</dt>
            <dd>{bytes(file.sourceSize)}</dd>
            <dt>Тип</dt>
            <dd>{file.contentType}</dd>
            <dt>Опубликовано</dt>
            <dd>{date(file.publishedAt)}</dd>
            <dt>Контрольная сумма</dt>
            <dd>
              <code>{file.checksum}</code>
            </dd>
          </dl>
          <ObjectActions
            canShare={access.bucket.shareObjects}
            bucket={bucket}
            objectKey={objectKey}
            file={file}
          />
        </>
      )}
    </Result>
  )
}
function Assign({
  data,
  classes,
  bucket,
  objectKey,
  saved,
}: {
  data: Placement
  classes: StorageClass[]
  bucket: string
  objectKey: string
  saved: () => void
}) {
  const [selected, setSelected] = useState(data.classId)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  return (
    <form
      className="toolbar"
      onSubmit={async (event) => {
        event.preventDefault()
        setBusy(true)
        setError('')
        try {
          await api.assign(bucket, objectKey, data.revisionId, selected)
          saved()
        } catch (e) {
          setError(e instanceof Error ? e.message : 'Не удалось назначить класс.')
        } finally {
          setBusy(false)
        }
      }}
    >
      <label htmlFor="storage-class">Класс хранения</label>
      <div className="actions">
        <select id="storage-class" value={selected} onChange={(e) => setSelected(e.target.value)}>
          {classes.map((c) => (
            <option key={c.id} value={c.id}>
              {c.name}
            </option>
          ))}
        </select>
        <button disabled={busy || selected === data.classId} type="submit">
          {busy ? 'Сохранение…' : 'Назначить'}
        </button>
      </div>
      {error && <p role="alert">{error}</p>}
    </form>
  )
}
function PolicyTab({
  access,
  bucket,
  objectKey,
  jobs,
}: Pick<Card, 'access' | 'bucket' | 'objectKey'> & { jobs: boolean }) {
  const load = useCallback(
    (signal: AbortSignal) => api.placement(bucket, objectKey, signal),
    [bucket, objectKey],
  )
  const placement = useResource(load, activePlacement)
  const classes = useResource(api.classes)
  return (
    <Result resource={placement}>
      {(data) => (
        <>
          {jobs && access.managePolicies && (
            <details>
              <summary>Ручной пересчёт</summary>
              <Evaluate revisionId={data.revisionId} />
            </details>
          )}
          <p className="revision">
            Редакция <code>{data.revisionId}</code>
          </p>
          {jobs ? (
            data.jobs.length ? (
              <div className="rows">
                {data.jobs.map((job) => (
                  <div className="row" key={job.jobId}>
                    <div>
                      <strong>{label(job.reason)}</strong>
                      <p>
                        <StatusBadge value={job.status} /> · Настройки v{job.configVersion}
                      </p>
                      {job.demandSource && <small>Начальная оценка спроса · {label(job.demandSource)}</small>}
                    </div>
                    {job.operationId && <a href={route('operations', { id: job.operationId })}>Операция →</a>}
                  </div>
                ))}
              </div>
            ) : (
              <EmptyList kind="activity" title="Для этой редакции пока нет расчётов." />
            )
          ) : (
            <>
              <Result resource={classes}>
                {(all) =>
                  data.canAssign ? (
                    <Assign
                      key={data.classId}
                      data={data}
                      classes={all.items}
                      bucket={bucket}
                      objectKey={objectKey}
                      saved={placement.retry}
                    />
                  ) : (
                    <p>
                      Класс хранения · {all.items.find((c) => c.id === data.classId)?.name ?? data.classId}
                    </p>
                  )
                }
              </Result>
              <h2 aria-live="polite">
                Готовые копии · {data.replicas.length} из {data.minReplicas}
              </h2>
              <div className="rows">
                {data.replicas.map((replica) => (
                  <div className="row" key={replica.regionId}>
                    <strong className="object-entry"><Icon name="server" size={17} />Регион {replica.regionId}</strong>
                    <span>{replica.profile}</span>
                  </div>
                ))}
              </div>
              {data.targetRegions.length > 0 && <p>Целевые регионы: {data.targetRegions.join(', ')}</p>}
            </>
          )}
        </>
      )}
    </Result>
  )
}
export function ObjectCard(props: Card) {
  const { bucket, name, objectKey, prefix, cursor, tab } = props
  const visible = Object.entries(tabNames).filter(([id]) =>
    id === 'file' ? props.access.bucket.readObjects : props.access.bucket.viewPlacement,
  )
  const selected = visible.some(([id]) => id === tab) ? tab : visible[0]?.[0]
  return (
    <>
      <a className="crumb" href={route('buckets', { bucket, name, prefix, cursor })}>
        <Icon name="arrowLeft" size={15} /> {name || bucket}
      </a>
      <header className="catalog-title"><div><h1>{objectKey}</h1></div></header>
      <nav aria-label="Вкладки объекта" className="tabs">
        {visible.map(([id, label]) => (
          <a
            key={id}
            aria-current={id === selected ? 'page' : undefined}
            href={route('buckets', { bucket, name, key: objectKey, prefix, cursor, tab: id })}
          >
            <Icon name={id === 'file' ? 'file' : id === 'placement' ? 'globe' : 'activity'} size={16} />{label}
          </a>
        ))}
      </nav>
      {!selected ? (
        <p role="alert">Для этого действия недостаточно прав.</p>
      ) : selected === 'file' ? (
        <FileTab {...props} />
      ) : (
        <PolicyTab {...props} jobs={selected === 'jobs'} />
      )}
    </>
  )
}
