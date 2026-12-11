/** Browser acceptance for the full console against the local three-region demo. */
import { chromium } from 'playwright'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { createHash, X509Certificate, randomUUID } from 'node:crypto'
import { request as httpsRequest } from 'node:https'
import assert from 'node:assert/strict'

const local = process.env.GEO_CONSOLE_FIXTURE_DIR
  ? pathToFileURL(resolve(process.env.GEO_CONSOLE_FIXTURE_DIR) + '/')
  : new URL('../../../deploy/compose/.local/', import.meta.url)
const ca = await readFile(new URL('tls.pem', local))
const fingerprint = createHash('sha256')
  .update(new X509Certificate(ca).publicKey.export({ type: 'spki', format: 'der' }))
  .digest('base64')
const offset = Number(process.env.GEO_CONSOLE_PORT_OFFSET ?? 0)
assert(Number.isInteger(offset) && 18443 + offset > 0 && 18448 + offset <= 65535)
const endpoint = (port) => 'https://localhost:' + (port + offset)
const center = endpoint(18443)
const identity = endpoint(18447)
const a = endpoint(18444)
const browser = await chromium.launch({
  executablePath: process.env.CHROMIUM_EXECUTABLE,
  args: ['--ignore-certificate-errors-spki-list=' + fingerprint],
})
const page = await browser.newPage({ viewport: { width: 1180, height: 860 }, acceptDownloads: true })
page.setDefaultTimeout(15000)
const suffix = randomUUID().slice(0, 8),
  bucketName = 'console-admin-' + suffix,
  accountName = 'app-' + suffix,
  key = 'operator/readme.txt'
const content = Buffer.from('private console download ' + suffix + '\n')
async function call(url, method = 'GET', headers = {}, payload) {
  return new Promise((resolve, reject) => {
    const req = httpsRequest(url, { method, ca, headers }, (response) => {
      const parts = []
      response.on('data', (p) => parts.push(p))
      response.on('error', reject)
      response.on('end', () =>
        resolve({ status: response.statusCode, bytes: Buffer.concat(parts), headers: response.headers }),
      )
    })
    req.on('error', reject)
    req.end(payload)
  })
}
const bearer = (v) => ({ Authorization: 'Bearer ' + v })
const json = (v) => JSON.stringify(v)
async function until(name, test, timeout = 100000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (await test()) return
    await new Promise((done) => setTimeout(done, 350))
  }
  throw Error('Waiting for ' + name)
}
const section = (title) =>
  page
    .getByRole('navigation', { name: 'Разделы консоли' })
    .getByRole('link', { name: title, exact: true })
    .click()
