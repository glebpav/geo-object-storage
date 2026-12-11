import { localizeMessage, useI18n } from '../i18n'
import { useCallback, useState } from 'react'
import { administration } from '../api/administration'
import type { Issued, Region } from '../api/administration'
import { Result, useResource } from '../layout/Resource'
import { IssueCredential, Secret } from './Accounts'
import { RouteSettings } from './RouteSettings'
import { Icon } from '../layout/Icon'
import './settings.css'

const states = {
  JOINING: 'Синхронизация',
  SERVING: 'Обслуживает запросы',
  RECOVERING: 'Восстановление',
} as const
export function Regions() {
  const { t, locale } = useI18n()
  const regions = useResource(administration.regions)
  const [region, setRegion] = useState('')
  const [instanceRegion, setInstanceRegion] = useState('')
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
  const availablePeers = knownRegions.filter(
    (item) => item.regionId !== region && !registered?.connectedPeers.includes(item.regionId),
  )
  const chosenPeer = availablePeers.some((item) => item.regionId === peer) ? peer : ''
  if (tab === 'routing')
    return (
      <>
        <h1>{t('Регионы')}</h1>
        <button className="settings-back" onClick={() => setTab('regions')}>
          <Icon name="arrowLeft" /> {t('Вернуться к регионам')}
        </button>
        <RouteSettings />
      </>
    )
  return (
    <>
      <div className="settings-page-heading">
        <h1>{t('Регионы')}</h1>
        <button onClick={() => setTab('routing')}>
          <Icon name="sliders" /> {t('Настройки маршрутизации SDK')}
        </button>
      </div>
      <div className="settings-heading">
        <h2>{t('Региональные сервисы')}</h2>
        <button onClick={regions.retry}>
          <Icon name="refresh" /> {t('Обновить состояние')}
        </button>
      </div>
      <Result resource={regions}>
        {({ items }) =>
          items.length ? (
            <div className="settings-region-grid">
              {items.map((item) => (
                <RegionCard key={item.regionId} region={item} issued={setIssued} />
              ))}
            </div>
          ) : (
            <p className="settings-empty">
              <Icon name="globe" /> {t('Нет зарегистрированных регионов.')}
            </p>
          )
        }
      </Result>
      <form
        className="settings-card settings-form"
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
            const links = chosenPeer
              ? [
                  {
                    peerRegion: chosenPeer,
                    outbound: {
                      latencyMs: Number(form.get('outLatency')),
                      transferCostPerGb: Number(form.get('outPrice')),
                    },
                    inbound: {
                      latencyMs: Number(form.get('inLatency')),
                      transferCostPerGb: Number(form.get('inPrice')),
                    },
                  },
                ]
              : []
            await administration.registerRegion(region, endpoint, capacity, links)
            setInstanceRegion(region)
            setRequest(crypto.randomUUID())
            regions.retry()
          } catch (failure) {
            setError(failure instanceof Error ? failure.message : 'Регистрация не завершена.')
          } finally {
            setBusy(false)
          }
        }}
      >
        <h2>{t('Подключить регион')}</h2>
        <div className="field-grid">
          <label>
            {t('Регион')}
            <input
              name="region"
              required
              autoComplete="off"
              value={region}
              onChange={(e) => setRegion(e.target.value)}
            />
          </label>

          <label>
            {t('Публичный HTTPS-адрес')}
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
        </div>
        <fieldset>
          <legend>{t('Исходные параметры нового региона для модели')}</legend>
          <div className="field-grid">
            <label>
              {t('Свободно, байт')}
              <input required name="free" type="number" min="1" defaultValue={100000000000} />
            </label>
            <label>
              {t('Цена хранения за ГБ')}
              <input required name="storage" type="number" min="0" step="any" defaultValue={0.02} />
            </label>
            <label>
              {t('Доступность (0–1)')}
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
              {t('Цена CPU')}
              <input required name="cpu" type="number" min="0" step="any" defaultValue={1} />
            </label>
          </div>
        </fieldset>
        {availablePeers.length > 0 && (
          <fieldset>
            <legend>{t('Сеть для расчёта размещения')}</legend>
            <label>
              {t('Соседний регион')}
              <select
                name="peer"
                value={chosenPeer}
                required={!registered?.connectedPeers.length}
                onChange={(e) => setPeer(e.target.value)}
              >
                <option value="">{t('Выберите регион')}</option>
                {availablePeers.map((item) => (
                  <option key={item.regionId} value={item.regionId}>
                    {item.regionId}
                  </option>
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
        <button className="primary" type="submit" disabled={busy || regions.state.mode !== 'ready'}>
          {t(registered ? 'Сохранить связи региона' : 'Зарегистрировать регион')}
        </button>
      </form>
      <Result resource={regions}>
        {(data) => (
          <form
            className="settings-card settings-form"
            onSubmit={async (e) => {
              e.preventDefault()
              setError('')
              setBusy(true)
              try {
                const current = data.items.find((r) => r.regionId === instanceRegion)
                if (!current) throw new Error('Выберите зарегистрированный регион.')
                setIssued(await administration.enroll(instanceRegion, request, instance, current.endpoint))
                regions.retry()
              } catch (failure) {
                setError(failure instanceof Error ? failure.message : 'Не удалось выдать реквизиты.')
              } finally {
                setBusy(false)
              }
            }}
          >
            <h2>{t('Зарегистрировать экземпляр')}</h2>
            <div className="field-grid">
              <label>
                {t('Регион экземпляра')}
                <select
                  value={instanceRegion}
                  required
                  onChange={(e) => {
                    setInstanceRegion(e.target.value)
                    setRequest(crypto.randomUUID())
                  }}
                >
                  <option value="">{t('Выберите регион')}</option>
                  {data.items.map((r) => (
                    <option key={r.regionId} value={r.regionId}>
                      {r.regionId}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                {t('Имя экземпляра')}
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
            </div>
            <button disabled={busy}>{t('Выдать реквизиты экземпляра')}</button>
          </form>
        )}
      </Result>
      {error && <p role="alert">{localizeMessage(error, locale)}</p>}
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

function RegionCard({ region, issued }: { region: Region; issued: (data: Issued) => void }) {
  const { t } = useI18n()
  const [expanded, setExpanded] = useState('')
  return (
    <article className="settings-region">
      <header>
        <span className="settings-symbol">
          <Icon name="globe" />
        </span>
        <h3>{t('Регион {region}', { region: region.regionId })}</h3>
      </header>
      <span className="settings-state" data-state={region.state}>
        {Object.hasOwn(states, region.state)
          ? t(states[region.state as keyof typeof states])
          : region.state}
      </span>
      <p className="settings-endpoint">{region.endpoint}</p>
      <dl>
        <div>
          <dt>{t('Сетевые связи')}</dt>
          <dd>{region.connectedPeers.join(', ') || t('Не заданы')}</dd>
        </div>
        <div>
          <dt>{t('Ревизия региона')}</dt>
          <dd>{region.membershipRevision}</dd>
        </div>
      </dl>
      <div className="settings-instances">
        <h4>
          {t('Экземпляры')} <span>{region.instances.length}</span>
        </h4>
        {region.instances.map((instance) => (
          <div key={instance.clientId}>
            <button
              className="settings-instance-toggle"
              aria-label={t('Экземпляр {instance}', { instance: instance.clientId })}
              aria-expanded={expanded === instance.clientId}
              onClick={() => setExpanded(expanded === instance.clientId ? '' : instance.clientId)}
            >
              <Icon name="server" />
              <span>{instance.clientId}</span>
              <Icon name="chevronRight" />
            </button>
            {expanded === instance.clientId && (
              <InstanceCredentials region={region.regionId} clientId={instance.clientId} issued={issued} />
            )}
          </div>
        ))}
      </div>
    </article>
  )
}

function LinkInputs({ direction, from, to }: { direction: string; from: string; to: string }) {
  const { t } = useI18n()
  return (
    <>
      <label>
        {t('Задержка {from} → {to}, мс', { from, to })}
        <input name={direction + 'Latency'} type="number" required min="0" step="any" />
      </label>
      <label>
        {t('Цена передачи {from} → {to} за ГБ', { from, to })}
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
  const { t, locale } = useI18n()
  const load = useCallback(
    (signal: AbortSignal) => administration.credentials(region, clientId, signal),
    [region, clientId],
  )
  const resource = useResource(load)
  const [error, setError] = useState(''),
    [busy, setBusy] = useState(false)
  async function change(id: string, replace: boolean) {
    if (!confirm(t(replace ? 'Заменить секрет экземпляра?' : 'Отключить секрет экземпляра?'))) return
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
            <div className="settings-credential" key={c.credentialId}>
              <code>{c.credentialId}</code>
              {c.disabled ? (
                t('Отключён')
              ) : (
                <>
                  <button disabled={busy} onClick={() => change(c.credentialId, true)}>
                    {t('Заменить секрет')}
                  </button>
                  <button
                    className="settings-destructive"
                    disabled={busy}
                    onClick={() => change(c.credentialId, false)}
                  >
                    {t('Отключить секрет')}
                  </button>
                </>
              )}
            </div>
          ))
        }
      </Result>
      {error && <p role="alert">{localizeMessage(error, locale)}</p>}
    </>
  )
}
