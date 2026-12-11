import { useCallback, useState } from 'react'
import { useI18n } from '../i18n'
import { request } from '../api/control'
import { Icon } from '../layout/Icon'
import { route } from '../layout/Navigation'
import { label, pending, Result, useResource } from '../layout/Resource'
import { EmptyList, StatusBadge } from '../layout/WorkspaceList'

type Entry = { id: string; status: string; reason?: string }

export function OperationSearch() {
  const { t, locale } = useI18n()
  const [query, setQuery] = useState('')
  const [filtersOpen, setFiltersOpen] = useState(false)
  const load = useCallback(
    (signal: AbortSignal) => request<{ items: Entry[] }>('/v1/admin/operations?' + query, { signal }),
    [query],
  )
  const results = useResource(load)
  const filterCount = new URLSearchParams(query).size
  return (
    <>
      <header className="catalog-title">
        <div><h1>{t('Операции')}</h1><p>{t('История изменений и фоновых задач хранилища.')}</p></div>
        <button className="quiet-action" type="button" onClick={results.retry}
          disabled={results.state.mode === 'loading'}>
          <Icon name="refresh" size={16} />{t('Обновить')}
        </button>
      </header>
      <Result resource={results}>
        {({ items }) => (
          <div className="operation-totals" aria-label={t('Сводка журнала')}>
            {([
              ['activity', t('В журнале'), items.length, 'all'],
              ['clock', t('В работе'), items.filter((item) => pending(item.status)).length, 'active'],
              ['check', t('Завершено'), items.filter((item) =>
                ['SUCCEEDED', 'DONE', 'COMPLETE', 'COMPLETED'].includes(item.status)).length, 'finished'],
            ] as const).map(([icon, title, count, tone]) => (
              <div className="operation-total" data-tone={tone} key={tone}>
                <span className="total-symbol"><Icon name={icon} size={19} /></span>
                <span className="total-caption">{title}</span>
                <strong>{count.toLocaleString(locale)}</strong>
              </div>
            ))}
          </div>
        )}
      </Result>
      <section className="catalog-panel" aria-labelledby="journal-title">
        <header className="catalog-panel-head">
          <div><h2 id="journal-title">{t('Журнал операций')}</h2><p>{t('До 100 последних записей')}</p></div>
        </header>
        <form className="journal-search" onSubmit={(event) => {
          event.preventDefault()
          const data = new FormData(event.currentTarget)
          const id = String(data.get('id') ?? '').trim()
          if (id) {
            location.hash = route('operations', { id })
            return
          }
          const params = new URLSearchParams()
          for (const key of ['bucketId', 'key', 'regionId']) {
            const value = String(data.get(key) ?? '').trim()
            if (value) params.set(key, value)
          }
          const next = params.toString()
          if (next === query) results.retry()
          else setQuery(next)
        }}>
          <div className="journal-search-bar">
            <div className="catalog-search">
              <Icon name="search" size={17} />
              <input aria-label={t('Идентификатор операции')} name="id" type="search" autoComplete="off"
                spellCheck={false} placeholder={t('Идентификатор операции')} />
            </div>
            <button type="button" className="quiet-action filter-toggle" aria-expanded={filtersOpen}
              aria-controls="journal-filters" onClick={() => setFiltersOpen(!filtersOpen)}>
              <Icon name="sliders" size={16} />{t('Фильтры')}{filterCount > 0 && <span> · {filterCount.toLocaleString(locale)}</span>}
            </button>
            <button type="submit">{t('Найти')}</button>
          </div>
          <div id="journal-filters" hidden={!filtersOpen}>
            <div className="field-grid">
              {[['bucketId', t('Идентификатор бакета')], ['key', t('Ключ объекта')], ['regionId', t('Регион')]].map(([name, title]) => (
                <label key={name}>{title}<input name={name} autoComplete="off" spellCheck={false} /></label>
              ))}
            </div>
          </div>
          {filterCount > 0 && <button className="link-button" type="reset" onClick={() => setQuery('')}>{t('Сбросить фильтры')}</button>}
        </form>
        {results.state.mode === 'ready' && (results.state.value.items.length ? (
          <div className="catalog-table-shell">
            <table className="journal-table">
              <thead><tr><th scope="col">{t('Операция')}</th><th scope="col">{t('Состояние')}</th></tr></thead>
              <tbody>
                {results.state.value.items.map((entry) => (
                  <tr key={entry.id}>
                    <td>
                      <a className="journal-entry" href={route('operations', { id: entry.id })}>
                        <span className="journal-entry-symbol"><Icon name={
                          ['GRANT', 'REVOKE', 'MODE'].includes(entry.reason ?? '') ? 'shield'
                          : ['FIRST_PUBLICATION', 'CREATE', 'REPLACE', 'DELETE'].includes(entry.reason ?? '') ? 'file' : 'layers'
                        } size={18} /></span>
                        <span><strong>{entry.reason ? label(entry.reason, locale) : t('Операция')}</strong><code>{entry.id}</code></span>
                      </a>
                    </td>
                    <td><StatusBadge value={entry.status} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <EmptyList kind={filterCount ? 'search' : 'activity'} title={t('Операций не найдено.')}
            hint={filterCount ? t('Измените условия поиска или сбросьте фильтры.') : t('Здесь появятся операции с объектами, размещением и доступом.')} />
        ))}
      </section>
    </>
  )
}
