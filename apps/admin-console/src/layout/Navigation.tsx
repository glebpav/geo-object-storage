import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import type { ConsoleAccess } from '../api/control'
import { useI18n } from '../i18n'
import { Icon } from './Icon'

export const sections = {
  buckets: 'Бакеты',
  policies: 'Политики хранения',
  regions: 'Регионы',
  accounts: 'Сервисные аккаунты',
  operations: 'Операции',
} as const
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

const sectionIcons = {
  buckets: 'bucket',
  policies: 'layers',
  regions: 'globe',
  accounts: 'user',
  operations: 'activity',
} as const

const navigationGroups = [
  { label: 'Хранилище', items: ['buckets', 'policies', 'regions'] },
  { label: 'Управление', items: ['accounts', 'operations'] },
] as const

export function Brand() {
  const { t } = useI18n()
  return (
    <div className="console-brand">
      <img width="42" height="42" src="/geo-storage.svg" alt="" />
      <div className="brand-name">
        <strong lang="en" translate="no">Geo Storage</strong>
        <span>{t('Консоль управления')}</span>
      </div>
    </div>
  )
}

export function LanguageControl() {
  const { locale, setLocale, t } = useI18n()
  return (
    <label className="preference-control" title={t('Язык')}>
      <Icon name="globe" size={17} />
      <select
        name="language"
        aria-label={t('Язык')}
        value={locale}
        onChange={(event) => setLocale(event.target.value === 'en' ? 'en' : 'ru')}
      >
        <option value="ru" lang="ru">Русский</option>
        <option value="en" lang="en">English</option>
      </select>
      <Icon name="chevronDown" size={12} className="preference-chevron" />
    </label>
  )
}

