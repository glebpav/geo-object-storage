import { accessToken } from '../auth/session'

const control = new URL(import.meta.env.VITE_CONTROL_URL ?? 'https://localhost:18443')

export class ApiError extends Error {
  constructor(readonly status: number) {
    super(
      status === 403
        ? 'Для этого действия недостаточно прав.'
        : status === 404
          ? 'Запись не найдена.'
          : status === 409
            ? 'Объект изменился. Откройте его заново.'
            : status === 401
              ? 'Сеанс завершён. Войдите снова.'
              : 'Сервис временно недоступен. Повторите запрос.',
    )
  }
}

export async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const target = new URL(path, control)
  if (target.origin !== control.origin) throw new Error('Неизвестный адрес API.')
  let bearer = await accessToken('geo-storage')
  const send = () =>
    fetch(target, {
      ...options,
      credentials: 'omit',
      redirect: 'error',
      cache: 'no-store',
      headers: {
        ...(options.body ? { 'Content-Type': 'application/json' } : {}),
        Authorization: 'Bearer ' + bearer,
      },
    })
  let response = await send()
  if (response.status === 401) {
    bearer = await accessToken('geo-storage', true)
    response = await send()
  }
  if (!response.ok) throw new ApiError(response.status)
  const text = await response.text()
  return text ? (JSON.parse(text) as T) : (undefined as T)
}

export type ConsoleAccess = {
  createBuckets: boolean
  managePolicies: boolean
  manageRegions: boolean
  manageAccounts: boolean
  bucket: {
    listObjects: boolean
    readObjects: boolean
    shareObjects: boolean
    viewPlacement: boolean
    manageAccess: boolean
  }
}
export type Bucket = { id: string; name: string }
export type ObjectRow = { key: string; revisionId: string; sourceSize: number; publishedAt: string }
export type Metadata = ObjectRow & { contentType: string; checksum: string }
export type StorageClass = { id: string; name: string; minReplicas: number; maxReplicas: number }
export type Job = {
  jobId: string
  reason: string
  status: string
  configVersion: number
  demandSource?: string
  operationId?: string
}
export type Placement = {
  revisionId: string
  classId: string
  canAssign: boolean
  minReplicas: number
  replicas: { regionId: string; profile: string }[]
  targetRegions: string[]
  jobs: Job[]
}
export type Operation = {
  id: string
  status: string
  initiator?: string
  reason?: string
  steps: { id: string; regionId: string; status: string; kind: string }[]
  awaitingRegions: string[]
}
type Page<T> = { items: T[]; nextCursor?: string }
const bucketPath = (id: string) => '/v1/buckets/' + encodeURIComponent(id)
const query = (values: Record<string, string>) => new URLSearchParams(values).toString()
export const api = {
  access: (bucket: string, signal: AbortSignal) =>
    request<ConsoleAccess>('/v1/console/access' + (bucket ? '?bucketId=' + encodeURIComponent(bucket) : ''), {
      signal,
    }),
  buckets: (signal: AbortSignal) => request<Page<Bucket>>('/v1/buckets', { signal }),
  objects: (id: string, prefix: string, cursor: string, signal: AbortSignal) =>
    request<Page<ObjectRow>>(
      bucketPath(id) + '/objects?' + query({ prefix, ...(cursor ? { cursor } : {}), limit: '40' }),
      { signal },
    ),
  metadata: (id: string, key: string, signal: AbortSignal) =>
    request<Metadata>(bucketPath(id) + '/metadata?' + query({ key }), { signal }),
  placement: (id: string, key: string, signal: AbortSignal) =>
    request<Placement>(bucketPath(id) + '/placement?' + query({ key }), { signal }),
  classes: (signal: AbortSignal) => request<Page<StorageClass>>('/v1/storage-classes', { signal }),
  assign: (id: string, key: string, expectedRevision: string, classId: string) =>
    request<void>(bucketPath(id) + '/storage-class?' + query({ key }), {
      method: 'PUT',
      body: JSON.stringify({ expectedRevision, classId }),
    }),
  operation: (id: string, signal: AbortSignal) =>
    request<Operation>('/v1/admin/operations/' + encodeURIComponent(id), { signal }),
}
