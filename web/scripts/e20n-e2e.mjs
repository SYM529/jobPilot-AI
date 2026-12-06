#!/usr/bin/env node
/**
 * E.20-N：Claim Review 前端 + 真实 MySQL 端到端验证（临时测试脚手架，非生产代码）。
 *
 * <h2>它怎么跑</h2>
 * <ol>
 *   <li><b>数据准备</b>：全部通过真实 HTTP API（注册 → 登录 → 事实 → 职位 → 申请 →
 *       材料版本 → 引用快照 → 复核任务），不写一行 SQL 造业务数据；</li>
 *   <li><b>前端流程</b>：用 Playwright（来自本机已装的 playwright-cli 工具包，<b>不</b>新增
 *       项目依赖）驱动本机 Chrome，从登录页真实登录，再点页面完成列表/详情/提交/刷新；</li>
 *   <li><b>数据库核对</b>：用 `docker exec ... mysql` 只读查询核对落库结果；</li>
 *   <li><b>清理</b>：按外键逆序、只针对本轮 RUN_ID 用户定向删除，并二次核对残留。</li>
 * </ol>
 *
 * 用法：
 *   node web/scripts/e20n-e2e.mjs
 * 环境变量：
 *   E20N_WEB_URL   前端地址（默认 http://127.0.0.1:15173）
 *   E20N_EVIDENCE  证据 JSON 输出路径（默认 /tmp/e20n-evidence.json）
 */
import { createRequire } from 'node:module'
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'

const require = createRequire(
  'C:/Users/22530/AppData/Roaming/npm/node_modules/@playwright/cli/package.json'
)
const { chromium } = require('playwright')

const BASE = process.env.E20N_WEB_URL ?? 'http://127.0.0.1:15173'
const EVIDENCE_PATH = process.env.E20N_EVIDENCE ?? 'C:/Users/22530/AppData/Local/Temp/e20n-evidence.json'
const SECRETS = 'C:/Users/22530/AppData/Local/JobPilot/secrets/.env.test'

const RUN_ID =
  new Date().toISOString().replace(/[-:TZ.]/g, '').slice(0, 14) + '-' + randomBytes(3).toString('hex')
const PASSWORD = 'E20n-' + randomBytes(9).toString('base64url') // 12~128 字符，仅本进程内存

const stamp = () => new Date().toISOString().slice(11, 23)
const log = (...args) => console.log(`[${stamp()}]`, ...args)

// ---------------------------------------------------------------- 数据库只读核对
const secrets = readFileSync(SECRETS, 'utf8')
const mysqlPassword = /^TEST_MYSQL_ROOT_PASSWORD=(.*)$/m.exec(secrets)[1].trim()
process.env.MYSQL_PWD = mysqlPassword

/** 只读/定向清理用的 SQL 通道（口令只经环境变量，不进 argv）。 */
function sql(statement) {
  const output = execFileSync(
    'docker',
    ['exec', '-i', '-e', 'MYSQL_PWD', 'jobpilot-mysql-test', 'mysql', '-uroot', '-N', '-B', 'jobpilot_test', '-e', statement],
    { encoding: 'utf8', env: process.env }
  )
  return output.trim()
}

