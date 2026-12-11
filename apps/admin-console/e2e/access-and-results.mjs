/** Isolated UI regression fixtures. All application requests stay on an ephemeral loopback server. */
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright'
import { createServer } from 'vite'

const root = fileURLToPath(new URL('../', import.meta.url))
const server = await createServer({
  root,
  configFile: false,
  define: {
    'import.meta.env.VITE_CONTROL_URL': 'window.location.origin',
    'import.meta.env.VITE_IDENTITY_URL': 'window.location.origin',
  },
  server: { host: '127.0.0.1', port: 0, hmr: false },
})
let browser
try {
  await server.listen()
  const origin = new URL(server.resolvedUrls.local[0]).origin
  browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE })
  const page = await browser.newPage()
  const bucket = randomUUID()
  const revision = randomUUID()
  const job = randomUUID()
  const queuedJob = randomUUID()
  let requestId
  let policyAdmin = false
  let outcomesRead = 0
  let apiRequests = 0
  let failOperations = false
  const namedBucket = { id: randomUUID(), name: 'Бакеты' }
  const unknown = []
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url())
    if (url.origin !== origin) return route.abort()
    const path = url.pathname
    if (path.startsWith('/v1/') || path.startsWith('/oauth2/')) apiRequests++
    if (path === '/oauth2/authorize') {
      const callback = new URL('/callback', origin)
      callback.search = new URLSearchParams({ state: url.searchParams.get('state'), code: 'fixture' })
      return route.fulfill({ status: 302, headers: { location: callback.href } })
    }
    if (path === '/oauth2/token')
      return route.fulfill({
        json: { token_type: 'Bearer', access_token: 'fixture', refresh_token: 'fixture', expires_in: 300 },
      })
    if (!path.startsWith('/v1/')) return route.continue()
    const json = (value) => route.fulfill({ json: value })
    if (path === '/v1/console/access')
      return json({
        createBuckets: policyAdmin,
        manageAccounts: false,
        managePolicies: policyAdmin,
        manageRegions: false,
        bucket: {
          listObjects: true,
          readObjects: true,
          shareObjects: false,
          viewPlacement: false,
          manageAccess: false,
        },
      })
    if (path === '/v1/buckets') return json({ items: [{ id: bucket, name: 'Reports' }, namedBucket] })
    if (path === '/v1/admin/operations') {
      if (failOperations) return route.fulfill({ status: 503 })
      const entries = [
        { id: job, status: 'SUCCEEDED', reason: 'MANUAL' },
        { id: queuedJob, status: 'QUEUED', reason: 'FIRST_PUBLICATION' },
      ]
      return json({ items: url.searchParams.get('regionId') === 'B' ? entries.slice(1) : entries })
    }
    const object = {
      key: 'report.txt',
      revisionId: revision,
      sourceSize: 1536,
      publishedAt: '2026-06-12T12:30:00Z',
    }
    if (path === '/v1/buckets/' + bucket + '/objects') return json({ items: [object] })
    if (path === '/v1/buckets/' + bucket + '/metadata')
      return json({ ...object, checksum: 'abc', contentType: 'text/plain' })
    if (path === '/v1/buckets/' + bucket + '/read-mode') return json({ mode: 'PRIVATE' })
    if (path === '/v1/admin/storage-classes') return json({ items: [] })
    if (path === '/v1/evaluation-requests') {
      const body = route.request().postDataJSON()
      assert.equal(body.revisionId, revision)
      requestId = body.requestId
      return json({ requestId, status: 'PENDING', items: [] })
    }
    if (path === '/v1/evaluation-requests/' + requestId) {
      outcomesRead++
      return json({
        requestId,
        status: 'SCANNED',
        items: [
          {
            revisionId: revision,
            status: outcomesRead === 1 ? 'PENDING' : 'SUCCEEDED',
            jobId: outcomesRead === 1 ? null : job,
          },
        ],
      })
    }
    if (path === '/v1/admin/operations/' + job)
      return json({ id: job, status: 'SUCCEEDED', reason: 'MANUAL', steps: [], awaitingRegions: [] })
    unknown.push(path)
    return route.fulfill({ status: 404 })
  })
  await page.goto(origin)
  const selectLanguage = (currentLabel, value) =>
    page.getByRole('combobox', { name: currentLabel, exact: true }).selectOption(value)
  await page.getByRole('heading', { name: 'Консоль хранилища' }).waitFor()
  await selectLanguage('Язык', 'en')
  await page.reload()
  await page.getByRole('heading', { name: 'Storage console' }).waitFor()
  assert.equal(await page.locator('html').getAttribute('lang'), 'en')
  assert.equal(await page.title(), 'Storage console · Geo Storage')
  await page.getByRole('button', { name: 'Sign in to the console' }).click()
  await page.getByRole('heading', { name: 'Buckets', exact: true }).waitFor()
  await page.getByRole('link', { name: namedBucket.name, exact: true }).waitFor()
  assert.equal(await page.title(), 'Buckets · Geo Storage')
  await selectLanguage('Language', 'ru')
  await page.getByRole('heading', { name: 'Бакеты', exact: true }).waitFor()
  const nav = page.getByRole('navigation', { name: 'Разделы консоли' })
  assert.deepEqual(await nav.getByRole('link').evaluateAll((links) => links.map((a) => a.ariaLabel)), [
    'Бакеты',
    'Операции',
  ])
  assert.equal(await page.getByRole('button', { name: 'Создать бакет' }).count(), 0)
  const themeSelector = page.getByLabel('Тема', { exact: true })
  await page.emulateMedia({ colorScheme: 'dark' })
  await themeSelector.selectOption('auto')
  const darkSystemColor = await page.locator('html').evaluate((el) => getComputedStyle(el).backgroundColor)
  await themeSelector.selectOption('light')
  assert.notEqual(await page.locator('html').evaluate((el) => getComputedStyle(el).backgroundColor), darkSystemColor)
  await themeSelector.selectOption('dark')
  assert.equal(await page.locator('html').evaluate((el) => getComputedStyle(el).backgroundColor), darkSystemColor)
  await page.getByRole('button', { name: 'Свернуть панель' }).press('Enter')
  assert.equal(await nav.getByRole('link', { name: 'Бакеты' }).count(), 1)
  await page.getByRole('button', { name: 'Развернуть панель' }).press('Enter')
  await page.setViewportSize({ width: 320, height: 740 })
  await selectLanguage('Язык', 'en')
  await page.getByRole('button', { name: 'Menu', exact: true }).waitFor()
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  await selectLanguage('Language', 'ru')
  const menu = page.getByRole('button', { name: 'Меню', exact: true })
  await menu.click()
  const drawer = page.getByRole('dialog', { name: 'Навигация' })
  const closeMenu = drawer.getByRole('button', { name: 'Закрыть меню' })
  const logout = drawer.getByRole('button', { name: 'Выйти' })
  assert.equal(await nav.getByRole('link', { name: 'Бакеты' }).evaluate((el) => el === document.activeElement), true)
  await closeMenu.focus()
  await page.keyboard.press('Shift+Tab')
  assert.equal(await logout.evaluate((el) => el === document.activeElement), true)
  await page.keyboard.press('Tab')
  assert.equal(await closeMenu.evaluate((el) => el === document.activeElement), true)
  await page.keyboard.press('Escape')
  assert.equal(await menu.evaluate((el) => el === document.activeElement), true)
  await page.setViewportSize({ width: 1200, height: 850 })
  const bucketSearch = page.getByRole('searchbox', { name: 'Поиск бакетов' })
  await bucketSearch.fill('empty-match')
  await page.getByText('Бакеты не найдены', { exact: true }).waitFor()
  const listRoute = page.url()
  const requestsBeforeSwitch = apiRequests
  await selectLanguage('Язык', 'en')
  await page.getByText('No buckets found', { exact: true }).waitFor()
  assert.equal(await page.getByRole('searchbox', { name: 'Search buckets' }).inputValue(), 'empty-match')
  assert.equal(page.url(), listRoute)
  assert.equal(apiRequests, requestsBeforeSwitch)
  await selectLanguage('Language', 'ru')
  await bucketSearch.fill('reports')
  await page.getByRole('link', { name: 'Reports', exact: true }).click()
  await page.getByRole('link', { name: 'report.txt', exact: true }).click()
  await page.getByRole('button', { name: 'Скачать', exact: true }).waitFor()
  await page.getByText('1,5 КиБ', { exact: true }).waitFor()
  await selectLanguage('Язык', 'en')
  await page.getByRole('button', { name: 'Download', exact: true }).waitFor()
  await page.getByText('1.5 KiB', { exact: true }).waitFor()
  await page.getByText(/Jun 12, 2026/).waitFor()
  await selectLanguage('Language', 'ru')
  assert.equal(await page.getByRole('button', { name: 'Выдать временную ссылку' }).count(), 0)
  assert.equal(await page.getByRole('link', { name: 'Размещение', exact: true }).count(), 0)
  policyAdmin = true
  await nav.getByRole('link', { name: 'Бакеты' }).click()
  const createBucket = page.getByRole('button', { name: 'Создать бакет' })
  await createBucket.click()
  const createDialog = page.getByRole('dialog', { name: 'Новый бакет' })
  await createDialog.getByLabel('Название бакета').fill('unsaved-bucket')
  await page.keyboard.press('Escape')
  assert.equal(await createDialog.isVisible(), false)
  assert.equal(await createBucket.evaluate(button => button === document.activeElement), true)
  await nav.getByRole('link', { name: 'Политики хранения' }).click()
  await page.getByRole('button', { name: 'Ручной пересчёт' }).click()
  await page.getByLabel('Идентификатор', { exact: true }).fill(revision)
  await page.getByRole('button', { name: 'Запустить расчёт' }).click()
  await page.getByRole('link', { name: 'Открыть расчёт' }).click()
  await page.getByRole('heading', { name: 'Операция', exact: true }).waitFor()
  await page.getByText(job, { exact: true }).waitFor()
  await nav.getByRole('link', { name: 'Операции', exact: true }).click()
  const table = page.getByRole('table')
  await table.getByText('Первая публикация').waitFor()
  assert.equal(await table.getByRole('row').count(), 3)
  await page.getByRole('button', { name: 'Фильтры' }).click()
  await page.getByLabel('Регион', { exact: true }).fill('B')
  await page.getByRole('button', { name: 'Найти', exact: true }).click()
  await table.getByText('Запрос оператора').waitFor({ state: 'hidden' })
  await table.getByText('Первая публикация').waitFor()
  assert.equal(await table.getByRole('row').count(), 2)
  await page.getByRole('button', { name: 'Сбросить фильтры' }).click()
  await table.getByText('Запрос оператора').waitFor()
  assert.equal(await table.getByRole('row').count(), 3)
  failOperations = true
  await page.getByRole('button', { name: 'Обновить', exact: true }).click()
  await page.getByRole('alert').getByText('Сервис временно недоступен. Повторите запрос.').waitFor()
  const requestsAfterError = apiRequests
  await selectLanguage('Язык', 'en')
  await page.getByRole('alert').getByText('The service is temporarily unavailable. Try again.').waitFor()
  assert.equal(apiRequests, requestsAfterError)
  failOperations = false
  await page.getByRole('button', { name: 'Try again', exact: true }).click()
  await table.getByText('First publication').waitFor()
  await table.getByText('Completed', { exact: true }).waitFor()
  await page.getByRole('button', { name: 'Sign out' }).click()
  await page.getByRole('button', { name: 'Sign in to the console' }).waitFor()
  assert.deepEqual(unknown, [])
  console.log('Reader actions, navigation, language switching, localized results and manual evaluation passed.')
} finally {
  await browser?.close()
  await server.close()
}