try {
  await page.goto(endpoint(18448))
  await page.getByRole('button', { name: 'Войти в консоль' }).click()
  await page.locator('[name=username]').fill('admin')
  await page
    .locator('[name=password]')
    .fill((await readFile(new URL('admin-password', local), 'utf8')).trimEnd())
  const tokenResponse = page.waitForResponse(
    (r) => new URL(r.url()).pathname === '/oauth2/token' && r.request().method() === 'POST',
  )
  await page.locator('button[type=submit]').click()
  const user = (await (await tokenResponse).json()).access_token
  const subject = JSON.parse(Buffer.from(user.split('.')[1], 'base64url')).sub
  await page.getByText('Создать бакет', { exact: true }).click()
  await page.getByLabel('Название бакета').fill(bucketName)
  await page.getByRole('button', { name: 'Создать', exact: true }).click()
  await page.getByRole('heading', { name: bucketName }).waitFor()
  const bucket = new URLSearchParams(new URL(page.url()).hash.slice(1)).get('bucket')
  assert(bucket)
  const path = '/v1/buckets/' + bucket
  await until(
    'A writer grant',
    async () => (await call(a + path + '/access?action=WRITE', 'GET', bearer(user))).status === 204,
  )
  const put = await call(
    a + path + '/object?key=' + encodeURIComponent(key),
    'PUT',
    { ...bearer(user), 'Content-Type': 'text/plain', 'X-Operation-Id': randomUUID() },
    content,
  )
  assert.equal(put.status, 200)
  const revision = JSON.parse(put.bytes).revisionId
  assert(revision)
  await section('Сервисные аккаунты')
  await page.getByLabel('Имя приложения').fill(accountName)
  await page.getByRole('button', { name: 'Создать аккаунт' }).click()
  const secret = page.getByRole('region', { name: 'Выданные реквизиты' })
  const values = await secret.locator('dd code').allTextContents()
  if (values.length !== 3) await secret.getByText('Однократный секрет').waitFor()
  const [clientId, appSubject, password] = await secret.locator('dd code').allTextContents()
  assert(password && appSubject && clientId)
  const credentials = await call(
    identity + '/oauth2/token',
    'POST',
    {
      Authorization: 'Basic ' + Buffer.from(clientId + ':' + password).toString('base64'),
      'Content-Type': 'application/x-www-form-urlencoded',
    },
    'grant_type=client_credentials&audience=geo-storage',
  )
  assert.equal(credentials.status, 200)
  const application = JSON.parse(credentials.bytes).access_token
  await secret.getByRole('button', { name: 'Закрыть' }).click()
  const account = page.getByRole('button', { name: accountName, exact: true })
  await account.waitFor()
  if ((await account.getAttribute('aria-expanded')) !== 'true') await account.click()
  await page.getByRole('combobox', { name: /^Бакет/ }).selectOption(bucket)
  await page.getByRole('combobox', { name: /^Роль/ }).selectOption('BUCKET_ADMIN')
  await page.getByRole('button', { name: 'Назначить роль' }).click()
  await page.getByText('Назначение сохранено в основном каталоге.').waitFor()
  const grant = async (role) => {
    const r = await call(center + path + '/grants/' + subject + '/' + role + '?requestId=' + randomUUID(), 'PUT', bearer(application))
    assert.equal(r.status, 200)
  }
  await grant('OPERATOR')
  await grant('LIST')
  const revoke = randomUUID(),
    removed = await call(
      center + path + '/grants/' + subject + '/BUCKET_ADMIN?requestId=' + revoke,
      'DELETE',
      bearer(application),
    )
  assert([200, 202].includes(removed.status))
  await until(
    'regional revocation barrier',
    async () =>
      JSON.parse((await call(center + '/v1/admin/operations/' + revoke, 'GET', bearer(application))).bytes)
        .status === 'SUCCEEDED',
  )
  await section('Бакеты')
  await page.getByRole('link', { name: bucketName, exact: true }).click()
  await page.getByRole('link', { name: key, exact: true }).click()
  await page.getByRole('heading', { name: /Готовые копии/ }).waitFor()
  assert.equal(await page.getByRole('link', { name: 'Файл', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Скачать', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Выдать временную ссылку', exact: true }).count(), 0)
  assert.equal(
    (await call(a + path + '/object?key=' + encodeURIComponent(key), 'GET', bearer(user))).status,
    403,
  )
  assert.equal(
    (
      await call(
        center + path + '/links?key=' + encodeURIComponent(key),
        'POST',
        { ...bearer(user), 'Content-Type': 'application/json' },
        json({ ttlSeconds: 300 }),
      )
    ).status,
    403,
  )
  await page.getByRole('link', { name: 'Размещение', exact: true }).click()
  await page.getByRole('heading', { name: /Готовые копии/ }).waitFor()
  await grant('READER')
  await page.getByRole('link', { name: 'Расчёты и операции', exact: true }).click()
  await page.getByRole('link', { name: 'Файл', exact: true }).click()
  await page.getByRole('button', { name: 'Скачать', exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: 'Выдать временную ссылку' }).count(), 0)
  await grant('SHARE')
  await page.getByRole('link', { name: 'Размещение', exact: true }).click()
  await until(
    'regional reader grant',
    async () => (await call(a + path + '/access?action=READ', 'GET', bearer(user))).status === 204,
  )
  await page.getByRole('link', { name: 'Файл', exact: true }).click()
  for (const theme of ['dark', 'light']) {
    await page.getByLabel('Тема', { exact: true }).selectOption(theme)
    const incoming = page.waitForEvent('download')
    await page.getByRole('button', { name: 'Скачать', exact: true }).click()
    const download = await incoming
    const stream = await download.createReadStream()
    const chunks = []
    for await (const chunk of stream) chunks.push(chunk)
    assert.deepEqual(Buffer.concat(chunks), content)
    await page.getByRole('button', { name: 'Выдать временную ссылку', exact: true }).click()
    const link = await page.getByLabel(/Ссылка до/).inputValue()
    const opened = page
      .context()
      .waitForEvent('response', (r) => new URL(r.url()).pathname === '/public/v1/download')
    await page.getByRole('link', { name: 'Открыть временную ссылку' }).click()
    assert.equal((await opened).status(), 200)
    const redirect = await call(link)
    assert.equal(redirect.status, 307)
    assert.deepEqual((await call(redirect.headers.location)).bytes, content)
    await page.getByRole('button', { name: 'Скрыть ссылку' }).click()
  }
  const modeOp = randomUUID()
  const published = await call(
    center + path + '/read-mode',
    'PUT',
    { ...bearer(application), 'Content-Type': 'application/json' },
    json({ mode: 'PUBLIC', requestId: modeOp }),
  )
  assert([200, 202].includes(published.status))
  await until(
    'public mode in all regions',
    async () =>
      JSON.parse((await call(center + '/v1/admin/operations/' + modeOp, 'GET', bearer(application))).bytes)
        .status === 'SUCCEEDED',
  )
  await page.getByRole('link', { name: 'Размещение', exact: true }).click()
  await page.getByRole('link', { name: 'Файл', exact: true }).click()
  for (const theme of ['dark', 'light']) {
    await page.getByLabel('Тема', { exact: true }).selectOption(theme)
    const publicLink = page.getByRole('link', { name: 'Открыть публичный файл' })
    const url = await publicLink.getAttribute('href')
    const loaded = page
      .context()
      .waitForEvent('response', (r) => new URL(r.url()).pathname === '/public/v1/download')
    await publicLink.click()
    assert.equal((await loaded).status(), 200)
    const location = (await call(url)).headers.location
    assert.deepEqual((await call(location)).bytes, content)
  }
  await section('Регионы')
  const region = 'D-' + suffix
  await page.getByLabel('Регион', { exact: true }).fill(region)
  await page.getByLabel('Публичный HTTPS-адрес').fill('https://' + region.toLowerCase() + '.example.test')
  await page.getByLabel('Соседний регион').selectOption('A')
  await page.getByLabel('Задержка ' + region + ' → A, мс').fill('45')
  await page.getByLabel('Цена передачи ' + region + ' → A за ГБ').fill('0.018')
  await page.getByLabel('Задержка A → ' + region + ', мс').fill('40')
  await page.getByLabel('Цена передачи A → ' + region + ' за ГБ').fill('0.015')
  const register = page.waitForResponse(
    (r) => new URL(r.url()).pathname === '/v1/admin/regions' && r.request().method() === 'POST',
  )
  await page.getByRole('button', { name: 'Зарегистрировать регион', exact: true }).click()
  assert.equal((await register).status(), 204)
  let previous
  for (const instance of ['D1', 'D2']) {
    await page.getByLabel('Регион экземпляра').selectOption(region)
    await page.getByLabel('Имя экземпляра').fill(instance)
    await page.getByRole('button', { name: 'Выдать реквизиты экземпляра' }).click()
    await secret.getByText('Однократный секрет').waitFor()
    const [client, subject, key] = await secret.locator('dd code').allTextContents()
    assert(client && subject && key && client !== previous)
    previous = client
    const grant = await call(
      identity + '/oauth2/token',
      'POST',
      {
        Authorization: 'Basic ' + Buffer.from(client + ':' + key).toString('base64'),
        'Content-Type': 'application/x-www-form-urlencoded',
      },
      'grant_type=client_credentials&audience=geo-internal',
    )
    assert.equal(grant.status, 200)
    await secret.getByRole('button', { name: 'Закрыть' }).click()
  }
  const directory = JSON.parse((await call(center + '/v1/bootstrap', 'GET', bearer(user))).bytes)
  assert(!directory.regions.some((r) => r.id === region), 'JOINING excluded from routes')
  await page.getByRole('button', { name: 'Настройки маршрутизации SDK' }).click()
  await page.getByRole('heading', { name: /Маршрутизация SDK/ }).waitFor()
  await section('Политики хранения')
  await page.getByRole('button', { name: 'Настройки расчёта', exact: true }).click()
  await page.getByRole('heading', { name: /Повторный расчёт/ }).waitFor()
  await page.getByRole('button', { name: 'Модель', exact: true }).click()
  await page.getByRole('heading', { name: /Математическая модель/ }).waitFor()
  await page.getByRole('button', { name: 'Ручной пересчёт', exact: true }).click()
  await page.getByLabel('Идентификатор', { exact: true }).fill(revision)
  await page.getByRole('button', { name: 'Запустить расчёт' }).click()
  await page.getByRole('link', { name: 'Открыть расчёт' }).click({ timeout: 90000 })
  await page.getByRole('heading', { name: 'Операция', exact: true }).waitFor()
  await page.getByText('Инициатор', { exact: true }).waitFor()
  console.log(
    'PASS: manual recalculation opens its registered operation, UI bucket and account, delegated admin, revoked user read, independent operator placement access, READ + SHARE restored, private download and signed browser URL in dark and light themes, separate D1/D2 credentials, JOINING excluded, routing and model forms.',
  )
} finally {
  await browser.close()
}
