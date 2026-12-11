import { useCallback, useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { beginLogin, clearSession, finishLogin } from './auth/session'
import { Accounts } from './admin/Accounts'
import { Regions } from './admin/Regions'
import { Policies } from './admin/Policies'
import { OperationSearch } from './admin/OperationSearch'
import { Buckets, Objects } from './buckets/Buckets'
import { ObjectCard } from './buckets/ObjectCard'
import { allowedSections, Frame, useRoute } from './layout/Navigation'
import { OperationCard } from './operations/Operation'
import { Result, useResource } from './layout/Resource'
import { api } from './api/control'
import './style.css'

function Workspace({ logout }: { logout: () => void }) {
  const location = useRoute()
  return <WorkspaceRoute key={location.hash} location={location} logout={logout} />
}

function WorkspaceRoute({ location, logout }: { location: ReturnType<typeof useRoute>; logout: () => void }) {
  const { section, params } = location
  const bucket = params.get('bucket') ?? ''
  const name = params.get('name') ?? ''
  const key = params.get('key')
  const prefix = params.get('prefix') ?? ''
  const cursor = params.get('cursor') ?? ''
  const id = params.get('id')
  const load = useCallback((signal: AbortSignal) => api.access(bucket, signal), [bucket])
  const access = useResource(load)
  useEffect(() => {
    const refresh = () => {
      if (!document.hidden) access.retry()
    }
    document.addEventListener('visibilitychange', refresh)
    return () => document.removeEventListener('visibilitychange', refresh)
  }, [access.retry])
  const visible = access.state.mode === 'ready' ? allowedSections(access.state.value) : []
  return (
    <Frame section={section} visibleSections={visible} logout={logout}>
      <Result resource={access}>
        {(actions) =>
          visible.includes(section) ? (
            <section>
              {section === 'buckets' &&
                (bucket ? (
                  key !== null ? (
                    <ObjectCard
                      access={actions}
                      bucket={bucket}
                      name={name}
                      objectKey={key}
                      prefix={prefix}
                      cursor={cursor}
                      tab={params.get('tab') ?? 'file'}
                    />
                  ) : (
                    <Objects
                      access={actions.bucket}
                      bucket={bucket}
                      name={name}
                      prefix={prefix}
                      cursor={cursor}
                      tab={params.get('view') ?? 'objects'}
                    />
                  )
                ) : (
                  <Buckets canCreate={actions.createBuckets} />
                ))}
              {section === 'policies' && <Policies />}
              {section === 'operations' && (id ? <OperationCard id={id} /> : <OperationSearch />)}
              {section === 'regions' && <Regions />}
              {section === 'accounts' && <Accounts />}
            </section>
          ) : (
            <p role="alert">Для этого раздела недостаточно прав.</p>
          )
        }
      </Result>
    </Frame>
  )
}

function Console({ initialAuth, initialError }: { initialAuth: boolean; initialError: string }) {
  const [authenticated, setAuthenticated] = useState(initialAuth)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState(initialError)
  if (authenticated)
    return (
      <Workspace
        logout={() => {
          clearSession()
          history.replaceState(null, '', '/')
          setAuthenticated(false)
        }}
      />
    )
  return (
    <main className="entry">
      <div className="brand-mark" aria-hidden="true">
        G
      </div>
      <h1>Консоль хранилища</h1>
      <p>Войдите, чтобы открыть доступные бакеты и управлять размещением объектов.</p>
      {error && <p role="alert">{error}</p>}
      <button
        className="primary"
        disabled={busy}
        onClick={async () => {
          setBusy(true)
          setError('')
          try {
            await beginLogin()
          } catch {
            setError('Не удалось начать вход. Проверьте HTTPS-соединение и повторите попытку.')
            setBusy(false)
          }
        }}
      >
        {busy ? 'Переход к входу…' : 'Войти в консоль'}
      </button>
    </main>
  )
}

const root = createRoot(document.getElementById('root')!)
root.render(
  <main className="entry">
    <p aria-live="polite">Проверка сеанса…</p>
  </main>,
)
finishLogin()
  .then((ready) => root.render(<Console initialAuth={ready} initialError="" />))
  .catch((error) => root.render(<Console initialAuth={false} initialError={error.message} />))
