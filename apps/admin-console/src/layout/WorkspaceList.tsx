import { Icon } from './Icon'
import { useI18n } from '../i18n'
import { pending, status } from './Resource'
import './workspace-lists.css'

export function EmptyList({ kind, title, hint }: {
  kind: 'bucket' | 'folder' | 'search' | 'activity' | 'user'
  title: string
  hint?: string
}) {
  return (
    <div className="catalog-empty">
      <span className="catalog-empty-symbol"><Icon name={kind} size={25} /></span>
      <strong>{title}</strong>
      {hint && <p>{hint}</p>}
    </div>
  )
}

export function StatusBadge({ value }: { value: string }) {
  const { locale } = useI18n()
  const tone = pending(value) ? 'progress'
    : ['SUCCEEDED', 'COMPLETE', 'COMPLETED', 'DONE', 'READY', 'SCANNED'].includes(value) ? 'success'
    : ['FAILED', 'CONFLICT', 'DEFICIT'].includes(value) ? 'attention' : 'neutral'
  return <span className="catalog-status" data-tone={tone}>{status(value, locale)}</span>
}
