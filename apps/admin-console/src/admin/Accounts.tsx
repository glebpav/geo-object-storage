import { useState } from 'react'
import { administration } from '../api/administration'
import type { Issued } from '../api/administration'
import { api, request } from '../api/control'
import { Result, useResource } from '../layout/Resource'

const message = (error: unknown) => (error instanceof Error ? error.message : 'Не удалось выполнить запрос.')
export function Secret({ issued, close }: { issued: Issued; close: () => void }) {
  const [copied, setCopied] = useState(false)
  return (
    <section className="secret" aria-label="Выданные реквизиты">
      <h2>{issued.secret ? 'Новые реквизиты' : 'Запрос уже был выполнен'}</h2>
      <dl className="facts">
        <dt>Client ID</dt>
        <dd>
          <code>{issued.clientId}</code>
        </dd>
        {issued.subjectId && (
          <>
            <dt>Субъект</dt>
            <dd>
              <code>{issued.subjectId}</code>
            </dd>
          </>
        )}
        {issued.secret && (
          <>
            <dt>Однократный секрет</dt>
            <dd>
              <code>{issued.secret}</code>
            </dd>
          </>
        )}
      </dl>
      {issued.secret && <p>Сохраните секрет в хранилище реквизитов перед закрытием.</p>}
      <div className="actions">
        {issued.secret && (
          <button
            onClick={async () => {
              try {
                await navigator.clipboard.writeText(issued.secret!)
                setCopied(true)
              } catch {
                setCopied(false)
              }
            }}
          >
            {copied ? 'Скопировано' : 'Скопировать секрет'}
          </button>
        )}
        <button onClick={close}>Закрыть</button>
      </div>
    </section>
  )
}

export function IssueCredential({ path, saved }: { path: string; saved: (issued: Issued) => void }) {
  const [requestId, setRequestId] = useState(() => crypto.randomUUID())
  const [busy, setBusy] = useState(false),
    [error, setError] = useState('')
  return (
    <>
      <button
        disabled={busy}
        onClick={async () => {
          setBusy(true)
          setError('')
          try {
            const result = await request<Issued>(path, {
              method: 'POST',
              body: JSON.stringify({ requestId }),
            })
            saved(result)
            setRequestId(crypto.randomUUID())
          } catch (e) {
            setError(message(e))
          } finally {
            setBusy(false)
          }
        }}
      >
        Выпустить дополнительный секрет
      </button>
      {error && <p role="alert">{error}</p>}
    </>
  )
}

function GrantToBucket({ subject }: { subject: string }) {
  const buckets = useResource(api.buckets)
  const [bucket, setBucket] = useState('')
  const [role, setRole] = useState('READER')
  const [result, setResult] = useState('')
  const [busy, setBusy] = useState(false)
  return (
    <Result resource={buckets}>
      {(data) => (
        <form
          className="toolbar"
          onSubmit={async (e) => {
            e.preventDefault()
            setBusy(true)
            setResult('')
            try {
              await administration.grant(bucket, subject, role)
              setResult('Назначение сохранено в основном каталоге.')
            } catch (error) {
              setResult(message(error))
            } finally {
              setBusy(false)
            }
          }}
        >
          <label>
            Бакет
            <select required value={bucket} onChange={(e) => setBucket(e.target.value)}>
              <option value="">Выберите бакет</option>
              {data.items.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            Роль
            <select value={role} onChange={(e) => setRole(e.target.value)}>
              <option value="READER">Читатель</option>
              <option value="EDITOR">Редактор</option>
              <option value="BUCKET_ADMIN">Администратор бакета</option>
            </select>
          </label>
          <button type="submit" disabled={busy}>
            Назначить роль
          </button>
          {result && <p role="status">{result}</p>}
        </form>
      )}
    </Result>
  )
}
export function Accounts() {
  const accounts = useResource(administration.accounts)
  const [name, setName] = useState('')
  const [requestId, setRequestId] = useState(() => crypto.randomUUID())
  const [selected, setSelected] = useState<string>()
  const [issued, setIssued] = useState<Issued>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function run(action: () => Promise<Issued | void>) {
    setBusy(true)
    setError('')
    try {
      const result = await action()
      if (result) setIssued(result)
      accounts.retry()
    } catch (failure) {
      setError(message(failure))
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <h1>Сервисные аккаунты</h1>
      <form
        className="toolbar"
        onSubmit={(e) => {
          e.preventDefault()
          void run(async () => {
            const result = await administration.register(requestId, name)
            setName('')
            setRequestId(crypto.randomUUID())
            setSelected(result.subjectId)
            return result
          })
        }}
      >
        <label htmlFor="account-name">Имя приложения</label>
        <div className="actions">
          <input
            id="account-name"
            name="name"
            required
            maxLength={128}
            autoComplete="off"
            value={name}
            onChange={(e) => {
              setName(e.target.value)
              setRequestId(crypto.randomUUID())
            }}
          />
          <button type="submit" disabled={busy}>
            Создать аккаунт
          </button>
        </div>
      </form>
      {error && <p role="alert">{error}</p>}
      {issued && (
        <Secret
          key={issued.credentialId ?? issued.clientId}
          issued={issued}
          close={() => setIssued(undefined)}
        />
      )}
      <Result resource={accounts}>
        {(data) =>
          data.items.length ? (
            <div className="rows">
              {data.items.map((a) => (
                <article key={a.clientId}>
                  <button
                    className="expand"
                    aria-expanded={selected === a.subjectId}
                    onClick={() => setSelected(selected === a.subjectId ? undefined : a.subjectId)}
                  >
                    {a.displayName}
                  </button>
                  {selected === a.subjectId && (
                    <div className="details">
                      <p>
                        Субъект <code>{a.subjectId}</code>
                      </p>
                      {a.credentials.map((c) => (
                        <div className="actions" key={c.credentialId}>
                          <code>{c.credentialId}</code>
                          {c.disabled ? (
                            'Отключён'
                          ) : (
                            <>
                              <button
                                disabled={busy}
                                onClick={() => {
                                  if (
                                    confirm('Заменить реквизиты? Старый секрет прекратит выдачу токенов.')
                                  ) {
                                    void run(() => administration.replace(a.clientId, c.credentialId))
                                  }
                                }}
                              >
                                Заменить
                              </button>
                              <button
                                disabled={busy}
                                onClick={() => {
                                  if (confirm('Отключить этот секрет для новых запросов токена?')) {
                                    void run(() => administration.disable(a.clientId, c.credentialId))
                                  }
                                }}
                              >
                                Отключить
                              </button>
                            </>
                          )}
                        </div>
                      ))}
                      <IssueCredential
                        path={'/v1/admin/accounts/' + encodeURIComponent(a.clientId) + '/credentials'}
                        saved={(issued) => {
                          setIssued(issued)
                          accounts.retry()
                        }}
                      />
                      <GrantToBucket subject={a.subjectId} />
                    </div>
                  )}
                </article>
              ))}
            </div>
          ) : (
            <p>Сервисные аккаунты ещё не созданы.</p>
          )
        }
      </Result>
    </>
  )
}
