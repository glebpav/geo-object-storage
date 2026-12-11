import { request } from './control'

export type Routing = {
  version: number
  fallbackRegion: string
  freshnessMs: number
  minProbePauseMs: number
  probeBytes: number
  probeBudgetBytes: number
  budgetWindowMs: number
}
export type ClassSpec = {
  id: string
  name: string
  version: number
  minReplicas: number
  maxReplicas: number
  allowedRegions: string[]
  demandProfile: Record<string, number>
}
export type Scheduler = { enabled: string[] } & Record<string, number | string[]>
export type Model = {
  parameters: Record<string, number | boolean>
  minHistoryObjectHours: number
  latencySlaMs: number
  availabilityRequirement: number
}
export type Version<T> = { version: number; settings: T }
const json = (method: string, value: unknown) => ({ method, body: JSON.stringify(value) })
export type EvaluationRequest = {
  requestId: string
  status: string
  items: { revisionId: string; status: string; jobId?: string }[]
  nextAfter?: string
}
export const settings = {
  routing: (signal: AbortSignal) => request<Routing>('/v1/admin/routing', { signal }),
  updateRouting: (value: Routing) => request<Routing>('/v1/admin/routing', json('PUT', value)),
  classes: (signal: AbortSignal) => request<{ items: ClassSpec[] }>('/v1/admin/storage-classes', { signal }),
  saveClass: (value: Omit<ClassSpec, 'id' | 'version'> & { id?: string; expectedVersion?: number }) =>
    request<ClassSpec>(
      '/v1/admin/storage-classes' + (value.id ? '/' + encodeURIComponent(value.id) : ''),
      json(value.id ? 'PUT' : 'POST', value),
    ),
  archiveClass: (id: string, version: number) =>
    request<void>('/v1/admin/storage-classes/' + encodeURIComponent(id) + '?expectedVersion=' + version, {
      method: 'DELETE',
    }),
  scheduler: (signal: AbortSignal) => request<Version<Scheduler>>('/v1/policy/scheduler', { signal }),
  saveScheduler: (expectedVersion: number, value: Scheduler) =>
    request<Version<Scheduler>>('/v1/policy/scheduler', json('PUT', { expectedVersion, settings: value })),
  model: (signal: AbortSignal) => request<Version<Model>>('/v1/policy/model', { signal }),
  saveModel: (expectedVersion: number, value: Model) =>
    request<Version<Model>>('/v1/policy/model', json('PUT', { expectedVersion, settings: value })),
  scan: (id: string, after: string, signal: AbortSignal) =>
    request<EvaluationRequest>(
      '/v1/evaluation-requests/' +
        encodeURIComponent(id) +
        (after ? '?after=' + encodeURIComponent(after) : ''),
      { signal },
    ),
  evaluate: (requestId: string, scope: { classId: string } | { revisionId: string }) =>
    request<EvaluationRequest>('/v1/evaluation-requests', json('POST', { requestId, ...scope })),
}
