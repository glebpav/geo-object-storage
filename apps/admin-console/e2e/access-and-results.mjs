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
  let requestId
  let policyAdmin = false
  let outcomesRead = 0
  const unknown = []
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url())
    if (url.origin !== origin) return route.abort()
    const path = url.pathname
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
        createBuckets: false,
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
    if (path === '/v1/buckets') return json({ items: [{ id: bucket, name: 'Reports' }] })
    const object = {
      key: 'report.txt',
      revisionId: revision,
      sourceSize: 3,
      publishedAt: new Date().toISOString(),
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
  await page.getByRole('button', { name: 'Войти в консоль' }).click()
  await page.getByRole('heading', { name: 'Бакеты', exact: true }).waitFor()
  const nav = page.getByRole('navigation', { name: 'Разделы консоли' })
  assert.deepEqual(await nav.getByRole('link').evaluateAll((links) => links.map((a) => a.ariaLabel)), [
    'Бакеты',
    'Операции',
  ])
  assert.equal(await page.getByRole('button', { name: 'Создать бакет' }).count(), 0)
  for (const theme of ['light', 'dark']) await page.getByLabel('Тема', { exact: true }).selectOption(theme)
  await page.getByRole('button', { name: 'Свернуть панель' }).press('Enter')
  assert.equal(await nav.getByRole('link', { name: 'Бакеты' }).count(), 1)
  await page.getByRole('button', { name: 'Развернуть панель' }).press('Enter')
  await page.setViewportSize({ width: 375, height: 740 })
  const menu = page.getByRole('button', { name: 'Меню', exact: true })
  await menu.click()
  await page.keyboard.press('Escape')
  assert.equal(await menu.evaluate((el) => el === document.activeElement), true)
  await page.setViewportSize({ width: 1200, height: 850 })
  await page.getByRole('link', { name: 'Reports', exact: true }).click()
  await page.getByRole('link', { name: 'report.txt', exact: true }).click()
  await page.getByRole('button', { name: 'Скачать', exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: 'Выдать временную ссылку' }).count(), 0)
  assert.equal(await page.getByRole('link', { name: 'Размещение', exact: true }).count(), 0)
  policyAdmin = true
  await nav.getByRole('link', { name: 'Бакеты' }).click()
  await nav.getByRole('link', { name: 'Политики хранения' }).click()
  await page.getByRole('button', { name: 'Ручной пересчёт' }).click()
  await page.getByLabel('Идентификатор', { exact: true }).fill(revision)
  await page.getByRole('button', { name: 'Запустить расчёт' }).click()
  await page.getByRole('link', { name: 'Открыть расчёт' }).click()
  await page.getByRole('heading', { name: 'Операция', exact: true }).waitFor()
  await page.getByText(job, { exact: true }).waitFor()
  assert.deepEqual(unknown, [])
  console.log('Reader actions, navigation preferences and manual evaluation result passed.')
} finally {
  await browser?.close()
  await server.close()
}
