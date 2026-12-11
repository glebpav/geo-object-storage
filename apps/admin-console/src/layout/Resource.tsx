import { useCallback, useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import { ApiError } from '../api/control'
import { Icon } from './Icon'

type Resource<T> = { mode: 'loading' } | { mode: 'ready'; value: T } | { mode: 'error'; message: string }
export function useResource<T>(load: (signal: AbortSignal) => Promise<T>, poll?: (value: T) => boolean) {
  const [state, setState] = useState<Resource<T>>({ mode: 'loading' })
  const [version, setVersion] = useState(0)
  const retry = useCallback(() => setVersion((previous) => previous + 1), [])
  useEffect(() => {
    const controller = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    setState({ mode: 'loading' })
    async function read() {
      try {
        const value = await load(controller.signal)
        if (!controller.signal.aborted) {
          setState({ mode: 'ready', value })
          if (poll?.(value)) timer = setTimeout(read, 2500)
        }
      } catch (error) {
        if (!controller.signal.aborted) {
          setState({
            mode: 'error',
            message:
              error instanceof ApiError
                ? error.message
                : error instanceof Error && !(error instanceof TypeError)
                  ? error.message
                  : 'Не удалось связаться с сервисом.',
          })
        }
      }
    }
    void read()
    return () => {
      controller.abort()
      clearTimeout(timer)
    }
  }, [load, poll, version])
  return { state, retry }
}
export function Result<T>({
  resource,
  children,
}: {
  resource: ReturnType<typeof useResource<T>>
  children: (value: T) => ReactNode
}) {
  const { state, retry } = resource
  if (state.mode === 'loading')
    return <p role="status" className="resource-loading"><span aria-hidden="true" />Загрузка…</p>
  if (state.mode === 'error')
    return (
      <div role="alert" className="resource-error">
        <Icon name="alert" size={20} />
        <div>
          <p>{state.message}</p>
          <button className="link-button" type="button" onClick={retry}>Повторить запрос</button>
        </div>
      </div>
    )
  return children(state.value)
}
export function bytes(size: number) {
  if (size < 1024) return size + ' Б'
  const units = ['КиБ', 'МиБ', 'ГиБ', 'ТиБ']
  let value = size / 1024
  let i = 0
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024
    i++
  }
  return new Intl.NumberFormat('ru', { maximumFractionDigits: 1 }).format(value) + ' ' + units[i]
}
export function date(value?: string) {
  if (!value) return '—'
  const time = new Date(value)
  return Number.isNaN(time.getTime())
    ? '—'
    : new Intl.DateTimeFormat('ru', {
        dateStyle: 'medium',
        timeStyle: 'short',
      }).format(time)
}
export function status(value: string) {
  const labels: Record<string, string> = {
    NEW: 'Создано',
    REGISTERED: 'Зарегистрировано',
    READY: 'Готов',
    ACTIVE: 'Выполняется',
    STALE: 'Устарело',
    DEFICIT: 'Дефицит копий',
    SCANNED: 'Область обработана',
    WAITING: 'Ожидает',
    PENDING: 'Ожидает',
    RUNNING: 'Выполняется',
    IN_PROGRESS: 'Выполняется',
    SUCCEEDED: 'Завершено',
    COMPLETE: 'Завершено',
    COMPLETED: 'Завершено',
    DONE: 'Завершено',
    FAILED: 'Ошибка',
    CONFLICT: 'Конфликт',
    SUPERSEDED: 'Устарело',
    PLANNED: 'Запланировано',
    ACCEPTED: 'Принято',
    QUEUED: 'В очереди',
    CANCELLED: 'Отменено',
    SKIPPED: 'Пропущено',
  }
  return labels[value] ?? value
}
export function pending(value: string) {
  return ['NEW', 'REGISTERED', 'PENDING', 'WAITING', 'RUNNING', 'ACTIVE', 'QUEUED', 'PLANNED', 'IN_PROGRESS', 'ACCEPTED'].includes(
    value,
  )
}

export function label(value: string) {
  const labels: Record<string, string> = {
    FIRST_PUBLICATION: 'Первая публикация',
    CREATE: 'Создание объекта',
    DELETE: 'Удаление объекта',
    REPLACE: 'Замена редакции',
    GRANT: 'Выдача доступа',
    REVOKE: 'Отзыв доступа',
    MODE: 'Изменение режима чтения',
    PLAN_RECONCILIATION: 'Сверка размещения',
    MISSING_REPLICA: 'Потеря копии',
    CLASS_ASSIGNMENT: 'Смена класса хранения',
    CONSTRAINT_VIOLATION: 'Нарушено ограничение класса',
    MANUAL: 'Запрос оператора',
    INTENSITY: 'Изменение частоты чтений',
    GEOGRAPHY: 'Изменение географии спроса',
    IDLE: 'Нет обращений',
    PERIODIC: 'Периодический пересмотр',
    ENVIRONMENT: 'Изменение условий',
    COPY: 'Копирование',
    ACKNOWLEDGE: 'Подтверждение региона',
    RETIRE: 'Удаление старой копии',
    RECOMPRESS: 'Смена сжатия',
    REMOVE: 'Удаление копии',
    TRANSFORM: 'Смена представления',
    CLASS_HISTORY: 'История класса',
    CONFIGURED_PROFILE: 'Заданный профиль',
    UNKNOWN: 'Спрос неизвестен',
  }
  return labels[value] ?? value
}
