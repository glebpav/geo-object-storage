import { useCallback, useState } from 'react'
import { api, type ConsoleAccess } from '../api/control'
import { BucketAccess, CreateBucket } from '../admin/BucketAccess'
import { route } from '../layout/Navigation'
import { bytes, date, Result, useResource } from '../layout/Resource'

export function Buckets({ canCreate }: { canCreate: boolean }) {
  const result = useResource(api.buckets)
  return (
    <>
      <h1>Бакеты</h1>
      {canCreate && <CreateBucket saved={result.retry} />}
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
  access,
  bucket,
  name,
  prefix,
  cursor,
  tab,
}: {
  access: ConsoleAccess['bucket']
  bucket: string
  name: string
  prefix: string
  cursor: string
  tab: string
}) {
  const [draft, setDraft] = useState(prefix)
  const [knownKey, setKnownKey] = useState('')
  const load = useCallback(
    (signal: AbortSignal) =>
      access.listObjects
        ? api.objects(bucket, prefix, cursor, signal)
        : Promise.resolve({ items: [], nextCursor: undefined }),
    [access.listObjects, bucket, prefix, cursor],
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
        {access.manageAccess && (
          <a
            aria-current={tab === 'access' ? 'page' : undefined}
            href={route('buckets', { bucket, name, view: 'access' })}
          >
            Доступ
          </a>
        )}
      </nav>
      {tab === 'access' ? (
        access.manageAccess ? (
          <BucketAccess bucket={bucket} />
        ) : (
          <p role="alert">Для этого действия недостаточно прав.</p>
        )
      ) : (
        <>
          {access.listObjects && (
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
          )}
          {(access.readObjects || access.viewPlacement) && (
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
          )}
          {access.listObjects && (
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
                                {access.readObjects || access.viewPlacement ? (
                                  <a href={route('buckets', { bucket, name, key: item.key, prefix, cursor })}>
                                    {item.key}
                                  </a>
                                ) : (
                                  item.key
                                )}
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
          )}
        </>
      )}
    </>
  )
}
