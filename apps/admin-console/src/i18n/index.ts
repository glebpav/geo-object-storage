import { useSyncExternalStore } from 'react'
import { chromeMessages } from './chrome'
import { objectMessages } from './objects'
import { commonMessages } from './common'
import { settingsMessages } from './settings'

export type Locale = 'ru' | 'en'
const english = { ...chromeMessages, ...objectMessages, ...settingsMessages, ...commonMessages }
export type MessageKey = keyof typeof english
const preference = 'geo.console.locale'
const listeners = new Set<() => void>()

function readPreference(): Locale {
  try {
    return localStorage.getItem(preference) === 'en' ? 'en' : 'ru'
  } catch {
    return 'ru'
  }
}

let current = readPreference()
document.documentElement.lang = current

function applyLocale(next: Locale) {
  if (next !== current) {
    current = next
    document.documentElement.lang = next
    listeners.forEach(notify => notify())
  }
}

window.addEventListener('storage', (event) => {
  if (event.storageArea === localStorage && (event.key === preference || event.key === null)) {
    applyLocale(readPreference())
  }
})

export function setLocale(next: Locale) {
  applyLocale(next)
  try {
    localStorage.setItem(preference, next)
  } catch {
    // The current tab still switches languages when browser storage is unavailable.
  }
}

export function getLocale(): Locale {
  return current
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}

type Values = Readonly<Record<string, string | number>>

export function translate(locale: Locale, key: MessageKey, values?: Values) {
  const text = locale === 'en' ? english[key] : key
  return values ? text.replace(/\{(\w+)\}/g, (match, name: string) =>
    Object.hasOwn(values, name) ? String(values[name]) : match) : text
}

/** Handles errors saved before a language switch. Call only for application-owned messages. */
export function localizeMessage(message: string, locale: Locale) {
  return Object.hasOwn(english, message) ? translate(locale, message as MessageKey) : message
}

const translators = {
  ru: (key: MessageKey, values?: Values) => translate('ru', key, values),
  en: (key: MessageKey, values?: Values) => translate('en', key, values),
}

export function useI18n() {
  const locale = useSyncExternalStore(subscribe, getLocale)
  return { locale, setLocale, t: translators[locale] }
}
