import { useCallback, useState } from 'react'
import { request } from '../api/control'
import { route } from '../layout/Navigation'
import { Result, status, useResource } from '../layout/Resource'

export function OperationSearch() {
  const [query, setQuery] = useState('')
  const load = useCallback(
    (signal: AbortSignal) =>
      request<{ items: { id: string; status: string; reason?: string }[] }>('/v1/admin/operations?' + query, {
        signal,
      }),
    [query],
  )
  const results = useResource(load)
  return (
    <>
      <h1>Операции</h1>
      <form
        className="toolbar"
        onSubmit={(e) => {
          e.preventDefault()
          const data = new FormData(e.currentTarget)
          const id = String(data.get('id')).trim()
          if (id) {
            location.hash = route('operations', { id })
            return
          }
          const params = new URLSearchParams()
          for (const k of ['bucketId', 'key', 'regionId']) {
            const value = String(data.get(k)).trim()
            if (value) params.set(k, value)
          }
          setQuery(params.toString())
          results.retry()
        }}
      >
        <div className="field-grid">
          {[
            ['id', 'Идентификатор операции'],
            ['bucketId', 'Идентификатор бакета'],
            ['key', 'Ключ объекта'],
            ['regionId', 'Регион'],
          ].map(([k, v]) => (
            <label key={k}>
              {v}
              <input name={k} autoComplete="off" spellCheck={false} />
            </label>
          ))}
        </div>
        <button>Найти</button>
      </form>
      <Result resource={results}>
        {(data) =>
          data.items.length ? (
            <div className="rows">
              {data.items.map((o) => (
                <a className="row" key={o.id} href={route('operations', { id: o.id })}>
                  <strong>{o.id}</strong>
                  <span>{status(o.status)}</span>
                </a>
              ))}
            </div>
          ) : (
            <p>Операций не найдено.</p>
          )
        }
      </Result>
    </>
  )
}
