import { useCallback, useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import { ApiError } from '../api/control'
import { getLocale, localizeMessage, translate, useI18n } from '../i18n'
import type { Locale, MessageKey } from '../i18n'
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
  const { locale, t } = useI18n()
  if (state.mode === 'loading')
    return <p role="status" className="resource-loading"><span aria-hidden="true" />{t('Загрузка…')}</p>
  if (state.mode === 'error')
    return (
      <div role="alert" className="resource-error">
        <Icon name="alert" size={20} />
        <div>
          <p>{localizeMessage(state.message, locale)}</p>
          <button className="link-button" type="button" onClick={retry}>{t('Повторить запрос')}</button>
        </div>
      </div>
    )
  return children(state.value)
}
export function bytes(size: number, locale: Locale = getLocale()) {
  const units = locale === 'en' ? ['B', 'KiB', 'MiB', 'GiB', 'TiB'] : ['Б', 'КиБ', 'МиБ', 'ГиБ', 'ТиБ']
  let value = size
  let i = 0
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024
    i++
  }
  return new Intl.NumberFormat(locale, { maximumFractionDigits: 1 }).format(value) + ' ' + units[i]
}
export function date(value?: string, locale: Locale = getLocale()) {
  if (!value) return '—'
  const time = new Date(value)
  return Number.isNaN(time.getTime())
    ? '—'
    : new Intl.DateTimeFormat(locale, {
        dateStyle: 'medium',
        timeStyle: 'short',
      }).format(time)
}
const statusLabels: Readonly<Record<string, MessageKey>> = {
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
  SUPERSEDED: 'Замещено',
  PLANNED: 'Запланировано',
  ACCEPTED: 'Принято',
  QUEUED: 'В очереди',
  CANCELLED: 'Отменено',
  SKIPPED: 'Пропущено',
}
export function status(value: string, locale: Locale = getLocale()) {
  return Object.hasOwn(statusLabels, value) ? translate(locale, statusLabels[value]) : value
}
export function pending(value: string) {
  return ['NEW', 'REGISTERED', 'PENDING', 'WAITING', 'RUNNING', 'ACTIVE', 'QUEUED', 'PLANNED', 'IN_PROGRESS', 'ACCEPTED'].includes(
    value,
  )
}

const actionLabels: Readonly<Record<string, MessageKey>> = {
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
export function label(value: string, locale: Locale = getLocale()) {
  return Object.hasOwn(actionLabels, value) ? translate(locale, actionLabels[value]) : value
}
