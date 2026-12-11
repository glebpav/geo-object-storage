import { useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import type { ConsoleAccess } from '../api/control'

export const sections = {
  buckets: 'Бакеты',
  policies: 'Политики хранения',
  regions: 'Регионы',
  accounts: 'Сервисные аккаунты',
  operations: 'Операции',
}
export type Section = keyof typeof sections
export const allowedSections = (access: ConsoleAccess): Section[] => [
  'buckets',
  ...(access.managePolicies ? ['policies' as const] : []),
  ...(access.manageRegions ? ['regions' as const] : []),
  ...(access.manageAccounts ? ['accounts' as const] : []),
  'operations',
]
export function route(section: Section, params: Record<string, string> = {}) {
  return '#' + new URLSearchParams({ section, ...params }).toString()
}
export function useRoute() {
  const [hash, setHash] = useState(location.hash)
  useEffect(() => {
    const changed = () => setHash(location.hash)
    window.addEventListener('hashchange', changed)
    return () => window.removeEventListener('hashchange', changed)
  }, [])
  const params = new URLSearchParams(hash.slice(1))
  const key = params.get('section')
  const section: Section = key && Object.hasOwn(sections, key) ? (key as Section) : 'buckets'
  return { section, params, hash }
}

export function Frame({
  children,
  section,
  visibleSections,
  logout,
}: {
  children: ReactNode
  section: Section
  visibleSections: Section[]
  logout: () => void
}) {
  const [collapsed, setCollapsed] = useState(localStorage.getItem('geo.console.collapse') === 'yes')
  const [theme, setTheme] = useState(localStorage.getItem('geo.console.theme') ?? 'auto')
  const [open, setOpen] = useState(false)
  const menu = useRef<HTMLButtonElement>(null)
  const nav = useRef<HTMLElement>(null)
  const firstLink = useRef<HTMLAnchorElement>(null)
  useEffect(() => {
    document.documentElement.dataset.theme = theme
    localStorage.setItem('geo.console.theme', theme)
  }, [theme])
  useEffect(() => {
    localStorage.setItem('geo.console.collapse', collapsed ? 'yes' : 'no')
  }, [collapsed])
  useEffect(() => {
    if (!open) return
    firstLink.current?.focus()
    function keydown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setOpen(false)
        menu.current?.focus()
      }
    }
    document.addEventListener('keydown', keydown)
    return () => document.removeEventListener('keydown', keydown)
  }, [open])
  const close = () => {
    setOpen(false)
    menu.current?.focus()
  }
  return (
    <div className={'frame' + (collapsed ? ' collapsed' : '') + (open ? ' menu-open' : '')}>
      <a
        className="skip"
        href="#content"
        onClick={(event) => {
          event.preventDefault()
          document.getElementById('content')?.focus()
        }}
      >
        К содержимому
      </a>
      <header className="mobile-bar">
        <button ref={menu} aria-expanded={open} aria-controls="sidebar" onClick={() => setOpen(!open)}>
          Меню
        </button>
        <strong>Хранилище</strong>
      </header>
      {open && <button aria-label="Закрыть меню" className="scrim" onClick={close} />}
      <aside id="sidebar" ref={nav} aria-label="Навигация">
        <div className="brand">
          <span className="brand-mark" aria-hidden="true">
            G
          </span>
          <strong>Хранилище</strong>
        </div>
        <nav aria-label="Разделы консоли">
          {visibleSections.map((id, index) => (
            <a
              key={id}
              href={route(id)}
              title={sections[id]}
              aria-label={sections[id]}
              aria-current={section === id ? 'page' : undefined}
              ref={index === 0 ? firstLink : undefined}
              onClick={() => {
                if (open) close()
              }}
            >
              <span className="nav-icon" aria-hidden="true">
                {{ buckets: '▤', policies: '≋', regions: '◎', accounts: '♙', operations: '↔' }[id]}
              </span>
              <span>{sections[id]}</span>
            </a>
          ))}
        </nav>
        <div className="preferences">
          <label title="Тема">
            <span>Тема</span>
            <select aria-label="Тема" value={theme} onChange={(e) => setTheme(e.target.value)}>
              <option value="auto">Системная</option>
              <option value="light">Светлая</option>
              <option value="dark">Тёмная</option>
            </select>
          </label>
          <button onClick={logout} title="Выйти" aria-label="Выйти">
            <span aria-hidden="true">↗</span>
            <span>Выйти</span>
          </button>
          <button
            className="collapse-toggle"
            aria-expanded={!collapsed}
            aria-controls="sidebar"
            aria-label={collapsed ? 'Развернуть панель' : 'Свернуть панель'}
            onClick={() => setCollapsed(!collapsed)}
          >
            <span aria-hidden="true">{collapsed ? '»' : '«'}</span>
            <span>Свернуть</span>
          </button>
        </div>
      </aside>
      <main id="content" tabIndex={-1} className="workspace">
        {children}
      </main>
    </div>
  )
}
