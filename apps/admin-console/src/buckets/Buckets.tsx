import { useCallback, useState } from 'react'
import { api } from '../api/control'
import { BucketAccess, CreateBucket } from '../admin/BucketAccess'
import { route } from '../layout/Navigation'
import { bytes, date, Result, useResource } from '../layout/Resource'

export function Buckets() {
  const result = useResource(api.buckets)
  return (
    <>
      <h1>Бакеты</h1>
      <CreateBucket saved={result.retry} />
      <Result resource={result}>
        {(data) =>
          data.items.length ? (
            <div className="rows">
              {data.items.map((bucket) => (
                <a
                  className="row"
                  key={bucket.id}
                  href={route('buckets', { bucket: bucket.id, name: bucket.name })}
                >
                  <strong>{bucket.name}</strong>
                  <span aria-hidden="true">›</span>
                </a>
              ))}
            </div>
          ) : (
            <p>Нет доступных бакетов.</p>
          )
        }
      </Result>
    </>
  )
}

export function Objects({
  bucket,
  name,
  prefix,
  cursor,
  tab,
}: {
  bucket: string
  name: string
  prefix: string
  cursor: string
  tab: string
}) {
  const [draft, setDraft] = useState(prefix)
  const [knownKey, setKnownKey] = useState('')
  const load = useCallback(
    (signal: AbortSignal) => api.objects(bucket, prefix, cursor, signal),
    [bucket, prefix, cursor],
  )
  const result = useResource(load)
  return (
    <>
      <a className="crumb" href={route('buckets')}>
        Бакеты
      </a>
      <h1>{name || bucket}</h1>
      <nav aria-label="Вкладки бакета" className="tabs">
        <a
          aria-current={tab !== 'access' ? 'page' : undefined}
          href={route('buckets', { bucket, name, prefix, cursor })}
        >
          Объекты
        </a>
        <a
          aria-current={tab === 'access' ? 'page' : undefined}
          href={route('buckets', { bucket, name, view: 'access' })}
        >
          Доступ
        </a>
      </nav>
      {tab === 'access' ? (
        <BucketAccess bucket={bucket} />
      ) : (
        <>
          <form
            className="toolbar"
            onSubmit={(e) => {
              e.preventDefault()
              location.hash = route('buckets', { bucket, name, prefix: draft })
            }}
          >
            <label htmlFor="prefix">Префикс ключа</label>
            <div className="actions">
              <input
                id="prefix"
                type="search"
                value={draft}
                onChange={(e) => setDraft(e.target.value)}
                autoComplete="off"
                spellCheck={false}
                placeholder="Например, reports/…"
              />
              <button type="submit">Найти</button>
            </div>
          </form>
          <details>
            <summary>Открыть по известному ключу</summary>
            <form
              className="toolbar"
              onSubmit={(e) => {
                e.preventDefault()
                location.hash = route('buckets', { bucket, name, key: knownKey, prefix, cursor })
              }}
            >
              <label>
                Ключ объекта
                <input value={knownKey} required onChange={(e) => setKnownKey(e.target.value)} />
              </label>
              <button>Открыть карточку</button>
            </form>
          </details>
          <Result resource={result}>
            {(data) => (
              <>
                {data.items.length ? (
                  <div className="table-wrap">
                    <table>
                      <thead>
                        <tr>
                          <th>Ключ</th>
                          <th>Размер</th>
                          <th>Опубликовано</th>
                        </tr>
                      </thead>
                      <tbody>
                        {data.items.map((item) => (
                          <tr key={item.key}>
                            <td>
                              <a href={route('buckets', { bucket, name, key: item.key, prefix, cursor })}>
                                {item.key}
                              </a>
                            </td>
                            <td>{bytes(item.sourceSize)}</td>
                            <td>{date(item.publishedAt)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                ) : (
                  <p>{prefix ? 'Для этого префикса объекты не найдены.' : 'Бакет пуст.'}</p>
                )}
                <div className="actions">
                  {cursor && <a href={route('buckets', { bucket, name, prefix })}>К началу списка</a>}
                  {data.nextCursor && (
                    <a href={route('buckets', { bucket, name, prefix, cursor: data.nextCursor })}>
                      Следующая страница →
                    </a>
                  )}
                </div>
              </>
            )}
          </Result>
        </>
      )}
    </>
  )
}
