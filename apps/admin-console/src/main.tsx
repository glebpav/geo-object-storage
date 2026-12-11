import { useState } from 'react'
import { createRoot } from 'react-dom/client'
import { beginLogin, clearSession, finishLogin } from './auth/session'
import { Accounts } from './admin/Accounts'
import { Regions } from './admin/Regions'
import { Policies } from './admin/Policies'
import { OperationSearch } from './admin/OperationSearch'
import { Buckets, Objects } from './buckets/Buckets'
import { ObjectCard } from './buckets/ObjectCard'
import { Frame, useRoute } from './layout/Navigation'
import { OperationCard } from './operations/Operation'
import './style.css'

function Workspace({ logout }: { logout: () => void }) {
  const { section, params, hash } = useRoute()
  const bucket = params.get('bucket') ?? ''
  const name = params.get('name') ?? ''
  const key = params.get('key')
  const prefix = params.get('prefix') ?? ''
  const cursor = params.get('cursor') ?? ''
  const id = params.get('id')
  return (
    <Frame section={section} logout={logout}>
      <section key={hash}>
        {section === 'buckets' &&
          (bucket ? (
            key !== null ? (
              <ObjectCard
                bucket={bucket}
                name={name}
                objectKey={key}
                prefix={prefix}
                cursor={cursor}
                tab={params.get('tab') ?? 'file'}
              />
            ) : (
              <Objects
                bucket={bucket}
                name={name}
                prefix={prefix}
                cursor={cursor}
                tab={params.get('view') ?? 'objects'}
              />
            )
          ) : (
            <Buckets />
          ))}
        {section === 'policies' && <Policies />}
        {section === 'operations' && (id ? <OperationCard id={id} /> : <OperationSearch />)}
        {section === 'regions' && <Regions />}
        {section === 'accounts' && <Accounts />}
      </section>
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
