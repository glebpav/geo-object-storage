import { useCallback, useRef, useState } from 'react'
import { localizeMessage, type MessageKey, useI18n } from '../i18n'
import { Icon } from '../layout/Icon'
import { EmptyList } from '../layout/WorkspaceList'
import { request } from '../api/control'
import { administration } from '../api/administration'
import { route } from '../layout/Navigation'
import { Result, useResource } from '../layout/Resource'

const roles: Record<string, MessageKey> = {
  BUCKET_ADMIN: 'Администратор бакета',
  EDITOR: 'Редактор',
  READER: 'Читатель',
  LIST: 'Просмотр списка',
  SHARE: 'Выдача ссылок',
  DELETE: 'Удаление объектов',
  PLAN_VIEWER: 'Просмотр размещения',
  OPERATOR: 'Оператор размещения',
}
const errorText = (e: unknown) => (e instanceof Error ? e.message : 'Запрос не выполнен.')
export function ReadMode({ bucket, change }: { bucket: string; change: (id: string) => void }) {
  const { t, locale } = useI18n()
  const path = '/v1/buckets/' + encodeURIComponent(bucket) + '/read-mode'
  const load = useCallback((signal: AbortSignal) => request<{ mode: string }>(path, { signal }), [path])
  const current = useResource(load)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [requestId, setRequestId] = useState(() => crypto.randomUUID())
  return (
    <Result resource={current}>
      {(data) => (
        <section className="access-mode">
          <span className="journal-entry-symbol"><Icon name={data.mode === 'PUBLIC' ? 'globe' : 'shield'} size={21} /></span>
          <div><strong>{t('Режим чтения')} · {data.mode === 'PUBLIC' ? t('Публичный') : t('Закрытый')}</strong></div>
          <button disabled={busy} onClick={async () => {
            const next = data.mode === 'PUBLIC' ? 'PRIVATE' : 'PUBLIC'
            if (!confirm(next === 'PUBLIC'
              ? t('Разрешить любому пользователю читать объекты по известному ключу?')
              : t('Закрыть публичные запросы во всех регионах?'))) return
            setBusy(true)
            setError('')
            try {
              const result = await request<{ operationId: string }>(path, {
                method: 'PUT', body: JSON.stringify({ requestId, mode: next }),
              })
              change(result.operationId)
              setRequestId(crypto.randomUUID())
              current.retry()
            } catch (error) {
              setError(errorText(error))
            } finally {
              setBusy(false)
            }
          }}>
            {data.mode === 'PUBLIC' ? t('Закрыть публичный доступ') : t('Включить публичное чтение')}
          </button>
          {error && <p role="alert">{localizeMessage(error, locale)}</p>}
        </section>
      )}
    </Result>
  )
}
export function BucketAccess({ bucket }: { bucket: string }) {
  const { t, locale } = useI18n()
  const path = '/v1/buckets/' + encodeURIComponent(bucket) + '/grants'
  const load = useCallback(
    (signal: AbortSignal) => request<{ items: { subjectId: string; role: string }[] }>(path, { signal }),
    [path],
  )
  const grants = useResource(load)
  const [subject, setSubject] = useState(''),
    [role, setRole] = useState('READER'),
    [result, setResult] = useState(''),
    [operation, setOperation] = useState(''),
    [busy, setBusy] = useState(false)
  const [requests] = useState(() => new Map<string, string>())
  return (
    <>
      <h2>{t('Доступ к бакету')}</h2>
      <ReadMode bucket={bucket} change={setOperation} />
      <h2>{t('Назначения ролей')}</h2>
      <form
        className="toolbar grant-form"
        onSubmit={async (e) => {
          e.preventDefault()
          setBusy(true)
          setResult('')
          setOperation('')
          try {
            await administration.grant(bucket, subject, role)
            setResult('Роль сохранена в основном каталоге.')
            grants.retry()
          } catch (error) {
            setResult(errorText(error))
          } finally {
            setBusy(false)
          }
        }}
      >
        <label>
          {t('Идентификатор субъекта')}
          <input name="subjectId" autoComplete="off" spellCheck={false} value={subject} required onChange={(e) => setSubject(e.target.value)} />
        </label>
        <label>
          {t('Роль')}
          <select value={role} onChange={(e) => setRole(e.target.value)}>
            {Object.entries(roles).map(([k, v]) => (
              <option key={k} value={k}>
                {t(v)}
              </option>
            ))}
          </select>
        </label>
        <button type="submit" disabled={busy}>
          {t('Назначить')}
        </button>
      </form>
      <Result resource={grants}>
        {(data) =>
          data.items.length ? (
            <div className="rows">
              {data.items.map((grant) => (
                <div className="row" key={grant.subjectId + grant.role}>
                  <div>
                    <strong>{Object.hasOwn(roles, grant.role) ? t(roles[grant.role]) : grant.role}</strong>
                    <p>
                      <code>{grant.subjectId}</code>
                    </p>
                  </div>
                  <button
                    disabled={busy}
                    onClick={async () => {
                      if (!confirm(t('Отозвать эту роль и запустить подтверждение в регионах?'))) return
                      setBusy(true)
                      setResult('')
                      setOperation('')
                      const k = grant.subjectId + '/' + grant.role
                      const requestId = requests.get(k) ?? crypto.randomUUID()
                      requests.set(k, requestId)
                      try {
                        const data = await request<{ operationId: string; status: string }>(
                          path +
                            '/' +
                            encodeURIComponent(grant.subjectId) +
                            '/' +
                            encodeURIComponent(grant.role) +
                            '?requestId=' +
                            requestId,
                          { method: 'DELETE', body: JSON.stringify({ requestId }) },
                        )
                        setOperation(data.operationId)
                        requests.delete(k)
                        grants.retry()
                      } catch (e) {
                        setResult(errorText(e))
                      } finally {
                        setBusy(false)
                      }
                    }}
                  >
                    {t('Отозвать')}
                  </button>
                </div>
              ))}
            </div>
          ) : (
            <EmptyList kind="user" title={t('Назначений нет.')} />
          )
        }
      </Result>
      {result && <p role="status">{localizeMessage(result, locale)}</p>}
      {operation && (
        <p role="status">
          <a href={route('operations', { id: operation })}>{t('Проверить подтверждения отзыва →')}</a>
        </p>
      )}
    </>
  )
}
export function CreateBucket({ saved }: { saved: () => void }) {
  const { t, locale } = useI18n()
  const [name, setName] = useState(''),
    [requestId, setRequest] = useState(() => crypto.randomUUID()),
    [result, setResult] = useState(''),
    [busy, setBusy] = useState(false)
  const dialog = useRef<HTMLDialogElement>(null)
  return (
    <>
      <button type="button" className="primary bucket-create" onClick={() => dialog.current?.showModal()}>
        <Icon name="plus" size={17} />{t('Создать бакет')}
      </button>
      <dialog ref={dialog} onCancel={(event) => { if (busy) event.preventDefault() }} className="bucket-dialog" aria-labelledby="create-bucket-title">
        <form onSubmit={async (event) => {
          event.preventDefault()
          setBusy(true)
          setResult('')
          try {
            const bucket = await administration.createBucket(name, requestId)
            dialog.current?.close()
            saved()
            location.hash = route('buckets', { bucket: bucket.id, name: bucket.name })
          } catch (error) {
            setResult(errorText(error))
          } finally {
            setBusy(false)
          }
        }}>
          <h2 id="create-bucket-title">{t('Новый бакет')}</h2>
          <label>
            {t('Название бакета')}
            <input name="bucketName" autoComplete="off" spellCheck={false} required maxLength={63} value={name}
              onChange={(event) => { setName(event.target.value); setRequest(crypto.randomUUID()) }} />
          </label>
          {result && <p role="alert">{localizeMessage(result, locale)}</p>}
          <div className="dialog-actions">
            <button type="button" disabled={busy} onClick={() => dialog.current?.close()}>{t('Отмена')}</button>
            <button className="primary" disabled={busy}>{busy ? t('Создание…') : t('Создать')}</button>
          </div>
        </form>
      </dialog>
    </>
  )
}
