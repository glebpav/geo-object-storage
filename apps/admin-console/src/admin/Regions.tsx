import { useCallback, useState } from 'react'
import { administration } from '../api/administration'
import type { Issued } from '../api/administration'
import { Result, useResource } from '../layout/Resource'
import { IssueCredential, Secret } from './Accounts'
import { RouteSettings } from './RouteSettings'

const states: Record<string, string> = {
  JOINING: 'Синхронизация',
  SERVING: 'Обслуживает запросы',
  RECOVERING: 'Восстановление',
}
export function Regions() {
  const regions = useResource(administration.regions)
  const [region, setRegion] = useState('')
  const [instance, setInstance] = useState('')
  const [peer, setPeer] = useState('')
  const [endpoint, setEndpoint] = useState('')
  const [request, setRequest] = useState(() => crypto.randomUUID())
  const [issued, setIssued] = useState<Issued>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [tab, setTab] = useState('regions')
  const knownRegions = regions.state.mode === 'ready' ? regions.state.value.items : []
  const registered = knownRegions.find((item) => item.regionId === region)
  const availablePeers = knownRegions.filter((item) =>
    item.regionId !== region && !registered?.connectedPeers.includes(item.regionId),
  )
  const chosenPeer = availablePeers.some((item) => item.regionId === peer) ? peer : ''
  if (tab === 'routing')
    return (
      <>
        <h1>Регионы</h1>
        <button onClick={() => setTab('regions')}>Вернуться к регионам</button>
        <RouteSettings />
      </>
    )
  return (
    <>
      <h1>Регионы</h1>
      <button onClick={() => setTab('routing')}>Настройки маршрутизации SDK</button>
      <Result resource={regions}>
        {(data) => (
          <div className="rows">
            {data.items.map((r) => (
              <div className="row" key={r.regionId}>
                <div>
                  <strong>Регион {r.regionId}</strong>
                  <p>{r.endpoint}</p>
                  <small>
                    Экземпляров: {r.instances.length} · Ревизия {r.membershipRevision}
                  </small>
                  <p>
                    {r.connectedPeers.length
                      ? 'Сетевые связи модели: ' + r.connectedPeers.join(', ')
                      : 'Сетевые связи модели ещё не заданы'}
                  </p>
                  {r.instances.map((i) => (
                    <details key={i.clientId}>
                      <summary>Экземпляр {i.clientId}</summary>
                      <InstanceCredentials region={r.regionId} clientId={i.clientId} issued={setIssued} />
                    </details>
                  ))}
                </div>
                <span>{states[r.state] ?? r.state}</span>
              </div>
            ))}
          </div>
        )}
      </Result>
      <button onClick={regions.retry}>Обновить состояние</button>
      <h2>Подключить регион</h2>
      <form
        className="toolbar form-grid"
        onChange={() => setRequest(crypto.randomUUID())}
        onSubmit={async (e) => {
          e.preventDefault()
          setBusy(true)
          setError('')
          const form = new FormData(e.currentTarget)
          const capacity = {
            freeBytes: Number(form.get('free')),
            storageCostPerGb: Number(form.get('storage')),
            availability: Number(form.get('availability')),
            cpuCostUnit: Number(form.get('cpu')),
          }
          try {
            const links = chosenPeer ? [{
              peerRegion: chosenPeer,
              outbound: {
                latencyMs: Number(form.get('outLatency')),
                transferCostPerGb: Number(form.get('outPrice')),
              },
              inbound: {
                latencyMs: Number(form.get('inLatency')),
                transferCostPerGb: Number(form.get('inPrice')),
              },
            }] : []
            await administration.registerRegion(region, endpoint, capacity, links)
            regions.retry()
          } catch (failure) {
            setError(failure instanceof Error ? failure.message : 'Регистрация не завершена.')
          } finally {
            setBusy(false)
          }
        }}
      >
        <label>
          Регион
          <input
            name="region"
            required
            autoComplete="off"
            value={region}
            onChange={(e) => setRegion(e.target.value)}
          />
        </label>

        <label>
          Публичный HTTPS-адрес
          <input
            name="endpoint"
            type="url"
            required
            autoComplete="off"
            spellCheck={false}
            value={endpoint}
            onChange={(e) => setEndpoint(e.target.value)}
          />
        </label>
        <fieldset>
          <legend>Исходные параметры нового региона для модели</legend>
          <div className="field-grid">
            <label>
              Свободно, байт
              <input required name="free" type="number" min="1" defaultValue={100000000000} />
            </label>
            <label>
              Цена хранения за ГБ
              <input required name="storage" type="number" min="0" step="any" defaultValue={0.02} />
            </label>
            <label>
              Доступность (0–1)
              <input
                required
                name="availability"
                type="number"
                min="0.000001"
                max="1"
                step="any"
                defaultValue={0.99}
              />
            </label>
            <label>
              Цена CPU
              <input required name="cpu" type="number" min="0" step="any" defaultValue={1} />
            </label>
          </div>
        </fieldset>
        {availablePeers.length > 0 && (
          <fieldset>
            <legend>Сеть для расчёта размещения</legend>
            <label>
              Соседний регион
              <select
                name="peer"
                value={chosenPeer}
                required={!registered?.connectedPeers.length}
                onChange={(e) => setPeer(e.target.value)}
              >
                <option value="">Выберите регион</option>
                {availablePeers.map((item) => (
                  <option key={item.regionId} value={item.regionId}>{item.regionId}</option>
                ))}
              </select>
            </label>
            {chosenPeer && (
              <div className="field-grid" key={region + '/' + chosenPeer}>
                <LinkInputs direction="out" from={region} to={chosenPeer} />
                <LinkInputs direction="in" from={chosenPeer} to={region} />
              </div>
            )}
          </fieldset>
        )}
        <button type="submit" disabled={busy || regions.state.mode !== 'ready'}>
          {registered ? 'Сохранить связи региона' : 'Зарегистрировать регион'}
        </button>
      </form>
      <h2>Зарегистрировать экземпляр</h2>
      <Result resource={regions}>
        {(data) => (
          <form
            className="toolbar"
            onSubmit={async (e) => {
              e.preventDefault()
              setError('')
              setBusy(true)
              try {
                const current = data.items.find((r) => r.regionId === region)
                if (!current) throw new Error('Выберите зарегистрированный регион.')
                setIssued(await administration.enroll(region, request, instance, current.endpoint))
                regions.retry()
              } catch (failure) {
                setError(failure instanceof Error ? failure.message : 'Не удалось выдать реквизиты.')
              } finally {
                setBusy(false)
              }
            }}
          >
            <label>
              Регион экземпляра
              <select
                value={region}
                required
                onChange={(e) => {
                  setRegion(e.target.value)
                  setRequest(crypto.randomUUID())
                }}
              >
                <option value="">Выберите регион</option>
                {data.items.map((r) => (
                  <option key={r.regionId} value={r.regionId}>
                    {r.regionId}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Имя экземпляра
              <input
                value={instance}
                required
                name="instance"
                onChange={(e) => {
                  setInstance(e.target.value)
                  setRequest(crypto.randomUUID())
                }}
              />
            </label>
            <button disabled={busy}>Выдать реквизиты экземпляра</button>
          </form>
        )}
      </Result>
      {error && <p role="alert">{error}</p>}
      {issued && (
        <Secret
          issued={issued}
          key={issued.credentialId ?? issued.clientId}
          close={() => setIssued(undefined)}
        />
      )}
    </>
  )
}

function LinkInputs({ direction, from, to }: { direction: string; from: string; to: string }) {
  return (
    <>
      <label>
        Задержка {from} → {to}, мс
        <input name={direction + 'Latency'} type="number" required min="0" step="any" />
      </label>
      <label>
        Цена передачи {from} → {to} за ГБ
        <input name={direction + 'Price'} type="number" required min="0" step="any" />
      </label>
    </>
  )
}

function InstanceCredentials({
  region,
  clientId,
  issued,
}: {
  region: string
  clientId: string
  issued: (data: Issued) => void
}) {
  const load = useCallback(
    (signal: AbortSignal) => administration.credentials(region, clientId, signal),
    [region, clientId],
  )
  const resource = useResource(load)
  const [error, setError] = useState(''),
    [busy, setBusy] = useState(false)
  async function change(id: string, replace: boolean) {
    if (!confirm(replace ? 'Заменить секрет экземпляра?' : 'Отключить секрет экземпляра?')) return
    setBusy(true)
    setError('')
    try {
      const result = await administration.changeRegionCredential(region, clientId, id, replace)
      if (result) issued(result)
      resource.retry()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Запрос не выполнен.')
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <IssueCredential
        path={
          '/v1/admin/regions/' +
          encodeURIComponent(region) +
          '/instances/' +
          encodeURIComponent(clientId) +
          '/credentials'
        }
        saved={(value) => {
          issued(value)
          resource.retry()
        }}
      />
      <Result resource={resource}>
        {(data) =>
          data.items.map((c) => (
            <div className="actions" key={c.credentialId}>
              <code>{c.credentialId}</code>
              {c.disabled ? (
                'Отключён'
              ) : (
                <>
                  <button disabled={busy} onClick={() => change(c.credentialId, true)}>
                    Заменить секрет
                  </button>
                  <button disabled={busy} onClick={() => change(c.credentialId, false)}>
                    Отключить секрет
                  </button>
                </>
              )}
            </div>
          ))
        }
      </Result>
      {error && <p role="alert">{error}</p>}
    </>
  )
}
