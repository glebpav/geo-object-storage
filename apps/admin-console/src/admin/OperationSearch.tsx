import { useCallback, useState } from 'react'
import { request } from '../api/control'
import { Icon } from '../layout/Icon'
import { route } from '../layout/Navigation'
import { label, pending, Result, useResource } from '../layout/Resource'
import { EmptyList, StatusBadge } from '../layout/WorkspaceList'

type Entry = { id: string; status: string; reason?: string }

export function OperationSearch() {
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
        <div><h1>Операции</h1><p>История изменений и фоновых задач хранилища.</p></div>
        <button className="quiet-action" type="button" onClick={results.retry}
          disabled={results.state.mode === 'loading'}>
          <Icon name="refresh" size={16} />Обновить
        </button>
      </header>
      <Result resource={results}>
        {({ items }) => (
          <div className="operation-totals" aria-label="Сводка журнала">
            {([
              ['activity', 'В журнале', items.length, 'all'],
              ['clock', 'В работе', items.filter((item) => pending(item.status)).length, 'active'],
              ['check', 'Завершено', items.filter((item) =>
                ['SUCCEEDED', 'DONE', 'COMPLETE', 'COMPLETED'].includes(item.status)).length, 'finished'],
            ] as const).map(([icon, title, count, tone]) => (
              <div className="operation-total" data-tone={tone} key={title}>
                <span className="total-symbol"><Icon name={icon} size={19} /></span>
                <span className="total-caption">{title}</span>
                <strong>{count.toLocaleString('ru')}</strong>
              </div>
            ))}
          </div>
        )}
      </Result>
      <section className="catalog-panel" aria-labelledby="journal-title">
        <header className="catalog-panel-head">
          <div><h2 id="journal-title">Журнал операций</h2><p>До 100 последних записей</p></div>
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
              <input aria-label="Идентификатор операции" name="id" type="search" autoComplete="off"
                spellCheck={false} placeholder="Идентификатор операции" />
            </div>
            <button type="button" className="quiet-action filter-toggle" aria-expanded={filtersOpen}
              aria-controls="journal-filters" onClick={() => setFiltersOpen(!filtersOpen)}>
              <Icon name="sliders" size={16} />Фильтры{filterCount > 0 && <span> · {filterCount}</span>}
            </button>
            <button type="submit">Найти</button>
          </div>
          <div id="journal-filters" hidden={!filtersOpen}>
            <div className="field-grid">
              {[['bucketId', 'Идентификатор бакета'], ['key', 'Ключ объекта'], ['regionId', 'Регион']].map(([name, title]) => (
                <label key={name}>{title}<input name={name} autoComplete="off" spellCheck={false} /></label>
              ))}
            </div>
          </div>
          {filterCount > 0 && <button className="link-button" type="reset" onClick={() => setQuery('')}>Сбросить фильтры</button>}
        </form>
        {results.state.mode === 'ready' && (results.state.value.items.length ? (
          <div className="catalog-table-shell">
            <table className="journal-table">
              <thead><tr><th scope="col">Операция</th><th scope="col">Состояние</th></tr></thead>
              <tbody>
                {results.state.value.items.map((entry) => (
                  <tr key={entry.id}>
                    <td>
                      <a className="journal-entry" href={route('operations', { id: entry.id })}>
                        <span className="journal-entry-symbol"><Icon name={
                          ['GRANT', 'REVOKE', 'MODE'].includes(entry.reason ?? '') ? 'shield'
                          : ['FIRST_PUBLICATION', 'CREATE', 'REPLACE', 'DELETE'].includes(entry.reason ?? '') ? 'file' : 'layers'
                        } size={18} /></span>
                        <span><strong>{entry.reason ? label(entry.reason) : 'Операция'}</strong><code>{entry.id}</code></span>
                      </a>
                    </td>
                    <td><StatusBadge value={entry.status} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <EmptyList kind={filterCount ? 'search' : 'activity'} title="Операций не найдено."
            hint={filterCount ? 'Измените условия поиска или сбросьте фильтры.' : 'Здесь появятся операции с объектами, размещением и доступом.'} />
        ))}
      </section>
    </>
  )
}
