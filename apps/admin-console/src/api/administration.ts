import { request } from './control'

type Items<T> = { items: T[] }
export type Credential = { credentialId: string; disabled: boolean }
export type Account = {
  clientId: string
  subjectId: string
  displayName: string
  kind: string
  audience: string
  credentials: Credential[]
}
export type Issued = {
  clientId: string
  subjectId?: string
  credentialId?: string
  secret?: string
  created: boolean
}
type NetworkEstimate = { latencyMs: number; transferCostPerGb: number }
export type PeerLink = { peerRegion: string; outbound: NetworkEstimate; inbound: NetworkEstimate }

export type Region = {
  regionId: string
  endpoint: string
  state: string
  membershipRevision: number
  connectedPeers: string[]
  instances: { clientId: string; subjectId: string }[]
}
const json = (value: unknown): RequestInit => ({ method: 'POST', body: JSON.stringify(value) })
export const administration = {
  accounts: (signal: AbortSignal) => request<Items<Account>>('/v1/admin/accounts', { signal }),
  register: (registrationId: string, displayName: string) =>
    request<Issued>('/v1/admin/accounts', json({ registrationId, displayName })),
  replace: (client: string, credential: string) =>
    request<Issued>(
      '/v1/admin/accounts/' +
        encodeURIComponent(client) +
        '/credentials/' +
        encodeURIComponent(credential) +
        '/replacement',
      { method: 'POST' },
    ),
  disable: (client: string, credential: string) =>
    request<void>(
      '/v1/admin/accounts/' + encodeURIComponent(client) + '/credentials/' + encodeURIComponent(credential),
      { method: 'DELETE' },
    ),
  registerRegion: (
    regionId: string,
    endpoint: string,
    capacity: { freeBytes: number; storageCostPerGb: number; availability: number; cpuCostUnit: number },
    links: PeerLink[],
  ) => request<void>('/v1/admin/regions', json({ regionId, endpoint, capacity, links })),
  regions: (signal: AbortSignal) => request<Items<Region>>('/v1/admin/regions', { signal }),
  enroll: (
    region: string,
    registrationId: string,
    instanceName: string,
    endpoint: string,
    capacity?: { freeBytes: number; storageCostPerGb: number; availability: number; cpuCostUnit: number },
  ) =>
    request<Issued>(
      '/v1/admin/regions/' + encodeURIComponent(region) + '/instances',
      json({ registrationId, instanceName, endpoint, capacity }),
    ),
  credentials: (region: string, clientId: string, signal: AbortSignal) =>
    request<Items<Credential>>(
      '/v1/admin/regions/' +
        encodeURIComponent(region) +
        '/instances/' +
        encodeURIComponent(clientId) +
        '/credentials',
      { signal },
    ),
  changeRegionCredential: (region: string, clientId: string, credential: string, replace: boolean) =>
    request<Issued | void>(
      '/v1/admin/regions/' +
        encodeURIComponent(region) +
        '/instances/' +
        encodeURIComponent(clientId) +
        '/credentials/' +
        encodeURIComponent(credential) +
        (replace ? '/replacement' : ''),
      { method: replace ? 'POST' : 'DELETE' },
    ),
  createBucket: (name: string, requestId: string) =>
    request<{ id: string; name: string }>('/v1/buckets', json({ name, requestId })),
  async grant(bucket: string, subject: string, role: string) {
    const resource =
      '/v1/buckets/' + encodeURIComponent(bucket) + '/grants/' + encodeURIComponent(subject) + '/' + encodeURIComponent(role)
    const pending = 'geo.console.pendingGrant.v1:' + resource
    const requestId = sessionStorage.getItem(pending) ?? crypto.randomUUID()
    sessionStorage.setItem(pending, requestId)
    const result = await request<{ revision: number }>(resource + '?requestId=' + requestId, { method: 'PUT' })
    if (sessionStorage.getItem(pending) === requestId) sessionStorage.removeItem(pending)
    return result
  },
}
