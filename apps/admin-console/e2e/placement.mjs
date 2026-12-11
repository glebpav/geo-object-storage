/** Run against the local three-region demo after configure.sh and docker compose up.
 * npm run e2e -- [--faults-project <running demo project>]
 * npx playwright install chromium installs the test browser; CHROMIUM_EXECUTABLE selects an existing binary.
 * The fault mode isolates an active B1 attempt and resumes it on B2, restoring only the selected demo services.
 */
import { chromium } from 'playwright'
import { spawnSync } from 'node:child_process'
import { randomBytes, randomUUID, X509Certificate, createHash } from 'node:crypto'
import { readFile, writeFile, mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { request } from 'node:https'
import assert from 'node:assert/strict'

const root = fileURLToPath(new URL('../../../', import.meta.url))
const composeDir = join(root, 'deploy/compose')
const certificatePath = join(composeDir, '.local/tls.pem')
const certificate = await readFile(certificatePath)
const publicKey = new X509Certificate(certificate).publicKey.export({ format: 'der', type: 'spki' })
const fingerprint = createHash('sha256').update(publicKey).digest('base64')
const control = 'https://localhost:18443'
const args = process.argv.slice(2)
if (
  args.length &&
  (args.length !== 2 || args[0] !== '--faults-project' || !/^[a-z0-9][a-z0-9_-]*$/.test(args[1]))
) {
  throw new Error('Use --faults-project <running demo project>')
}
const project = args[1]
const directory = await mkdtemp(join(tmpdir(), 'geo-console-e2e-'))
const file = join(directory, 'payload.bin')
const key = 'reports/acceptance.bin'
const name = 'console-' + randomUUID()
const browser = await chromium.launch({
  executablePath: process.env.CHROMIUM_EXECUTABLE,
  args: ['--ignore-certificate-errors-spki-list=' + fingerprint],
})
const page = await browser.newPage({ viewport: { width: 1240, height: 900 } })
const restores = []
let bearer

function run(command, args, extra = {}) {
  const result = spawnSync(command, args, {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, ...extra },
    timeout: 120000,
  })
  if (result.status !== 0)
    throw new Error(`${command} failed: ${result.stderr?.slice(-1200) ?? result.error}`)
  return result.stdout.trim()
}
function compose(...args) {
  if (args[0] === 'start') {
    const id = compose('ps', '-a', '-q', args[1])
    assert.match(id, /^[0-9a-f]{12,64}$/)
    return run('docker', ['start', id])
  }
  return run('docker', [
    'compose',
    '-p',
    project,
    '-f',
    join(composeDir, 'compose.yaml'),
    '-f',
    join(composeDir, 'compose.demo.yaml'),
    ...args,
  ])
}
function call(path, base = control, method = 'GET', payload) {
  return new Promise((resolve, reject) => {
    const headers = { Authorization: 'Bearer ' + bearer }
    if (payload) headers['Content-Type'] = 'application/json'
    const req = request(
      new URL(path, base),
      { ca: certificate, method, headers, timeout: 8000 },
      (response) => {
        const parts = []
        response.on('data', (chunk) => parts.push(chunk))
        response.on('error', reject)
        response.on('end', () => {
          const raw = Buffer.concat(parts).toString()
          resolve({
            status: response.statusCode,
            body: raw && raw.startsWith('{') ? JSON.parse(raw) : undefined,
          })
        })
      },
    )
    req.on('error', reject)
    req.on('timeout', () => req.destroy(new Error('API timeout')))
    req.end(payload ? JSON.stringify(payload) : undefined)
  })
}
async function until(description, check, timeout = 120000) {
  const until = Date.now() + timeout
  while (Date.now() < until) {
    const value = await check()
    if (value) return value
    await new Promise((done) => setTimeout(done, 350))
  }
  throw new Error('Timeout waiting for ' + description)
}
try {
  const classpath = run('./gradlew', [
    '-q',
    '-p',
    process.env.SDK_PROJECT_DIR ?? root,
    '-I',
    resolve(root, 'apps/admin-console/e2e/sdk.gradle'),
    ':libraries:storage-client-sdk:consoleSmokeClasspath',
  ])
    .split('\n')
    .at(-1)
  if (project) {
    assert.equal(compose('port', 'control', '443').trim(), '127.0.0.1:18443')
    const running = compose('ps', '--services', '--filter', 'status=running').split('\n')
    assert(
      ['storage-b1', 'storage-b2', 's3-b'].every((s) => running.includes(s)),
      'The named demo must have both B instances and S3 running',
    )
  }
  await page.goto('https://localhost:18448/')
  await page.getByRole('button', { name: 'Войти в консоль' }).click()
  await page.locator('[name=username]').fill('admin')
  await page
    .locator('[name=password]')
    .fill((await readFile(join(composeDir, '.local/admin-password'), 'utf8')).trimEnd())
  const tokens = page.waitForResponse(
    (r) => new URL(r.url()).pathname === '/oauth2/token' && r.request().method() === 'POST',
  )
  await page.locator('button[type=submit]').click()
  bearer = (await (await tokens).json()).access_token
  assert.equal(typeof bearer, 'string')
  await page.getByRole('heading', { name: 'Бакеты', exact: true }).waitFor()
  for (const theme of ['light', 'dark']) await page.getByLabel('Тема', { exact: true }).selectOption(theme)
  await page.getByRole('button', { name: 'Свернуть панель' }).click()
  await page.getByRole('button', { name: 'Развернуть панель' }).click()
  await page.setViewportSize({ width: 375, height: 740 })
  await page.getByRole('button', { name: 'Меню', exact: true }).click()
  await page.keyboard.press('Escape')
  await page.setViewportSize({ width: 1240, height: 900 })
  const created = await call('/v1/buckets', control, 'POST', { requestId: randomUUID(), name })
  assert([200, 201].includes(created.status), 'bucket created')
  const bucket = created.body.id
  for (const endpoint of ['https://localhost:18444', 'https://localhost:18445', 'https://localhost:18446']) {
    await until(
      'owner grant in ' + endpoint,
      async () => (await call(`/v1/buckets/${bucket}/access?action=WRITE`, endpoint)).status === 204,
    )
  }
  await writeFile(file, randomBytes(256 * 1024))
  const sdk = (action) =>
    run(
      'java',
      [
        '--class-path',
        classpath,
        resolve(root, 'apps/admin-console/e2e/ConsoleSdkObject.java'),
        action,
        certificatePath,
        bucket,
        key,
        file,
      ],
      { CONSOLE_E2E_ACCESS: bearer },
    )
  const revision = sdk('put')
  await page.getByRole('link', { name: 'Политики хранения' }).click()
  await page.getByRole('link', { name: 'Бакеты', exact: true }).click()
  await page.getByRole('link', { name }).click()
  await page.getByLabel('Префикс ключа').fill('reports/')
  await page.getByRole('button', { name: 'Найти' }).click()
  await page.getByRole('link', { name: key }).click()
  await page.getByText(revision, { exact: true }).waitFor()
  await page.getByRole('link', { name: 'Размещение' }).click()
  await page.getByRole('heading', { name: 'Готовые копии · 1 из 1' }).waitFor()
  if (project) {
    compose('stop', 'storage-b2')
    restores.push(['start', 'storage-b2'])
    compose('pause', 's3-b')
    restores.push(['unpause', 's3-b'])
  }
  await page.getByLabel('Класс хранения').selectOption({ label: 'A and B' })
  await page.getByRole('button', { name: 'Назначить' }).click()
  const placement = `/v1/buckets/${bucket}/placement?key=${encodeURIComponent(key)}`
  if (project) {
    await page.getByRole('heading', { name: 'Готовые копии · 1 из 2' }).waitFor()
    const job = await until('B1 accepted named step', async () => {
      const data = (await call(placement)).body
      const job = data?.jobs.find((j) =>
        ['CLASS_ASSIGNMENT', 'CONSTRAINT_VIOLATION', 'CONSTRAINT'].includes(j.reason),
      )
      if (!job) return false
      const operation = (await call('/v1/admin/operations/' + job.operationId)).body
      return (
        operation?.steps.some(
          (s) => s.regionId === 'B' && ['RUNNING', 'EXECUTING', 'CLAIMED', 'IN_PROGRESS'].includes(s.status),
        ) && job
      )
    })
    compose('kill', 'storage-b1')
    restores.push(['start', 'storage-b1'])
    compose('unpause', 's3-b')
    restores.splice(
      restores.findIndex((x) => x[0] === 'unpause'),
      1,
    )
    compose('start', 'storage-b2')
    restores.splice(
      restores.findIndex((x) => x[1] === 'storage-b2'),
      1,
    )
    console.log('B1 stopped while executing job', job.jobId, '— B2 is serving')
  }
  await page.getByRole('heading', { name: 'Готовые копии · 2 из 2' }).waitFor({ timeout: 180000 })
  const final = (await call(placement)).body
  assert.equal(final.revisionId, revision)
  assert.deepEqual(final.replicas.map((r) => r.regionId).sort(), ['A', 'B'])
  await page.getByRole('link', { name: 'Расчёты и операции' }).click()
  await page.getByRole('link', { name: 'Операция →' }).first().click()
  await page.getByRole('heading', { name: 'Шаги' }).waitFor()
  assert.equal(sdk('get'), revision)
  assert.equal(sdk('link'), revision)
  console.log(
    'PASS: SDK PUT A, login, prefix, metadata, placement, assign → B confirmed, operation and original bytes via SDK GET.',
  )
} finally {
  try {
    for (const restore of restores.reverse()) compose(...restore)
  } finally {
    await browser.close()
    await rm(directory, { recursive: true, force: true })
  }
}
