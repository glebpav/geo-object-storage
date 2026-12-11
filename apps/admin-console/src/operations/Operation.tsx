import { useCallback } from 'react'
import { Icon } from '../layout/Icon'
import { route } from '../layout/Navigation'
import { StatusBadge } from '../layout/WorkspaceList'
import { api } from '../api/control'
import type { Operation } from '../api/control'
import { label, pending, Result, useResource } from '../layout/Resource'

const isActive = (data: Operation) => pending(data.status)

export function OperationCard({ id }: { id: string }) {
  const load = useCallback((signal: AbortSignal) => api.operation(id, signal), [id])
  const operation = useResource(load, isActive)
  return (
    <>
<a className="crumb" href={route('operations')}><Icon name="arrowLeft" size={15} />Журнал операций</a>
      <header className="catalog-title">
        <div><h1>Операция</h1><p className="catalog-id"><Icon name="activity" size={15} /><code>{id}</code></p></div>
      </header>
      <Result resource={operation}>
        {(data) => (
          <>
            <dl className="facts">
              <dt>Состояние</dt>
              <dd aria-live="polite"><StatusBadge value={data.status} /></dd>
              {data.initiator && (
                <>
                  <dt>Инициатор</dt>
                  <dd>{data.initiator}</dd>
                </>
              )}
              {data.reason && (
                <>
                  <dt>Причина</dt>
                  <dd>{label(data.reason)}</dd>
                </>
              )}
              {data.awaitingRegions?.length > 0 && (
                <>
                  <dt>Ждём регионы</dt>
                  <dd>{data.awaitingRegions.join(', ')}</dd>
                </>
              )}
            </dl>
            {data.steps?.length > 0 && (
              <>
                <h2>Шаги</h2>
                <div className="rows">
                  {data.steps.map((step) => (
                    <div className="row" key={step.id}>
                      <strong className="object-entry"><Icon name="server" size={16} />Регион {step.regionId}</strong>
                      <span>
                        {label(step.kind)} · <StatusBadge value={step.status} />
                      </span>
                    </div>
                  ))}
                </div>
              </>
            )}
          </>
        )}
      </Result>
    </>
  )
}