// ---------------------------------------------------------------- HTTP 客户端
async function api(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (body !== undefined) headers['content-type'] = 'application/json'
  if (token) headers.authorization = `Bearer ${token}`
  const response = await fetch(`${BASE}/api/v1${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let json = null
  try {
    json = JSON.parse(text)
  } catch {
    json = null
  }
  return { status: response.status, json, text }
}

function okData(result, label) {
  if (result.status >= 300 || !result.json || result.json.code !== 0) {
    throw new Error(`${label} 失败：HTTP ${result.status} body=${result.text.slice(0, 200)}`)
  }
  return result.json.data
}

// ---------------------------------------------------------------- 证据收集
const results = []
const httpTraffic = []
const dbChecks = []
const errors = []

async function step(id, title, fn) {
  const started = Date.now()
  try {
    const detail = (await fn()) ?? {}
    results.push({ id, title, status: 'PASS', detail, ms: Date.now() - started })
    log(`PASS ${id} ${title} ${JSON.stringify(detail).slice(0, 220)}`)
    return detail
  } catch (error) {
    results.push({ id, title, status: 'FAIL', error: String(error?.message ?? error), ms: Date.now() - started })
    errors.push(`${id}: ${error?.message ?? error}`)
    log(`FAIL ${id} ${title} -> ${error?.message ?? error}`)
    throw error
  }
}

function db(label, statement) {
  const value = sql(statement)
  dbChecks.push({ label, sql: statement.replace(/\s+/g, ' ').slice(0, 180), value })
  return value
}

function watch(page) {
  page.on('response', (response) => {
    const url = response.url()
    if (!url.includes('/api/v1/')) return
    const path = url.replace(BASE, '').split('?')[0]
    if (!path.includes('/claim-reviews') && !path.includes('/auth/sessions') && !path.includes('/users'))
      return
    httpTraffic.push({
      method: response.request().method(),
      path,
      status: response.status()
    })
  })
}

// ---------------------------------------------------------------- 登录（真实前端登录页）
async function loginThroughUi(context, email, redirectPath) {
  const page = await context.newPage()
  watch(page)
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.getByPlaceholder('user@example.com').fill(email)
  await page.getByPlaceholder('登录密码').fill(PASSWORD)
  await Promise.all([
    page.waitForURL((url) => !url.pathname.startsWith('/login'), { timeout: 15000 }),
    page.getByRole('button', { name: '登录', exact: true }).click()
  ])
  if (redirectPath) {
    await page.goto(`${BASE}${redirectPath}`, { waitUntil: 'domcontentloaded' })
  }
  return page
}

// ---------------------------------------------------------------- 数据准备（纯 API）
async function register(email, displayName) {
  const result = await api('/users', {
    method: 'POST',
    body: { email, password: PASSWORD, displayName }
  })
  if (result.status !== 201) {
    throw new Error(`注册 ${email} 期望 201，实际 ${result.status} ${result.text.slice(0, 160)}`)
  }
  return okData(result, '注册')
}

async function loginApi(email) {
  const result = await api('/auth/sessions', { method: 'POST', body: { email, password: PASSWORD } })
  if (result.status !== 201) {
    throw new Error(`登录 ${email} 期望 201，实际 ${result.status} ${result.text.slice(0, 160)}`)
  }
  return okData(result, '登录').accessToken
}

async function seedFixture(token, suffix) {
  const claimDetail = okData(
    await api('/claims', {
      method: 'POST',
      token,
      body: { claimType: 'skill', claimText: `E20N ${RUN_ID} ${suffix} 事实文本` }
    }),
    '创建事实'
  )
  const claimId = claimDetail.claim.claimId
  const claimFamilyId = claimDetail.claim.claimFamilyId

  // 引用快照只接受"已确认且最新版本"的事实（未确认 → 42206），因此走真实确认端点
  okData(await api(`/claims/${claimId}/confirmation`, { method: 'POST', token }), '确认事实')

  const job = okData(
    await api('/jobs', {
      method: 'POST',
      token,
      body: {
        title: `E20N ${RUN_ID} ${suffix} 岗位`,
        company: '示例科技',
        location: '重庆',
        jdText: `E20N ${RUN_ID} JD`,
        sourcePlatform: 'manual'
      }
    }),
    '创建职位'
  )

  const ensured = okData(
    await api(`/applications/by-job/${job.id}`, { method: 'POST', token }),
    '创建申请'
  )

  const version = okData(
    await api(`/applications/${ensured.applicationId}/content`, {
      method: 'PUT',
      token,
      body: { kind: 'resume', content: `E20N ${RUN_ID} ${suffix} 材料正文` }
    }),
    '追加材料版本'
  )

  okData(
    await api(`/applications/${ensured.applicationId}/generation-refs`, {
      method: 'POST',
      token,
      body: {
        versionId: version.id,
        refs: [{ bulletIndex: 0, claimId, evidenceId: null, role: 'primary' }]
      }
    }),
    '记录引用快照'
  )

  const task = okData(
    await api('/claim-reviews', {
      method: 'POST',
      token,
      body: {
        claimFamilyId,
        claimId,
        applicationId: ensured.applicationId,
        applicationVersionId: version.id
      }
    }),
    '创建复核任务'
  )

  return {
    claimId,
    claimFamilyId,
    jobId: job.id,
    applicationId: ensured.applicationId,
    versionId: version.id,
    versionNo: version.versionNo,
    taskId: task.taskId
  }
}

// ---------------------------------------------------------------- 主流程
const evidence = { runId: RUN_ID, base: BASE, startedAt: new Date().toISOString(), results, httpTraffic, dbChecks }
let browser = null
const contexts = []
const emails = {
  a: `e20n-${RUN_ID}-a@example.test`,
  b: `e20n-${RUN_ID}-b@example.test`
}

try {
  // ===== 0. 测试环境与数据库身份 =====
  await step('N-0', '测试环境与数据库身份（前端同源 200 / 实例 UUID / V19）', async () => {
    const index = await fetch(`${BASE}/`)
    const identity = sql(
      "SELECT DATABASE(), @@server_uuid, @@hostname, @@port, VERSION(), @@session.time_zone"
    ).split('\t')
    const flyway = sql('SELECT COUNT(*), SUM(success), MAX(installed_rank) FROM flyway_schema_history').split('\t')
    const tasks = Number(sql('SELECT COUNT(*) FROM claim_review_tasks'))
    const records = Number(sql('SELECT COUNT(*) FROM claim_review_records'))
    if (index.status !== 200) throw new Error(`前端首页 HTTP ${index.status}`)
    if (identity[0] !== 'jobpilot_test') throw new Error(`库名不符：${identity[0]}`)
    if (identity[1] !== '48ec1b92-ef01-11f1-9a32-562d3f6e4e06') throw new Error(`UUID 不符：${identity[1]}`)
    if (identity[4] !== '8.4.13') throw new Error(`版本不符：${identity[4]}`)
    if (flyway[0] !== '19' || flyway[1] !== '19') throw new Error(`Flyway 状态不符：${flyway}`)
    dbChecks.push({ label: '测试前复核表行数', value: { tasks, records } })
    return { db: identity[0], uuid: identity[1], version: identity[4], flyway: '19/19', tasksBefore: tasks, recordsBefore: records }
  })

  // ===== 1. 注册 + 登录（真实 API）=====
  const tokens = await step('N-0b', '两个测试用户注册 + 登录（真实认证链路）', async () => {
    const regA = await register(emails.a, `E20N ${RUN_ID} A`)
    const regB = await register(emails.b, `E20N ${RUN_ID} B`)
    const tokenA = await loginApi(emails.a)
    const tokenB = await loginApi(emails.b)
    const sessionRows = Number(
      sql(`SELECT COUNT(*) FROM user_sessions WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'e20n-${RUN_ID}-%')`)
    )
    if (sessionRows < 2) throw new Error(`user_sessions 少于 2 条：${sessionRows}`)
    return { registered: [regA.email, regB.email], sessions: sessionRows, tokenA, tokenB }
  })
  const tokenA = tokens.tokenA
  const tokenB = tokens.tokenB

  // ===== 2. 造数据（纯 API）=====
  const fixtures = await step('N-0c', '用真实 API 造 4 套父数据 + 4 个复核任务', async () => {
    const f1 = await seedFixture(tokenA, 'one')
    const f2 = await seedFixture(tokenA, 'two')
    const f3 = await seedFixture(tokenA, 'three')
    const f4 = await seedFixture(tokenB, 'b-one')
    return { f1, f2, f3, f4 }
  })
  const { f1, f2, f3, f4 } = fixtures
  const userAId = Number(sql(`SELECT id FROM users WHERE email = '${emails.a}'`))
  const userBId = Number(sql(`SELECT id FROM users WHERE email = '${emails.b}'`))
  evidence.users = { a: userAId, b: userBId }
  evidence.fixtures = fixtures

  browser = await chromium.launch({ channel: 'chrome', headless: true })

  // ===== N-1 列表加载 =====
  const ctxA = await browser.newContext()
  contexts.push(ctxA)
  const pageA = await loginThroughUi(ctxA, emails.a, '/reviews')
  await step('N-1', '列表加载：3 条本用户任务、状态/事实/版本与数据库一致、筛选与空态', async () => {
    await pageA.getByRole('heading', { name: '人工复核' }).waitFor({ timeout: 15000 })
    const rows = pageA.locator('.el-table__body tbody tr')
    await rows.first().waitFor({ timeout: 15000 })
    if ((await rows.count()) !== 3) throw new Error(`期望 3 行，实际 ${await rows.count()}`)
    const tableText = await pageA.locator('.el-table__body').innerText()
    for (const fixture of [f1, f2, f3]) {
      if (!tableText.includes(fixture.claimId)) throw new Error(`列表缺少事实 ${fixture.claimId}`)
      if (!tableText.includes(`v${fixture.versionNo}`)) throw new Error('列表缺少材料版本号')
    }
    if (tableText.includes(f4.claimId)) throw new Error('列表出现了其他用户的事实')
    // 状态筛选：已复核应为空态
    await pageA.getByText('已复核', { exact: true }).click()
    await pageA.getByText('没有符合条件的复核任务').waitFor({ timeout: 10000 })
    dbChecks.push({
      label: 'A 的 pending 任务数',
      value: sql(`SELECT COUNT(*) FROM claim_review_tasks WHERE user_id=${userAId} AND status='pending'`)
    })
    await pageA.getByText('全部', { exact: true }).click()
    await rows.first().waitFor({ timeout: 10000 })
    return { rows: 3, emptyStateVerified: true, crossUserLeak: false }
  })

  // ===== N-2 详情展示 =====
  await step('N-2', '详情展示：Claim/族/申请/材料版本/revision/空历史与数据库逐项一致', async () => {
    await pageA.getByRole('link', { name: `#${f1.taskId}` }).click()
    await pageA.getByRole('heading', { name: `复核任务 #${f1.taskId}` }).waitFor({ timeout: 15000 })
    const body = await pageA.locator('.review-detail').innerText()
    const expectations = [
      f1.claimId,
      f1.claimFamilyId,
      `#${f1.applicationId}`,
      `v${f1.versionNo}`,
      `versionId ${f1.versionId}`,
      'r0',
      '待复核',
      '尚无复核结论',
      `族最新 v1 · 本任务引用 v1`
    ]
    for (const expected of expectations) {
      if (!body.includes(expected)) throw new Error(`详情缺少「${expected}」`)
    }
    const row = sql(
      `SELECT status, revision, application_version_id, material_version_no, referenced_claim_id FROM claim_review_tasks WHERE id=${f1.taskId}`
    ).split('\t')
    if (row[0] !== 'pending' || row[1] !== '0' || String(row[2]) !== String(f1.versionId)) {
      throw new Error(`数据库与页面不一致：${row.join('|')}`)
    }
    return { claimId: f1.claimId, revision: 0, records: 0, dbRow: row.join('|') }
  })

  // ===== N-3 正常提交（两种合法结论）=====
  await step('N-3a', '提交「材料需要更新」：页面 + 数据库 + 历史记录一致', async () => {
    await pageA.getByText('材料需要更新', { exact: true }).click()
    await pageA.locator('textarea').fill('E20N 材料表述与事实不一致，需要更新')
    await pageA.getByRole('button', { name: '提交结论' }).click()
    await pageA.getByText('任务已完成（需要更新）').waitFor({ timeout: 15000 })
    const body = await pageA.locator('.review-detail').innerText()
    if (!body.includes('r1')) throw new Error('页面未显示 r1')
    if (!body.includes('历史记录（只读，共 1 条）')) throw new Error('历史记录数量未变为 1')
    const row = sql(`SELECT status, revision, note, reviewed_by FROM claim_review_tasks WHERE id=${f1.taskId}`).split('\t')
    if (row[0] !== 'needs_update' || row[1] !== '1' || String(row[3]) !== String(userAId)) {
      throw new Error(`任务行不符：${row.join('|')}`)
    }
    const record = sql(`SELECT revision, status, note FROM claim_review_records WHERE task_id=${f1.taskId}`).split('\t')
    if (record[0] !== '1' || record[1] !== 'needs_update') throw new Error(`历史行不符：${record.join('|')}`)
    return { status: row[0], revision: row[1], records: 1 }
  })

  await step('N-3b', '提交「已复核」：第二任务独立落库', async () => {
    await pageA.goto(`${BASE}/reviews/${f2.taskId}`, { waitUntil: 'domcontentloaded' })
    await pageA.getByRole('heading', { name: `复核任务 #${f2.taskId}` }).waitFor({ timeout: 15000 })
    await pageA.getByText('已复核（看过）', { exact: true }).click()
    await pageA.getByRole('button', { name: '提交结论' }).click()
    await pageA.getByText('任务已完成（已复核）').waitFor({ timeout: 15000 })
    const row = sql(`SELECT status, revision FROM claim_review_tasks WHERE id=${f2.taskId}`).split('\t')
    if (row[0] !== 'reviewed' || row[1] !== '1') throw new Error(`任务行不符：${row.join('|')}`)
    return { status: row[0], revision: row[1] }
  })

  // ===== N-4 重复提交与终态 =====
  await step('N-4', '终态后页面不再提供提交入口；新一轮复核可见且互不影响', async () => {
    await pageA.goto(`${BASE}/reviews/${f1.taskId}`, { waitUntil: 'domcontentloaded' })
    await pageA.getByText('任务已完成（需要更新）').waitFor({ timeout: 15000 })
    if ((await pageA.getByRole('button', { name: '提交结论' }).count()) !== 0) {
      throw new Error('终态任务仍显示提交按钮')
    }
    // 新一轮：同一 (family, version) 重新发起（真实 API，业务允许）
    const newRound = okData(
      await api('/claim-reviews', {
        method: 'POST',
        token: tokenA,
        body: {
          claimFamilyId: f1.claimFamilyId,
          claimId: f1.claimId,
          applicationId: f1.applicationId,
          applicationVersionId: f1.versionId
        }
      }),
      '新一轮复核'
    )
    if (newRound.taskId === f1.taskId) throw new Error('新一轮返回了同一任务 id')
    const oldRow = sql(`SELECT status, revision FROM claim_review_tasks WHERE id=${f1.taskId}`).split('\t')
    if (oldRow[0] !== 'needs_update' || oldRow[1] !== '1') throw new Error('旧任务被改动')
    await pageA.goto(`${BASE}/reviews`, { waitUntil: 'domcontentloaded' })
    await pageA.locator('.el-table__body tbody tr').first().waitFor({ timeout: 15000 })
    const listText = await pageA.locator('.el-table__body').innerText()
    if (!listText.includes(`#${newRound.taskId}`) || !listText.includes('待复核')) {
      throw new Error('列表未显示新一轮待复核任务')
    }
    evidence.newRoundTaskId = newRound.taskId
    return { terminalFormHidden: true, newRoundTaskId: newRound.taskId, oldTaskUnchanged: true }
  })

  // ===== N-5 非法输入与业务拒绝 =====
  await step('N-5', '非法输入/越权访问：40412 页面提示；40001 由后端拒绝（前端 maxlength 上游拦截）', async () => {
    // (1) 不存在的任务 → 页面错误提示
    await pageA.goto(`${BASE}/reviews/999000111`, { waitUntil: 'domcontentloaded' })
    const alert = pageA.locator('.el-alert__title').first()
    await alert.waitFor({ timeout: 15000 })
    const alertText = await alert.innerText()
    if (!alertText.includes('复核任务不存在')) throw new Error(`错误提示不符：${alertText}`)

    // (2) 前端约束：说明框 maxlength=1000（超长输入在 UI 层被拦）
    await pageA.goto(`${BASE}/reviews/${evidence.newRoundTaskId}`, { waitUntil: 'domcontentloaded' })
    await pageA.locator('textarea').waitFor({ timeout: 15000 })
    const maxlength = await pageA.locator('textarea').getAttribute('maxlength')
    if (maxlength !== '1000') throw new Error(`textarea maxlength=${maxlength}`)

    // (3) 后端拒绝：非法结论 status=pending
    const invalidStatus = await api(`/claim-reviews/${evidence.newRoundTaskId}/records`, {
      method: 'POST',
      token: tokenA,
      body: { status: 'pending', note: 'x' }
    })
    if (invalidStatus.json?.code !== 40001) throw new Error(`非法结论未被 40001 拒绝：${invalidStatus.text.slice(0, 120)}`)

    // (4) 后端拒绝：note 超长 1001 字
    const tooLong = await api(`/claim-reviews/${evidence.newRoundTaskId}/records`, {
      method: 'POST',
      token: tokenA,
      body: { status: 'reviewed', note: 'x'.repeat(1001) }
    })
    if (tooLong.json?.code !== 40001) throw new Error(`超长说明未被 40001 拒绝：${tooLong.text.slice(0, 120)}`)

    // 两次拒绝都不得留下任何写入
    const row = sql(`SELECT status, revision FROM claim_review_tasks WHERE id=${evidence.newRoundTaskId}`).split('\t')
    const records = sql(`SELECT COUNT(*) FROM claim_review_records WHERE task_id=${evidence.newRoundTaskId}`)
    if (row[0] !== 'pending' || row[1] !== '0' || records !== '0') {
      throw new Error(`拒绝路径留下了写入：${row.join('|')} records=${records}`)
    }
    return { notFound: alertText, textareaMaxlength: maxlength, invalidStatus: 40001, tooLongNote: 40001, sideEffects: 'none' }
  })

  // ===== N-6 两个会话对同一任务提交 =====
  await step('N-6', '两个独立会话先后提交同一任务：服务端重读 revision，号段 1..n 连续且唯一', async () => {
    const ctxA2 = await browser.newContext()
    contexts.push(ctxA2)
    const pageA2 = await loginThroughUi(ctxA2, emails.a, `/reviews/${f3.taskId}`)
    await pageA2.getByRole('heading', { name: `复核任务 #${f3.taskId}` }).waitFor({ timeout: 15000 })

    await pageA.goto(`${BASE}/reviews/${f3.taskId}`, { waitUntil: 'domcontentloaded' })
    await pageA.getByRole('heading', { name: `复核任务 #${f3.taskId}` }).waitFor({ timeout: 15000 })
    const beforeA = await pageA.locator('.review-detail').innerText()
    const beforeA2 = await pageA2.locator('.review-detail').innerText()
    if (!beforeA.includes('r0') || !beforeA2.includes('r0')) throw new Error('两个会话未同时看到 r0')

    // 会话 1 提交
    await pageA.getByText('已复核（看过）', { exact: true }).click()
    await pageA.getByRole('button', { name: '提交结论' }).click()
    await pageA.getByText('任务已完成（已复核）').waitFor({ timeout: 15000 })

    // 会话 2 仍停在 r0 的旧页面（页面不会自动刷新），继续提交
    if (!(await pageA2.locator('.review-detail').innerText()).includes('r0')) {
      throw new Error('会话 2 的旧页面被意外刷新')
    }
    await pageA2.getByText('材料需要更新', { exact: true }).click()
    await pageA2.locator('textarea').fill('E20N 第二个会话的结论')
    await pageA2.getByRole('button', { name: '提交结论' }).click()
    await pageA2.getByText('任务已完成（需要更新）').waitFor({ timeout: 15000 })

    const revisions = sql(
      `SELECT GROUP_CONCAT(revision ORDER BY revision), COUNT(*), COUNT(DISTINCT revision) FROM claim_review_records WHERE task_id=${f3.taskId}`
    ).split('\t')
    const taskRow = sql(`SELECT status, revision FROM claim_review_tasks WHERE id=${f3.taskId}`).split('\t')
    if (revisions[0] !== '1,2' || revisions[1] !== '2' || revisions[2] !== '2') {
      throw new Error(`历史 revision 不符：${revisions.join('|')}`)
    }
    if (taskRow[1] !== '2' || taskRow[0] !== 'needs_update') throw new Error(`任务 revision 不符：${taskRow.join('|')}`)
    return {
      firstContext: 'r0 -> r1(reviewed)',
      secondContext: 'r0(旧页面) -> r2(needs_update)',
      dbRevisions: revisions[0],
      note: '客户端 DTO 不含 revision，冲突只能来自并发同时提交（服务层 40906），本节为顺序提交'
    }
  })

  // ===== N-7 多租户隔离 =====
  await step('N-7', '用户 B：列表不含 A 的任务；打开/提交 A 的任务均 40412；A 数据不变', async () => {
    const ctxB = await browser.newContext()
    contexts.push(ctxB)
    const pageB = await loginThroughUi(ctxB, emails.b, '/reviews')
    await pageB.locator('.el-table__body tbody tr').first().waitFor({ timeout: 15000 })
    const rowsB = pageB.locator('.el-table__body tbody tr')
    if ((await rowsB.count()) !== 1) throw new Error(`B 的列表应只有 1 行，实际 ${await rowsB.count()}`)
    const textB = await pageB.locator('.el-table__body').innerText()
    if (!textB.includes(f4.claimId)) throw new Error('B 看不到自己的任务')
    for (const fixture of [f1, f2, f3]) {
      if (textB.includes(fixture.claimId)) throw new Error('B 的列表泄露了 A 的任务')
    }
    // B 直接深链 A 的任务
    await pageB.goto(`${BASE}/reviews/${f3.taskId}`, { waitUntil: 'domcontentloaded' })
    const alertB = pageB.locator('.el-alert__title').first()
    await alertB.waitFor({ timeout: 15000 })
    const alertTextB = await alertB.innerText()
    if (!alertTextB.includes('复核任务不存在')) throw new Error(`B 的错误提示不符：${alertTextB}`)
    // B 用 API 提交 A 的任务
    const crossSubmit = await api(`/claim-reviews/${f3.taskId}/records`, {
      method: 'POST',
      token: tokenB,
      body: { status: 'reviewed', note: '越权' }
    })
    if (crossSubmit.json?.code !== 40412) throw new Error(`越权提交未被 40412 拒绝：${crossSubmit.text.slice(0, 120)}`)
    const aRow = sql(`SELECT status, revision FROM claim_review_tasks WHERE id=${f3.taskId}`).split('\t')
    const aRecords = sql(`SELECT COUNT(*) FROM claim_review_records WHERE task_id=${f3.taskId}`)
    if (aRow[1] !== '2' || aRecords !== '2') throw new Error('A 的数据被 B 改动')
    return { listRowsForB: 1, detailBlocked: alertTextB, apiSubmit: 40412, ownerDataUnchanged: true }
  })

  // ===== N-8 刷新与会话恢复 =====
  await step('N-8', '刷新后会话恢复（refresh cookie 轮换）且数据读回；无 cookie 时回到登录页', async () => {
    // 先完成一次全量加载（等详情渲染完成，避免"导航未落定就刷新"导致两次会话恢复抢同一
    // refresh token —— 单次使用轮换契约下会得到 40901），再模拟用户按 F5。
    await pageA.goto(`${BASE}/reviews/${f3.taskId}`, { waitUntil: 'domcontentloaded' })
    await pageA.getByRole('heading', { name: `复核任务 #${f3.taskId}` }).waitFor({ timeout: 15000 })
    await pageA.reload({ waitUntil: 'domcontentloaded' })
    await pageA.getByRole('heading', { name: `复核任务 #${f3.taskId}` }).waitFor({ timeout: 15000 })
    const body = await pageA.locator('.review-detail').innerText()
    if (!body.includes('r2') || !body.includes('历史记录（只读，共 2 条）')) {
      throw new Error('刷新后状态丢失')
    }
    // 全新上下文（无 cookie）访问受保护页 → 被路由守卫送回登录页
    const ctxAnonymous = await browser.newContext()
    contexts.push(ctxAnonymous)
    const pageAnon = await ctxAnonymous.newPage()
    await pageAnon.goto(`${BASE}/reviews`, { waitUntil: 'domcontentloaded' })
    await pageAnon.waitForURL((url) => url.pathname.startsWith('/login'), { timeout: 15000 })
    return { afterReload: 'r2 / 2 条历史', anonymousRedirect: new URL(pageAnon.url()).pathname }
  })
} catch (error) {
  log('E2E aborted:', error?.message ?? error)
} finally {
  evidence.failed = errors
  evidence.finishedAt = new Date().toISOString()
  try {
    for (const context of contexts) await context.close().catch(() => {})
    if (browser) await browser.close().catch(() => {})
  } catch (error) {
    log('关闭浏览器失败', error?.message ?? error)
  }

  // ===== 清理：按外键逆序，只针对本轮 RUN_ID 用户 =====
  const userScope = `(SELECT id FROM users WHERE email LIKE 'e20n-${RUN_ID}-%')`
  const cleanup = []
  const statements = [
    ['claim_review_records', `DELETE FROM claim_review_records WHERE user_id IN ${userScope}`],
    ['claim_review_tasks', `DELETE FROM claim_review_tasks WHERE user_id IN ${userScope}`],
    ['generation_claim_refs', `DELETE FROM generation_claim_refs WHERE user_id IN ${userScope}`],
    ['application_versions', `DELETE FROM application_versions WHERE user_id IN ${userScope}`],
    ['applications', `DELETE FROM applications WHERE user_id IN ${userScope}`],
    ['job_field_provenance', `DELETE FROM job_field_provenance WHERE job_id IN (SELECT id FROM jobs WHERE user_id IN ${userScope})`],
    ['jobs', `DELETE FROM jobs WHERE user_id IN ${userScope}`],
    ['claim_evidence', `DELETE FROM claim_evidence WHERE user_id IN ${userScope}`],
    ['claims', `DELETE FROM claims WHERE user_id IN ${userScope}`],
    ['action_logs', `DELETE FROM action_logs WHERE user_id IN ${userScope}`],
    ['user_profiles', `DELETE FROM user_profiles WHERE user_id IN ${userScope}`],
    ['user_sessions', `DELETE FROM user_sessions WHERE user_id IN ${userScope} ORDER BY id DESC`],
    ['users', `DELETE FROM users WHERE email LIKE 'e20n-${RUN_ID}-%'`]
  ]
  for (const [table, statement] of statements) {
    try {
      const affected = execFileSync(
        'docker',
        ['exec', '-i', '-e', 'MYSQL_PWD', 'jobpilot-mysql-test', 'mysql', '-uroot', '-N', '-B', 'jobpilot_test', '-e', `${statement}; SELECT ROW_COUNT();`],
        { encoding: 'utf8', env: process.env }
      ).trim().split('\n').pop()
      cleanup.push({ table, deleted: Number(affected) })
    } catch (error) {
      cleanup.push({ table, error: String(error?.message ?? error).slice(0, 200) })
    }
  }
  const residue = sql(
    `SELECT (SELECT COUNT(*) FROM users WHERE email LIKE 'e20n-${RUN_ID}-%')` +
      ` + (SELECT COUNT(*) FROM claim_review_tasks WHERE claim_family_id LIKE '%e20n-${RUN_ID}%')` +
      ` + (SELECT COUNT(*) FROM claims WHERE claim_family_id LIKE '%e20n-${RUN_ID}%')`
  )
  evidence.cleanup = { statements: cleanup, residue: Number(residue) }
  evidence.summary = {
    pass: results.filter((item) => item.status === 'PASS').length,
    fail: results.filter((item) => item.status === 'FAIL').length
  }
  writeFileSync(EVIDENCE_PATH, JSON.stringify(evidence, null, 2), 'utf8')
  log(`证据已写入 ${EVIDENCE_PATH}`)
  log(`汇总：PASS=${evidence.summary.pass} FAIL=${evidence.summary.fail} 残留=${residue}`)
  log('清理明细：', JSON.stringify(cleanup))
  if (errors.length > 0) process.exitCode = 1
}
