import { useCallback, useState } from 'react'
import { useI18n } from '../i18n'
import { Icon } from '../layout/Icon'
import { EmptyList } from '../layout/WorkspaceList'
import { api, type ConsoleAccess } from '../api/control'
import { BucketAccess, CreateBucket } from '../admin/BucketAccess'
import { route } from '../layout/Navigation'
import { bytes, date, Result, useResource } from '../layout/Resource'

export function Buckets({ canCreate }: { canCreate: boolean }) {
  const { t, locale } = useI18n()
  const result = useResource(api.buckets)
  const [filter, setFilter] = useState('')
  return (
    <>
      <header className="bucket-hero">
        <div className="bucket-hero-content">
          <h1>{t('Бакеты')}</h1>
          <p>{t('Коллекции объектов и права доступа к ним.')}</p>
          {canCreate && <CreateBucket saved={result.retry} />}
        </div>
      </header>
      <section className="catalog-panel" aria-labelledby="bucket-list-title">
        <header className="catalog-panel-head">
          <h2 id="bucket-list-title">{t('Каталог бакетов')}
            {result.state.mode === 'ready' && <span className="result-count">{result.state.value.items.length.toLocaleString(locale)}</span>}
          </h2>
          <div className="catalog-search">
            <Icon name="search" size={17} />
            <input name="bucketFilter" type="search" aria-label={t('Поиск бакетов')} placeholder={t('Поиск по названию')}
              value={filter} onChange={(e) => setFilter(e.target.value)} autoComplete="off" spellCheck={false} />
          </div>
        </header>
        <Result resource={result}>
          {(data) => {
            const search = filter.trim().toLocaleLowerCase(locale)
            const items = data.items.filter((bucket) => bucket.name.toLocaleLowerCase(locale).includes(search))
            if (!items.length) return <EmptyList kind={search ? 'search' : 'bucket'}
              title={search ? t('Бакеты не найдены') : t('Нет доступных бакетов.')}
              hint={search ? t('Попробуйте другое название.') : canCreate ? t('Создайте первый бакет для ваших объектов.') : undefined} />
            return (
              <ul className="bucket-list">
                {items.map((bucket) => (
                  <li key={bucket.id}>
                    <a className="bucket-item" aria-label={bucket.name}
                      href={route('buckets', { bucket: bucket.id, name: bucket.name })}>
                      <span className="bucket-glyph"><Icon name="bucket" size={24} /></span>
                      <span className="bucket-name"><strong>{bucket.name}</strong><code>{bucket.id}</code></span>
                      <Icon name="chevronRight" size={16} />
                    </a>
                  </li>
                ))}
              </ul>
            )
          }}
        </Result>
      </section>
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
  const { t, locale } = useI18n()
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
        <Icon name="arrowLeft" size={15} /> {t('Бакеты')}
      </a>
      <header className="catalog-title"><div><h1>{name || bucket}</h1><p className="catalog-id"><Icon name="bucket" size={15} /><code>{bucket}</code></p></div></header>
      <nav aria-label={t('Вкладки бакета')} className="tabs">
        <a
          aria-current={tab !== 'access' ? 'page' : undefined}
          href={route('buckets', { bucket, name, prefix, cursor })}
        >
          <Icon name="folder" size={16} /> {t('Объекты')}
        </a>
        {access.manageAccess && (
          <a
            aria-current={tab === 'access' ? 'page' : undefined}
            href={route('buckets', { bucket, name, view: 'access' })}
          >
            <Icon name="shield" size={16} /> {t('Доступ')}
          </a>
        )}
      </nav>
      {tab === 'access' ? (
        access.manageAccess ? (
          <BucketAccess bucket={bucket} />
        ) : (
          <p role="alert">{t('Для этого действия недостаточно прав.')}</p>
        )
      ) : (
        <>
          {access.listObjects && (
            <form
              className="toolbar object-search-form"
              onSubmit={(e) => {
                e.preventDefault()
                location.hash = route('buckets', { bucket, name, prefix: draft })
              }}
            >
              <label htmlFor="prefix">{t('Префикс ключа')}</label>
              <div className="actions">
                <input
                  name="prefix"
                  id="prefix"
                  type="search"
                  value={draft}
                  onChange={(e) => setDraft(e.target.value)}
                  autoComplete="off"
                  spellCheck={false}
                  placeholder={t('Например, reports/…')}
                />
                <button type="submit">{t('Найти')}</button>
              </div>
            </form>
          )}
          {(access.readObjects || access.viewPlacement) && (
            <details className="object-key-lookup">
              <summary>{t('Открыть по известному ключу')}</summary>
              <form
                className="toolbar"
                onSubmit={(e) => {
                  e.preventDefault()
                  location.hash = route('buckets', { bucket, name, key: knownKey, prefix, cursor })
                }}
              >
                <label>
                  {t('Ключ объекта')}
                  <input name="knownKey" autoComplete="off" spellCheck={false} value={knownKey} required onChange={(e) => setKnownKey(e.target.value)} />
                </label>
                <button>{t('Открыть карточку')}</button>
              </form>
            </details>
          )}
          {access.listObjects && (
            <Result resource={result}>
              {(data) => (
                <>
                  {data.items.length ? (
                    <div className="catalog-table-shell catalog-panel" role="region" aria-label={t('Список объектов')} tabIndex={0}>
                      <table className="object-table">
                        <thead>
                          <tr>
                            <th scope="col">{t('Ключ')}</th>
                            <th scope="col">{t('Размер')}</th>
                            <th scope="col">{t('Опубликовано')}</th>
                          </tr>
                        </thead>
                        <tbody>
                          {data.items.map((item) => (
                            <tr key={item.key}>
                              <td>
                                {access.readObjects || access.viewPlacement ? (
                                  <a className="object-entry" href={route('buckets', { bucket, name, key: item.key, prefix, cursor })}>
                                    <Icon name="file" size={17} />
                                    {item.key}
                                  </a>
                                ) : (
                                  item.key
                                )}
                              </td>
                              <td>{bytes(item.sourceSize, locale)}</td>
                              <td>{date(item.publishedAt, locale)}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  ) : (
                    <EmptyList kind={prefix ? 'search' : 'folder'} title={prefix ? t('Для этого префикса объекты не найдены.') : t('Бакет пуст.')}
                      hint={prefix ? t('Измените префикс и повторите поиск.') : t('Файлы можно загрузить через Java SDK.')} />
                  )}
                  <div className="actions">
                    {cursor && <a href={route('buckets', { bucket, name, prefix })}>{t('К началу списка')}</a>}
                    {data.nextCursor && (
                      <a href={route('buckets', { bucket, name, prefix, cursor: data.nextCursor })}>
                        {t('Следующая страница →')}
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
