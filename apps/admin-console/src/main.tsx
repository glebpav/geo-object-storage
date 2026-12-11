import { useState } from 'react'
import { createRoot } from 'react-dom/client'
import { beginLogin, clearSession, finishLogin } from './auth/session'
import { api } from './api/control'
import { Buckets, Objects } from './buckets/Buckets'
import { ObjectCard } from './buckets/ObjectCard'
import { Frame, route, sections, useRoute } from './layout/Navigation'
import { Result, useResource } from './layout/Resource'
import { OperationCard } from './operations/Operation'
import './style.css'

function Classes() {
  const classes = useResource(api.classes)
  return <><h1>Политики хранения</h1><Result resource={classes}>{data => data.items.length ? <div className="rows">
    {data.items.map(c => <div key={c.id} className="row"><strong>{c.name}</strong>
      <span>Копий: {c.minReplicas}–{c.maxReplicas}</span></div>)}</div> : <p>Классы хранения не настроены.</p>}</Result></>
}

function LookupOperation() {
  const [id, setId] = useState('')
  return <><h1>Операции</h1><form className="toolbar" onSubmit={event => {
    event.preventDefault()
    if (id.trim()) location.hash = route('operations', { id: id.trim() })
  }}><label htmlFor="operation">Идентификатор операции</label><div className="actions">
      <input id="operation" required autoComplete="off" spellCheck={false} value={id} onChange={e => setId(e.target.value)} />
      <button type="submit">Открыть</button></div>
  </form></>
}

function Workspace({ logout }: { logout: () => void }) {
  const { section, params, hash } = useRoute()
  const bucket = params.get('bucket') ?? ''
  const name = params.get('name') ?? ''
  const key = params.get('key')
  const prefix = params.get('prefix') ?? ''
  const cursor = params.get('cursor') ?? ''
  const id = params.get('id')
  return <Frame section={section} logout={logout}>
    <section key={hash}>
      {section === 'buckets' && (bucket ? key !== null
        ? <ObjectCard bucket={bucket} name={name} objectKey={key} prefix={prefix} cursor={cursor} tab={params.get('tab') ?? 'file'} />
        : <Objects bucket={bucket} name={name} prefix={prefix} cursor={cursor} /> : <Buckets />)}
      {section === 'policies' && <Classes />}
      {section === 'operations' && (id ? <OperationCard id={id} /> : <LookupOperation />)}
      {(section === 'regions' || section === 'accounts') && <h1>{sections[section]}</h1>}
    </section>
  </Frame>
}

function Console({ initialAuth, initialError }: { initialAuth: boolean; initialError: string }) {
  const [authenticated, setAuthenticated] = useState(initialAuth)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState(initialError)
  if (authenticated) return <Workspace logout={() => {
    clearSession()
    history.replaceState(null, '', '/')
    setAuthenticated(false)
  }} />
  return <main className="entry">
    <div className="brand-mark" aria-hidden="true">G</div><h1>Консоль хранилища</h1>
    <p>Войдите, чтобы открыть доступные бакеты и управлять размещением объектов.</p>
    {error && <p role="alert">{error}</p>}
    <button className="primary" disabled={busy} onClick={async () => {
      setBusy(true); setError('')
      try { await beginLogin() }
      catch { setError('Не удалось начать вход. Проверьте HTTPS-соединение и повторите попытку.'); setBusy(false) }
    }}>{busy ? 'Переход к входу…' : 'Войти в консоль'}</button>
  </main>
}

const root = createRoot(document.getElementById('root')!)
root.render(<main className="entry"><p aria-live="polite">Проверка сеанса…</p></main>)
finishLogin().then(ready => root.render(<Console initialAuth={ready} initialError="" />))
  .catch(error => root.render(<Console initialAuth={false} initialError={error.message} />))