function ThemeControl() {
  const { t } = useI18n()
  const [theme, setTheme] = useState(() => document.documentElement.dataset.theme ?? 'auto')
  return (
    <label className="preference-control theme-control" title={t('Тема оформления')}>
      <Icon name="appearance" size={17} />
      <select
        name="theme"
        aria-label={t('Тема')}
        value={theme}
        onChange={(event) => {
          const value = event.target.value
          setTheme(value)
          document.documentElement.dataset.theme = value
          localStorage.setItem('geo.console.theme', value)
        }}
      >
        <option value="auto">{t('Системная')}</option>
        <option value="light">{t('Светлая')}</option>
        <option value="dark">{t('Тёмная')}</option>
      </select>
      <Icon name="chevronDown" size={12} className="preference-chevron" />
    </label>
  )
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
  const { t } = useI18n()
  const [collapsed, setCollapsed] = useState(() => localStorage.getItem('geo.console.collapse') === 'yes')
  const [open, setOpen] = useState(false)
  const menu = useRef<HTMLButtonElement>(null)
  const dismiss = useRef<HTMLButtonElement>(null)
  const firstLink = useRef<HTMLAnchorElement>(null)
  const sidebar = useRef<HTMLElement>(null)

  const restoreFocus = useRef(false)
  function closeMenu() {
    restoreFocus.current = true
    setOpen(false)
  }

  useLayoutEffect(() => {
    if (!open && restoreFocus.current) {
      restoreFocus.current = false
      menu.current?.focus()
    }
  }, [open])

  useEffect(() => {
    document.title = t(sections[section]) + ' · Geo Storage'
  }, [section, t])

  useEffect(() => {
    if (!open) return
    const initialControl = firstLink.current ?? dismiss.current
    initialControl?.focus()
    const wideScreen = window.matchMedia('(min-width: 761px)')
    function resize() {
      if (wideScreen.matches) setOpen(false)
    }
    wideScreen.addEventListener('change', resize)
    function keydown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        event.preventDefault()
        closeMenu()
      } else if (event.key === 'Tab') {
        const controls = sidebar.current?.querySelectorAll<HTMLElement>('button, a[href]')
        if (!controls?.length) return
        const first = controls[0]
        const last = controls[controls.length - 1]
        if (event.shiftKey && document.activeElement === first) {
          event.preventDefault()
          last.focus()
        } else if (!event.shiftKey && document.activeElement === last) {
          event.preventDefault()
          first.focus()
        }
      }
    }
    document.addEventListener('keydown', keydown)
    return () => {
      wideScreen.removeEventListener('change', resize)
      document.removeEventListener('keydown', keydown)
    }
  }, [open])

  return (
    <div className={'frame' + (collapsed ? ' collapsed' : '') + (open ? ' menu-open' : '')}>
      <a
        className="skip"
        href="#content"
        inert={open}
        onClick={(event) => {
          event.preventDefault()
          const content = document.getElementById('content')
          content?.classList.add('skip-target')
          content?.focus()
        }}
      >
        {t('К содержимому')}
      </a>
      {open && <div aria-hidden="true" className="menu-scrim" onClick={closeMenu} />}
      <aside
        id="sidebar"
        className="console-sidebar"
        ref={sidebar}
        role={open ? 'dialog' : undefined}
        aria-modal={open || undefined}
        aria-label={t('Навигация')}
      >
        <div className="sidebar-heading">
          <Brand />
          <button
            type="button"
            ref={dismiss}
            className="chrome-button drawer-close"
            aria-label={t('Закрыть меню')}
            onClick={closeMenu}
          >
            <Icon name="close" size={19} />
          </button>
        </div>
        <nav className="sidebar-navigation" aria-label={t('Разделы консоли')}>
          {navigationGroups.map(({ label, items }) => {
            const allowed = items.filter((item) => visibleSections.includes(item))
            if (!allowed.length) return null
            return (
              <div className="sidebar-group" key={label}>
                <span className="sidebar-caption">{t(label)}</span>
                {allowed.map((id) => (
                  <a
                    className="sidebar-link"
                    key={id}
                    href={route(id)}
                    title={t(sections[id])}
                    aria-label={t(sections[id])}
                    aria-current={section === id ? 'page' : undefined}
                    ref={id === visibleSections[0] ? firstLink : undefined}
                    onClick={() => { if (open) closeMenu() }}
                  >
                    <Icon name={sectionIcons[id]} size={19} />
                    <span className="sidebar-label">{t(sections[id])}</span>
                  </a>
                ))}
              </div>
            )
          })}
        </nav>
        <footer className="sidebar-footer">
          <button type="button" onClick={logout} title={t('Выйти')} aria-label={t('Выйти')} className="session-exit">
            <Icon name="logout" size={18} />
            <span className="sidebar-label">{t('Выйти')}</span>
          </button>
        </footer>
      </aside>
      <div className="console-main" inert={open}>
        <header className="console-toolbar">
          <div className="toolbar-location">
            <button
              type="button"
              className="chrome-button desktop-toggle"
              aria-expanded={!collapsed}
              aria-controls="sidebar"
              aria-label={t(collapsed ? 'Развернуть панель' : 'Свернуть панель')}
              title={t(collapsed ? 'Развернуть панель' : 'Свернуть панель')}
              onClick={() => {
                setCollapsed(!collapsed)
                localStorage.setItem('geo.console.collapse', collapsed ? 'no' : 'yes')
              }}
            >
              <Icon name="sidebar" size={21} />
            </button>
            <button
              type="button"
              className="chrome-button mobile-menu"
              ref={menu}
              aria-expanded={open}
              aria-controls="sidebar"
              aria-label={t('Меню')}
              title={t('Меню')}
              onClick={() => setOpen(true)}
            >
              <Icon name="sidebar" size={22} />
            </button>
            <span className="toolbar-divider" aria-hidden="true" />
            <span className="workspace-path">
              <span>{t('Консоль')}</span>
              <Icon name="chevronRight" size={13} />
              <strong>{t(sections[section])}</strong>
            </span>
          </div>
          <div className="toolbar-preferences">
            <LanguageControl />
            <ThemeControl />
          </div>
        </header>
        <main id="content" tabIndex={-1} className="workspace" onBlur={(event) => event.currentTarget.classList.remove('skip-target')}>
          {children}
        </main>
      </div>
    </div>
  )
}
