import { useCallback } from 'react'
import { api } from '../api/control'
import type { Operation } from '../api/control'
import { label, pending, Result, status, useResource } from '../layout/Resource'

const isActive = (data: Operation) => pending(data.status)

export function OperationCard({ id }: { id: string }) {
  const load = useCallback((signal: AbortSignal) => api.operation(id, signal), [id])
  const operation = useResource(load, isActive)
  return (
    <>
      <h1>Операция</h1>
      <p className="revision">
        <code>{id}</code>
      </p>
      <Result resource={operation}>
        {(data) => (
          <>
            <dl className="facts">
              <dt>Состояние</dt>
              <dd aria-live="polite">{status(data.status)}</dd>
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
                      <strong>Регион {step.regionId}</strong>
                      <span>
                        {label(step.kind)} · {status(step.status)}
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
