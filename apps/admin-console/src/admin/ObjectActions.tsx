import { useCallback, useState } from 'react'
import { localizeMessage, useI18n } from '../i18n'
import { Icon } from '../layout/Icon'
import { useResource } from '../layout/Resource'
import { accessToken } from '../auth/session'
import { request } from '../api/control'
import type { Metadata } from '../api/control'

type Directory = { recommendedRegion: string; regions: { id: string; endpoint: string }[] }
const message = (e: unknown) => (e instanceof Error ? e.message : 'Не удалось выполнить запрос.')
async function download(bucket: string, key: string, file: Metadata) {
  const directory = await request<Directory>('/v1/bootstrap')
  const regions = new Map(directory.regions.map((r) => [r.id, new URL(r.endpoint)]))
  const seen = new Set<string>()
  const candidates = [directory.recommendedRegion, ...regions.keys()]
  const logicalRead = crypto.randomUUID()
  let failure = 'Нет доступной копии.'
  while (candidates.length > 0) {
    const region = candidates.shift()!,
      base = regions.get(region)
    if (!base || seen.has(region) || base.protocol !== 'https:' || base.username || base.password) continue
    seen.add(region)
    const url = new URL('/v1/buckets/' + encodeURIComponent(bucket) + '/object', base)
    url.searchParams.set('key', key)
    const fetchCopy = async (force = false) =>
      fetch(url, {
        redirect: 'error',
        credentials: 'omit',
        cache: 'no-store',
        headers: {
          Authorization: 'Bearer ' + (await accessToken('geo-storage', force)),
          'X-Logical-Read-Id': logicalRead,
          'X-Read-Origin': directory.recommendedRegion,
          'X-Expected-Revision': file.revisionId,
        },
      })
    let response: Response
    try {
      response = await fetchCopy()
      if (response.status === 401) response = await fetchCopy(true)
    } catch {
      failure = 'Регион недоступен.'
      continue
    }
    if (response.status === 403) throw new Error('Нет права читать файл.')
    if (response.status === 409 || response.status === 412)
      throw new Error('Редакция изменилась. Обновите карточку.')
    if (!response.ok || !response.body) continue
    if (response.headers.get('X-Storage-Response') === 'route') {
      const route = (await response.json()) as { replicas: { regionId: string }[] }
      candidates.unshift(...route.replicas.map((r) => r.regionId))
      continue
    }
    if (response.headers.get('X-Revision-Id') !== file.revisionId)
      throw new Error('Получена другая редакция.')
    const profile = response.headers.get('X-Profile')
    if (profile !== 'NONE' && profile !== 'GZIP')
      throw new Error('Профиль копии не поддерживается браузером.')
    const stream =
      profile === 'GZIP' ? response.body.pipeThrough(new DecompressionStream('gzip')) : response.body
    const blob = await new Response(stream, {
      headers: { 'Content-Type': 'application/octet-stream' },
    }).blob()
    const bytes = new Uint8Array(await crypto.subtle.digest('SHA-256', await blob.arrayBuffer()))
    const hash = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
    if (blob.size !== file.sourceSize || hash !== file.checksum.toLowerCase())
      throw new Error('Размер или контрольная сумма файла не совпали.')
    const link = document.createElement('a')
    link.href = URL.createObjectURL(blob)
    link.download = key.split('/').at(-1) || 'object'
    link.click()
    setTimeout(() => URL.revokeObjectURL(link.href), 30000)
    return
  }
  throw new Error(failure)
}
export function ObjectActions({
  canShare,
  bucket,
  objectKey,
  file,
}: {
  canShare: boolean
  bucket: string
  objectKey: string
  file: Metadata
}) {
  const { t, locale } = useI18n()
  const loadMode = useCallback(
    (signal: AbortSignal) =>
      request<{ mode: string }>('/v1/buckets/' + encodeURIComponent(bucket) + '/read-mode', { signal }),
    [bucket],
  )
  const visibility = useResource(loadMode)
  const publicUrl = new URL(
    '/public/v1/objects',
    import.meta.env.VITE_CONTROL_URL ?? 'https://localhost:18443',
  )
  publicUrl.search = new URLSearchParams({ bucketId: bucket, key: objectKey }).toString()
  const [ttl, setTtl] = useState(300),
    [link, setLink] = useState<{ url: string; expiresAt: string }>(),
    [error, setError] = useState(''),
    [busy, setBusy] = useState(false)
  return (
    <section className="toolbar file-actions" aria-labelledby="object-actions-title">
      <h2 id="object-actions-title">{t('Действия с файлом')}</h2>
      {visibility.state.mode === 'ready' && visibility.state.value.mode === 'PUBLIC' && (
        <a href={publicUrl.href} target="_blank" rel="noopener noreferrer">
          {t('Открыть публичный файл')}
        </a>
      )}
      <div>
        <button className="primary object-entry"
          disabled={busy}
          onClick={async () => {
            setBusy(true)
            setError('')
            try {
              await download(bucket, objectKey, file)
            } catch (e) {
              setError(message(e))
            } finally {
              setBusy(false)
            }
          }}
        >
          <Icon name="download" size={16} />{t('Скачать')}
        </button>
      </div>
      {canShare && (
        <form className="share-form"
          onSubmit={async (e) => {
            e.preventDefault()
            setBusy(true)
            setError('')
            setLink(undefined)
            try {
              const result = await request<{ url: string; expiresAt: string }>(
                '/v1/buckets/' + encodeURIComponent(bucket) + '/links?key=' + encodeURIComponent(objectKey),
                { method: 'POST', body: JSON.stringify({ ttlSeconds: ttl }) },
              )
              setLink(result)
            } catch (error) {
              setError(message(error))
            } finally {
              setBusy(false)
            }
          }}
        >
          <label>
            {t('Срок ссылки, секунд')}
            <input
              value={ttl}
              type="number"
              min={1}
              required
              onChange={(e) => setTtl(e.target.valueAsNumber)}
            />
          </label>
          <button className="object-entry" disabled={busy}><Icon name="link" size={16} />{t('Выдать временную ссылку')}</button>
        </form>
      )}
      {canShare && link && (
        <div className="share-result">
          <label>
            {t('Ссылка до {expires}', { expires: new Date(link.expiresAt).toLocaleString(locale) })}
            <input readOnly value={link.url} onFocus={(e) => e.target.select()} />
          </label>
          <a href={link.url} target="_blank" rel="noopener noreferrer">
            {t('Открыть временную ссылку')}
          </a>{' '}
          <button onClick={() => setLink(undefined)}>{t('Скрыть ссылку')}</button>
        </div>
      )}
      {error && <p role="alert">{localizeMessage(error, locale)}</p>}
    </section>
  )
}
