const identity = new URL(import.meta.env.VITE_IDENTITY_URL ?? 'https://localhost:18447')
const clientId = '00000000-0000-4000-8000-000000000090'
const redirectUri = new URL('/callback', location.origin).href
const pendingKey = 'geo.console.login.v1'
export type Audience = 'geo-storage' | 'geo-identity'

interface Session {
  access: string
  refresh: string
  expires: number
}

interface Login {
  state: string
  verifier: string
  startedAt: number
  audience: Audience
  returnHash: string
}

const sessions = new Map<Audience, Session>()
const refreshing = new Map<Audience, Promise<Session>>()

function base64url(input: Uint8Array): string {
  return btoa(String.fromCharCode(...input))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '')
}

async function token(params: URLSearchParams): Promise<Session> {
  const response = await fetch(new URL('/oauth2/token', identity), {
    method: 'POST',
    body: params,
    credentials: 'omit',
    cache: 'no-store',
    redirect: 'error',
  })
  if (!response.ok) throw new Error('Не удалось подтвердить сеанс. Войдите снова.')
  const result = await response.json()
  if (
    result.token_type !== 'Bearer' ||
    typeof result.access_token !== 'string' ||
    typeof result.refresh_token !== 'string' ||
    !Number.isFinite(result.expires_in)
  ) {
    throw new Error('Провайдер вернул неполный ответ на запрос токена.')
  }
  return {
    access: result.access_token,
    refresh: result.refresh_token,
    expires: Date.now() + result.expires_in * 1000,
  }
}

export async function beginLogin(audience: Audience = 'geo-storage') {
  const verifier = base64url(crypto.getRandomValues(new Uint8Array(32)))
  const state = base64url(crypto.getRandomValues(new Uint8Array(32)))
  const challenge = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))
  const pending: Login = { state, verifier, startedAt: Date.now(), audience, returnHash: location.hash }
  sessionStorage.setItem(pendingKey, JSON.stringify(pending))
  const authorize = new URL('/oauth2/authorize', identity)
  authorize.search = new URLSearchParams({
    response_type: 'code',
    client_id: clientId,
    redirect_uri: redirectUri,
    state,
    code_challenge: base64url(new Uint8Array(challenge)),
    code_challenge_method: 'S256',
    audience,
  }).toString()
  location.assign(authorize)
}

export async function finishLogin() {
  if (location.pathname !== '/callback') return false
  const query = new URLSearchParams(location.search)
  const raw = sessionStorage.getItem(pendingKey)
  sessionStorage.removeItem(pendingKey)
  history.replaceState(null, '', '/')
  const pending: Login | null = raw === null ? null : JSON.parse(raw)
  const code = query.get('code')
  if (!pending || !code || pending.state !== query.get('state') || Date.now() - pending.startedAt > 600_000) {
    throw new Error('Вход не подтверждён. Начните его заново.')
  }
  const session = await token(
    new URLSearchParams({
      grant_type: 'authorization_code',
      client_id: clientId,
      redirect_uri: redirectUri,
      code,
      code_verifier: pending.verifier,
    }),
  )
  sessions.set(pending.audience, session)
  if (pending.returnHash.startsWith('#')) history.replaceState(null, '', '/' + pending.returnHash)
  return true
}

export async function accessToken(audience: Audience, force = false): Promise<string> {
  const session = sessions.get(audience)
  if (!session) throw new Error('Требуется вход.')
  if (!force && session.expires - Date.now() > 15_000) return session.access
  let refresh = refreshing.get(audience)
  if (!refresh) {
    refresh = token(
      new URLSearchParams({
        grant_type: 'refresh_token',
        client_id: clientId,
        refresh_token: session.refresh,
      }),
    )
      .then((next) => {
        if (sessions.has(audience)) sessions.set(audience, next)
        return next
      })
      .catch((error) => {
        sessions.delete(audience)
        throw error
      })
      .finally(() => refreshing.delete(audience))
    refreshing.set(audience, refresh)
  }
  return (await refresh).access
}

export function clearSession() {
  sessions.clear()
  sessionStorage.removeItem(pendingKey)
}
