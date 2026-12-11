import { localizeMessage, useI18n } from '../i18n'
import { useEffect, useRef, useState } from 'react'
import { Icon } from '../layout/Icon'
import './settings.css'
import { administration } from '../api/administration'
import type { Issued } from '../api/administration'
import { api, request } from '../api/control'
import { Result, useResource } from '../layout/Resource'

const message = (error: unknown) => (error instanceof Error ? error.message : 'Не удалось выполнить запрос.')
export function Secret({ issued, close }: { issued: Issued; close: () => void }) {
  const { t } = useI18n()
  const [copied, setCopied] = useState(false)
  const panel = useRef<HTMLElement>(null)
  useEffect(() => {
    const trigger = document.activeElement
    panel.current?.focus()
    return () => {
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus()
    }
  }, [])
  return (
    <section
      ref={panel}
      tabIndex={-1}
      className="secret settings-secret"
      aria-label={t('Выданные реквизиты')}
    >
      <h2>
        <Icon name="key" /> {t(issued.secret ? 'Новые реквизиты' : 'Запрос уже был выполнен')}
      </h2>
      <dl className="facts">
        <dt>Client ID</dt>
        <dd>
          <code>{issued.clientId}</code>
        </dd>
        {issued.subjectId && (
          <>
            <dt>{t('Субъект')}</dt>
            <dd>
              <code>{issued.subjectId}</code>
            </dd>
          </>
        )}
        {issued.secret && (
          <>
            <dt>{t('Однократный секрет')}</dt>
            <dd>
              <code>{issued.secret}</code>
            </dd>
          </>
        )}
      </dl>
      {issued.secret && <p>{t('Сохраните секрет в хранилище реквизитов перед закрытием.')}</p>}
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
            <Icon name={copied ? 'check' : 'copy'} /> {t(copied ? 'Скопировано' : 'Скопировать секрет')}
          </button>
        )}
        <button onClick={close}>{t('Закрыть')}</button>
      </div>
    </section>
  )
}

export function IssueCredential({ path, saved }: { path: string; saved: (issued: Issued) => void }) {
  const { t, locale } = useI18n()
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
        {t('Выпустить дополнительный секрет')}
      </button>
      {error && <p role="alert">{localizeMessage(error, locale)}</p>}
    </>
  )
}

function GrantToBucket({ subject }: { subject: string }) {
  const { t, locale } = useI18n()
  const buckets = useResource(api.buckets)
  const [bucket, setBucket] = useState('')
  const [role, setRole] = useState('READER')
  const [result, setResult] = useState('')
  const [busy, setBusy] = useState(false)
  return (
    <Result resource={buckets}>
      {(data) => (
        <form
          className="settings-grant"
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
            {t('Бакет')}
            <select required value={bucket} onChange={(e) => setBucket(e.target.value)}>
              <option value="">{t('Выберите бакет')}</option>
              {data.items.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('Роль')}
            <select value={role} onChange={(e) => setRole(e.target.value)}>
              <option value="READER">{t('Читатель')}</option>
              <option value="EDITOR">{t('Редактор')}</option>
              <option value="BUCKET_ADMIN">{t('Администратор бакета')}</option>
            </select>
          </label>
          <button type="submit" disabled={busy}>
            {t('Назначить роль')}
          </button>
          {result && <p role="status">{localizeMessage(result, locale)}</p>}
        </form>
      )}
    </Result>
  )
}
export function Accounts() {
  const { t, locale } = useI18n()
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
      <h1>{t('Сервисные аккаунты')}</h1>
      <form
        className="settings-card settings-form"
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
        <h2>{t('Новое приложение')}</h2>
        <label htmlFor="account-name">{t('Имя приложения')}</label>
        <div className="settings-inline">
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
          <button className="primary" type="submit" disabled={busy}>
            <Icon name="plus" /> {t('Создать аккаунт')}
          </button>
        </div>
      </form>
      {error && <p role="alert">{localizeMessage(error, locale)}</p>}
      {issued && (
        <Secret
          key={issued.credentialId ?? issued.clientId}
          issued={issued}
          close={() => setIssued(undefined)}
        />
      )}
      <div className="settings-heading">
        <h2>{t('Зарегистрированные приложения')}</h2>
      </div>
      <Result resource={accounts}>
        {(data) =>
          data.items.length ? (
            <div className="settings-list">
              {data.items.map((a) => (
                <article className="settings-item" key={a.clientId}>
                  <button
                    className="settings-item-toggle"
                    aria-label={a.displayName}
                    aria-expanded={selected === a.subjectId}
                    onClick={() => setSelected(selected === a.subjectId ? undefined : a.subjectId)}
                  >
                    <span className="settings-symbol">
                      <Icon name="user" />
                    </span>
                    <span className="settings-item-name">
                      <strong>{a.displayName}</strong>
                      <small>{a.clientId}</small>
                    </span>
                    <span className="settings-value">
                      {t('Активные секреты · {count}', {
                        count: a.credentials.filter((credential) => !credential.disabled).length,
                      })}
                    </span>
                    <Icon name="chevronRight" />
                  </button>
                  {selected === a.subjectId && (
                    <div className="settings-item-body">
                      <p>
                        {t('Субъект')} <code>{a.subjectId}</code>
                      </p>
                      <h3>{t('Реквизиты')}</h3>
                      {a.credentials.map((c) => (
                        <div className="settings-credential" key={c.credentialId}>
                          <code>{c.credentialId}</code>
                          {c.disabled ? (
                            t('Отключён')
                          ) : (
                            <>
                              <button
                                disabled={busy}
                                onClick={() => {
                                  if (
                                    confirm(t('Заменить реквизиты? Старый секрет прекратит выдачу токенов.'))
                                  ) {
                                    void run(() => administration.replace(a.clientId, c.credentialId))
                                  }
                                }}
                              >
                                {t('Заменить')}
                              </button>
                              <button
                                className="settings-destructive"
                                disabled={busy}
                                onClick={() => {
                                  if (confirm(t('Отключить этот секрет для новых запросов токена?'))) {
                                    void run(() => administration.disable(a.clientId, c.credentialId))
                                  }
                                }}
                              >
                                {t('Отключить')}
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
                      <h3>{t('Доступ к бакету')}</h3>
                      <GrantToBucket subject={a.subjectId} />
                    </div>
                  )}
                </article>
              ))}
            </div>
          ) : (
            <p className="settings-empty">
              <Icon name="user" /> {t('Сервисные аккаунты ещё не созданы.')}
            </p>
          )
        }
      </Result>
    </>
  )
}
