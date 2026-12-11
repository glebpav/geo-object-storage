import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { beginLogin, clearSession, finishLogin } from './auth/session'
import { Accounts } from './admin/Accounts'
import { Regions } from './admin/Regions'
import { Policies } from './admin/Policies'
import { OperationSearch } from './admin/OperationSearch'
import { Buckets, Objects } from './buckets/Buckets'
import { ObjectCard } from './buckets/ObjectCard'
import { allowedSections, Brand, Frame, LanguageControl, useRoute } from './layout/Navigation'
import { OperationCard } from './operations/Operation'
import { Result, useResource } from './layout/Resource'
import { localizeMessage, useI18n } from './i18n'
import { api } from './api/control'
import { Icon } from './layout/Icon'
import './style.css'
import './layout/chrome.css'

function Workspace({ logout }: { logout: () => void }) {
  const location = useRoute()
  const page = JSON.stringify([
    location.section, location.params.get('bucket'), location.params.get('key'), location.params.get('id'),
  ])
  const previousPage = useRef(page)
  useLayoutEffect(() => {
    if (previousPage.current === page) return
    previousPage.current = page
    document.getElementById('content')?.focus({ preventScroll: true })
    window.scrollTo({ top: 0, behavior: 'instant' })
  }, [page])
  return <WorkspaceRoute key={location.hash} location={location} logout={logout} />
}

function WorkspaceRoute({ location, logout }: { location: ReturnType<typeof useRoute>; logout: () => void }) {
  const { t } = useI18n()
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
            <p role="alert">{t('Для этого раздела недостаточно прав.')}</p>
          )
        }
      </Result>
    </Frame>
  )
}

function Console({ initialAuth, initialError }: { initialAuth: boolean; initialError: string }) {
  const { locale, t } = useI18n()
  const [authenticated, setAuthenticated] = useState(initialAuth)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState(initialError)
  useEffect(() => {
    if (!authenticated) document.title = t('Консоль хранилища') + ' · Geo Storage'
  }, [authenticated, t])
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
      <div className="entry-shell">
        <div className="entry-copy">
          <div className="entry-heading">
            <Brand />
            <LanguageControl />
          </div>
          <div className="entry-content">
            <h1>{t('Консоль хранилища')}</h1>
            <p>{t('Войдите, чтобы открыть доступные бакеты и управлять размещением объектов.')}</p>
            {error && <p role="alert" className="entry-error">{localizeMessage(error, locale)}</p>}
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
              {t(busy ? 'Переход к входу…' : 'Войти в консоль')}
              <Icon name="arrowRight" size={18} />
            </button>
          </div>
        </div>
        <div className="entry-art">
          <img src="/art/storage.webp" width="1020" height="680" alt="" fetchPriority="high" />
        </div>
      </div>
    </main>
  )
}

function SessionCheck() {
  const { t } = useI18n()
  useEffect(() => {
    document.title = t('Консоль хранилища') + ' · Geo Storage'
  }, [t])
  return (
    <main className="session-check">
      <p aria-live="polite">{t('Проверка сеанса…')}</p>
    </main>
  )
}

const root = createRoot(document.getElementById('root')!)
root.render(<SessionCheck />)
finishLogin()
  .then((ready) => root.render(<Console initialAuth={ready} initialError="" />))
  .catch((error) => root.render(<Console initialAuth={false} initialError={error.message} />))
