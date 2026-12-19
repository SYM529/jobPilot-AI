import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'

import { ApiError } from '../../api/errors'

/**
 * ApplicationDetailView 组件级单测（P2-5 扩展）。
 *
 * 覆盖：未登录/非法 id/404 状态；正常加载（详情 + 当前版本指针 + 审批状态 + 引用 + 时间线）；
 * 指针加载失败降级；无匹配时 JD 优化按钮禁用；生成草稿与版本上限；按 JD 优化简历；
 * 保存编辑（空白校验/成功/版本上限保留输入）；导出 DOCX/PDF 成功与失败；
 * 面试准备弹窗成功与 404；手动报告进展（撤回二次确认/取消/失败）；
 * 版本审查抽屉（正文 + 版本对比 + 引用追溯 + 证据定位成功/失败）。
 * 全部 API、router、auth store 替身化；子组件 ApprovalPanel/VerificationPanel 以 stub 隔离。
 */

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  route: {
    params: { applicationId: '3' } as Record<string, unknown>,
    fullPath: '/applications/3',
    query: {} as Record<string, unknown>
  },
  auth: { loadCurrentUser: vi.fn() },
  getAccessToken: vi.fn<() => string | null>(() => 'test-token'),
  refreshSession: vi.fn<() => Promise<boolean>>(async () => true),
  appsApi: {
    getApplication: vi.fn(),
    listApplicationVersions: vi.fn(),
    getApplicationVersion: vi.fn(),
    listCurrentVersions: vi.fn(),
    listGenerationRefs: vi.fn(),
    getVersionTrace: vi.fn(),
    getVersionDiff: vi.fn(),
    getApplicationTimeline: vi.fn(),
    reportApplicationProgress: vi.fn(),
    generateMaterial: vi.fn(),
    editApplicationContent: vi.fn(),
    exportApplicationVersion: vi.fn(),
    getInterviewPrep: vi.fn()
  },
  approvalsApi: { listApprovals: vi.fn() },
  claimsApi: { getEvidenceLocation: vi.fn() },
  jobsApi: { listJobs: vi.fn() },
  matchesApi: { listMatches: vi.fn() }
}))

vi.mock('vue-router', () => ({
  useRoute: () => mocks.route,
  useRouter: () => ({ push: mocks.push })
}))
vi.mock('../../api/auth', () => ({
  getAccessToken: mocks.getAccessToken,
  refreshSession: mocks.refreshSession
}))
vi.mock('../../stores/auth', () => ({ useAuthStore: () => mocks.auth }))
vi.mock('../../api/applications', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/applications')>()
  return {
    ...actual,
    getApplication: mocks.appsApi.getApplication,
    listApplicationVersions: mocks.appsApi.listApplicationVersions,
    getApplicationVersion: mocks.appsApi.getApplicationVersion,
    listCurrentVersions: mocks.appsApi.listCurrentVersions,
    listGenerationRefs: mocks.appsApi.listGenerationRefs,
    getVersionTrace: mocks.appsApi.getVersionTrace,
    getVersionDiff: mocks.appsApi.getVersionDiff,
    getApplicationTimeline: mocks.appsApi.getApplicationTimeline,
    reportApplicationProgress: mocks.appsApi.reportApplicationProgress,
    generateMaterial: mocks.appsApi.generateMaterial,
    editApplicationContent: mocks.appsApi.editApplicationContent,
    exportApplicationVersion: mocks.appsApi.exportApplicationVersion,
    getInterviewPrep: mocks.appsApi.getInterviewPrep
  }
})
vi.mock('../../api/approvals', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/approvals')>()
  return { ...actual, listApprovals: mocks.approvalsApi.listApprovals }
})
vi.mock('../../api/claims', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/claims')>()
  return { ...actual, getEvidenceLocation: mocks.claimsApi.getEvidenceLocation }
})
vi.mock('../../api/jobs', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/jobs')>()
  return { ...actual, listJobs: mocks.jobsApi.listJobs }
})
vi.mock('../../api/matches', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/matches')>()
  return { ...actual, listMatches: mocks.matchesApi.listMatches }
})

import ApplicationDetailView from '../ApplicationDetailView.vue'

const VERSION_V1 = {
  id: 5,
  applicationId: 3,
  versionNo: 1,
  kind: 'resume',
  cause: 'create',
  content: '旧版简历内容',
  contentHash: 'a'.repeat(64),
  generator: 'local-template-v1',
  createdAt: '2026-12-10T10:00:00'
}
const VERSION_V4 = {
  id: 7,
  applicationId: 3,
  versionNo: 4,
  kind: 'resume',
  cause: 'regenerate',
  content: '新版简历内容 v4',
  contentHash: 'b'.repeat(64),
  generator: 'jd-tailored-v1',
  createdAt: '2026-12-15T10:00:00'
}

const DETAIL = {
  id: 3,
  jobId: 14,
  resumeVersionId: 11,
  status: 'drafted',
  source: 'manual',
  notes: null,
  createdAt: '2026-12-10T09:00:00',
  updatedAt: '2026-12-15T10:00:00',
  appliedAt: null,
  completionSource: null,
  completionNote: null,
  failureReason: null,
  versions: [VERSION_V1, VERSION_V4],
  versionCount: 2,
  versionHistoryLostLikely: false,
  persistenceMode: 'jdbc'
}

const POINTERS = [{ kind: 'resume', versionId: 7, versionNo: 4 }]

const REFS = [
  {
    id: 1,
    applicationVersionId: 7,
    bulletIndex: 1,
    claimId: 'c_java',
    evidenceId: 'ev_1',
    role: 'primary',
    createdAt: '2026-12-15T10:00:00'
  }
]

const APPROVALS = [
  {
    id: 9,
    applicationId: 3,
    applicationVersionId: 7,
    contentType: 'resume',
    versionNo: 4,
    contentHash: 'b'.repeat(64),
    status: 'approved',
    approvedAt: '2026-12-15T11:00:00',
    consumedAt: null,
    expiresAt: null,
    createdAt: '2026-12-15T11:00:00',
    persistence: 'database',
    reliable: true,
    notice: '已落库'
  }
]

const TIMELINE = [
  {
    time: '2026-12-10T09:00:00',
    type: 'application_created',
    label: '创建申请',
    detail: null,
    source: 'system',
    approvalId: null,
    derived: false
  },
  {
    time: '2026-12-15T10:30:00',
    type: 'progress_reported',
    label: '用户报告已投递',
    detail: '手动记录投递',
    source: 'user_reported',
    approvalId: null,
    derived: true
  }
]

const MATCH = {
  id: 7,
  jobId: 14,
  jobTitle: 'Java 后端工程师',
  resumeId: 9,
  resumeVersionId: 11,
  resumeVersionNo: 4,
  resumeTitle: '简历 v4',
  scoreTotal: 66.667,
  verdict: 'partially_matched',
  modelVersion: 'rules-mvp-2',
  weightConfigVersion: 'w1',
  createdAt: '2026-12-15T09:00:00'
}

const OUTCOME = {
  applicationId: 3,
  applicationVersionId: 8,
  kind: 'resume',
  versionNo: 5,
  generator: 'local-template-v1',
  content: '新草稿正文',
  contentHash: 'c'.repeat(64),
  sourceClaimIds: ['c_java'],
  applicationStatus: 'drafted',
  modelStatus: 'NOT_CONFIGURED',
  notice: '非人工批准、非已投递'
}

const PREP = {
  applicationId: 3,
  jobId: 14,
  jobTitle: 'Java 后端工程师',
  company: '云帆数据',
  matchId: 7,
  verdict: 'partially_matched',
  scoreText: '66.667',
  questionCount: 2,
  factBasedCount: 1,
  gapCount: 1,
  questions: [
    {
      requirementId: 'req-005',
      category: 'skill',
      level: 'must',
      requirementText: '熟悉 Spring Boot',
      verdict: 'matched',
      matchedKeywords: ['spring boot'],
      facts: [{ claimId: 'c_java', text: 'Java、Spring Boot、MySQL' }],
      question: '请结合项目说明你如何使用 Spring Boot？',
      starHint: 'STAR 提示：背景-任务-行动-结果',
      kind: 'fact_based'
    },
    {
      requirementId: 'req-007',
      category: 'domain',
      level: 'must',
      requirementText: '消息队列经验',
      verdict: 'missing',
      matchedKeywords: [],
      facts: [],
      question: '你是否使用过消息队列？',
      starHint: 'STAR 提示：如无相关事实，请如实说明',
      kind: 'gap'
    }
  ],
  notice: '本面试准备由规则基于已确认事实与既有匹配报告生成，仅作准备提示；不改写事实、不新增事实、不修改任何材料与状态。'
}

const TRACE = {
  applicationId: 3,
  versionId: 7,
  versionNo: 4,
  kind: 'resume',
  current: true,
  items: [
    {
      bulletIndex: 1,
      claimId: 'c_java',
      evidenceId: 'ev_1',
      role: 'primary',
      claimReadable: true,
      claimFamilyId: 'fam_1',
      claimVersionNo: 2,
      claimText: 'Java、Spring Boot、MySQL',
      verificationStatus: 'verified',
      claimSourceType: 'resume_parsed',
      identityStatus: 'confirmed',
      pendingIdentity: false,
      evidence: [
        {
          evidenceId: 'ev_1',
          evidenceType: 'resume_parsed',
          evidenceText: 'Java、Spring Boot、MySQL',
          page: 1,
          paragraph: 2,
          charStart: 10,
          charEnd: 30,
          resumeVersionId: 11,
          docPage: null,
          statementSource: null,
          matchesSnapshot: true
        }
      ],
      note: null
    }
  ]
}

const DIFF = {
  applicationId: 3,
  kind: 'resume',
  base: {
    versionId: 4,
    versionNo: 3,
    kind: 'resume',
    cause: 'user_edit',
    generator: 'local-template-v1',
    contentHash: 'd'.repeat(64),
    createdAt: '2026-12-14T10:00:00'
  },
  target: {
    versionId: 7,
    versionNo: 4,
    kind: 'resume',
    cause: 'regenerate',
    generator: 'jd-tailored-v1',
    contentHash: 'b'.repeat(64),
    createdAt: '2026-12-15T10:00:00'
  },
  contentChanged: true,
  contentHashEqual: false,
  addedLines: 1,
  removedLines: 1,
  unchangedLines: 1,
  linesTruncated: false,
  lines: [
    { type: 'unchanged', baseLineNo: 1, targetLineNo: 1, text: '标题' },
    { type: 'removed', baseLineNo: 2, targetLineNo: null, text: '旧行' },
    { type: 'added', baseLineNo: null, targetLineNo: 2, text: '新行' }
  ],
  addedClaimIds: ['c_new'],
  removedClaimIds: [],
  keptClaimIds: ['c_java'],
  referencesChanged: true,
  note: null
}

const REPORT_RESULT = {
  event: 'delivered',
  before: {
    id: 3,
    status: 'drafted',
    appliedAt: null,
    completionSource: null,
    completionNote: null,
    failureReason: null,
    updatedAt: '2026-12-15T10:00:00'
  },
  after: {
    id: 3,
    status: 'drafted',
    appliedAt: '2026-12-19T10:00:00',
    completionSource: 'user_reported',
    completionNote: '已手动投递',
    failureReason: null,
    updatedAt: '2026-12-19T10:00:00'
  },
  notice: '已记录投递（自述，未经平台验证）'
}

const LOCATION = {
  evidenceId: 'ev_1',
  evidenceType: 'resume_parsed',
  evidenceText: 'Java、Spring Boot、MySQL',
  claimId: 'c_java',
  claimFamilyId: 'fam_1',
  verificationStatus: 'verified',
  statementSource: null,
  resumeVersionId: 11,
  resumeId: 9,
  resumeTitle: '我的简历.pdf',
  versionNo: 4,
  locator: null,
  locatable: true,
  failureReason: null,
  contextText: '上下文',
  excerptStartInContext: 0,
  excerptEndInContext: 10,
  contentLength: 1234
}

function buttonByText(root: VueWrapper | DOMWrapper<Element>, label: string) {
  const button = root.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function mountDetail(): Promise<VueWrapper> {
  const wrapper = mount(ApplicationDetailView, {
    global: {
      plugins: [ElementPlus],
      stubs: { ApprovalPanel: true, VerificationPanel: true }
    }
  })
  await flushPromises()
  return wrapper
}

describe('ApplicationDetailView（组件）', () => {
  let confirmSpy: ReturnType<typeof vi.spyOn>

  beforeEach(() => {
    vi.clearAllMocks()
    mocks.route.params = { applicationId: '3' }
    mocks.route.fullPath = '/applications/3'
    mocks.getAccessToken.mockReturnValue('test-token')
    mocks.refreshSession.mockResolvedValue(true)
    mocks.auth.loadCurrentUser.mockResolvedValue(undefined)

    mocks.appsApi.getApplication.mockResolvedValue(DETAIL)
    mocks.appsApi.listApplicationVersions.mockResolvedValue([VERSION_V1, VERSION_V4])
    mocks.appsApi.getApplicationVersion.mockResolvedValue(VERSION_V4)
    mocks.appsApi.listCurrentVersions.mockResolvedValue(POINTERS)
    mocks.appsApi.listGenerationRefs.mockResolvedValue(REFS)
    mocks.appsApi.getVersionTrace.mockResolvedValue(TRACE)
    mocks.appsApi.getVersionDiff.mockResolvedValue(DIFF)
    mocks.appsApi.getApplicationTimeline.mockResolvedValue(TIMELINE)
    mocks.appsApi.reportApplicationProgress.mockResolvedValue(REPORT_RESULT)
    mocks.appsApi.generateMaterial.mockResolvedValue(OUTCOME)
    mocks.appsApi.editApplicationContent.mockResolvedValue({
      id: 9,
      applicationId: 3,
      versionNo: 5,
      kind: 'resume',
      cause: 'user_edit',
      content: '用户编辑后的正文',
      contentHash: 'e'.repeat(64),
      generator: null,
      createdAt: '2026-12-19T10:00:00'
    })
    mocks.appsApi.exportApplicationVersion.mockResolvedValue(new Blob(['PK']))
    mocks.appsApi.getInterviewPrep.mockResolvedValue(PREP)
    mocks.approvalsApi.listApprovals.mockResolvedValue(APPROVALS)
    mocks.claimsApi.getEvidenceLocation.mockResolvedValue(LOCATION)
    mocks.jobsApi.listJobs.mockResolvedValue({
      items: [
        {
          id: 14,
          title: 'Java 后端工程师',
          company: '云帆数据',
          location: '上海',
          salaryText: null,
          status: 'active',
          sourcePlatform: 'manual',
          sourceUrl: null,
          createdAt: '2026-12-10T09:00:00',
          updatedAt: '2026-12-10T09:00:00'
        }
      ],
      page: 1,
      pageSize: 100,
      total: 1,
      totalPages: 1
    })
    mocks.matchesApi.listMatches.mockResolvedValue({
      items: [MATCH],
      page: 1,
      pageSize: 1,
      total: 1,
      totalPages: 1
    })

    confirmSpy = vi.spyOn(ElMessageBox, 'confirm')
    confirmSpy.mockRejectedValue('cancel' as never)
    URL.createObjectURL = vi.fn(() => 'blob:mock')
    URL.revokeObjectURL = vi.fn()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('未登录：展示提示并可跳转登录页（带 redirect）', async () => {
    mocks.getAccessToken.mockReturnValue(null)
    mocks.refreshSession.mockResolvedValue(false)
    const wrapper = await mountDetail()

    expect(wrapper.text()).toContain('尚未登录')
    expect(mocks.appsApi.getApplication).not.toHaveBeenCalled()

    await buttonByText(wrapper, '去登录').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({
      name: 'login',
      query: { redirect: '/applications/3' }
    })
  })

  it('非法 applicationId：直接进入 notfound，不发起详情请求', async () => {
    mocks.route.params = { applicationId: 'abc' }
    const wrapper = await mountDetail()

    expect(wrapper.text()).toContain('申请不存在，或不属于当前账号。')
    expect(mocks.appsApi.getApplication).not.toHaveBeenCalled()
  })

  it('详情 404：显示「申请不存在」而非通用错误', async () => {
    mocks.appsApi.getApplication.mockRejectedValue(
      new ApiError({ kind: 'http', message: '申请不存在', code: 40409, httpStatus: 404 })
    )
    const wrapper = await mountDetail()

    expect(wrapper.text()).toContain('申请不存在，或不属于当前账号。')
    expect(wrapper.text()).not.toContain('加载失败')
  })

  it('加载成功：渲染详情、当前版本指针、审批状态、引用、时间线与 JD 优化入口', async () => {
    const wrapper = await mountDetail()
    const text = wrapper.text()

    expect(mocks.appsApi.getApplication).toHaveBeenCalledWith(3)
    expect(mocks.appsApi.listApplicationVersions).toHaveBeenCalledWith(3)
    expect(mocks.matchesApi.listMatches).toHaveBeenCalledWith({ jobId: 14, pageSize: 1 })
    expect(mocks.appsApi.listCurrentVersions).toHaveBeenCalledWith(3)
    expect(mocks.approvalsApi.listApprovals).toHaveBeenCalledWith(3)
    expect(mocks.appsApi.getApplicationTimeline).toHaveBeenCalledWith(3)
    expect(mocks.jobsApi.listJobs).toHaveBeenCalledWith({ pageSize: 100 })
    expect(mocks.appsApi.listGenerationRefs).toHaveBeenCalledWith(3, 7)

    expect(text).toContain('云帆数据 · Java 后端工程师')
    expect(text).toContain('当前版本 v4')
    expect(text).toContain('服务端指针 ID #7')
    expect(text).toContain('jd-tailored-v1')
    expect(text).toContain('新版简历内容 v4')
    expect(text).toContain('已批准（当前内容）')
    expect(text).toContain('未审批')
    expect(text).toContain('本版本 Claim 引用（1 条）')
    expect(text).toContain('c_java')
    expect(text).toContain('材料版本与事实引用已持久化到数据库（JDBC 模式），服务重启后仍保留。')

    // 匹配报告与 JD 优化提示
    expect(text).toContain('匹配报告（#7，partially_matched）')
    const jdButton = buttonByText(wrapper, '按 JD 优化简历')
    expect(jdButton.attributes('disabled')).toBeUndefined()

    // 时间线：系统记录 / 用户自述 / 派生标注
    expect(text).toContain('创建申请')
    expect(text).toContain('用户报告已投递')
    expect(text).toContain('系统记录')
    expect(text).toContain('用户自述')
    expect(text).toContain('由当前记录派生')
  })

  it('无匹配记录：按 JD 优化按钮禁用并如实提示需先发起匹配', async () => {
    mocks.matchesApi.listMatches.mockResolvedValue({
      items: [],
      page: 1,
      pageSize: 1,
      total: 0,
      totalPages: 0
    })
    const wrapper = await mountDetail()

    const jdButton = buttonByText(wrapper, '按 JD 优化简历')
    expect(jdButton.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain(
      '当前职位暂无匹配记录——先到「职位匹配」发起匹配，才能按 JD 优化简历。'
    )
  })

  it('当前版本指针加载失败：提示不可判定审批版本，历史行按「已被更新版本取代」展示', async () => {
    mocks.appsApi.listCurrentVersions.mockRejectedValue(
      new ApiError({ kind: 'http', message: '当前版本指针不可用', code: 50003, httpStatus: 500 })
    )
    const wrapper = await mountDetail()
    const text = wrapper.text()

    expect(text).toContain('当前版本指针加载失败，无法判定可审批版本')
    expect(text).toContain('当前版本指针不可用')
    expect(text).toContain('该申请还没有材料版本')
    // 页面仍可用（详情与版本列表已加载）
    expect(text).toContain('云帆数据 · Java 后端工程师')
    expect(text).toContain('已批准（已被更新版本取代）')
  })

  it('生成草稿（规则模板）：调用生成接口并展示草稿提示；版本上限展示专用文案', async () => {
    const wrapper = await mountDetail()

    await buttonByText(wrapper, '生成草稿（规则模板）').trigger('click')
    await flushPromises()

    expect(mocks.appsApi.generateMaterial).toHaveBeenCalledWith(3, 'resume', undefined, undefined)
    const text = wrapper.text()
    expect(text).toContain('已生成 v5 草稿（local-template-v1，规则模板非大模型，模型状态 NOT_CONFIGURED）')
    expect(text).toContain('草稿不等于批准')

    mocks.appsApi.generateMaterial.mockRejectedValue(
      new ApiError({ kind: 'business', message: '版本数量已达上限', code: 42211, httpStatus: 422 })
    )
    await buttonByText(wrapper, '生成草稿（规则模板）').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('该材料类型的版本已达上限（50 个），无法继续生成。')
    expect(wrapper.text()).toContain('如仍需新内容，请新建申请。')
  })

  it('按 JD 优化简历：以 jdTailored=true 与 matchId 调用生成并展示说明', async () => {
    mocks.appsApi.generateMaterial.mockResolvedValue({
      ...OUTCOME,
      generator: 'jd-tailored-v1',
      content: 'JD 优化草稿正文'
    })
    const wrapper = await mountDetail()

    await buttonByText(wrapper, '按 JD 优化简历').trigger('click')
    await flushPromises()

    expect(mocks.appsApi.generateMaterial).toHaveBeenCalledWith(3, 'resume', 7, undefined, true)
    expect(wrapper.text()).toContain('已生成 v5 JD 优化草稿（jd-tailored-v1）。')
    expect(wrapper.text()).toContain('事实原文未改写，仅按 JD 相关度重排并标注命中')
  })

  it('保存编辑：空白内容本地拦截；保存成功展示新版本；版本上限保留输入并给专用提示', async () => {
    const wrapper = await mountDetail()
    const editTextarea = wrapper.find('textarea')

    await editTextarea.setValue('   ')
    await buttonByText(wrapper, '保存为新版本').trigger('click')
    await flushPromises()
    expect(mocks.appsApi.editApplicationContent).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('材料内容不能为空白')

    await editTextarea.setValue('用户编辑后的正文')
    await buttonByText(wrapper, '保存为新版本').trigger('click')
    await flushPromises()
    expect(mocks.appsApi.editApplicationContent).toHaveBeenCalledWith(3, 'resume', '用户编辑后的正文')
    expect(wrapper.text()).toContain('已保存为版本 v5（简历材料），历史版本原样保留')

    mocks.appsApi.editApplicationContent.mockRejectedValue(
      new ApiError({ kind: 'business', message: '版本已达上限', code: 42211, httpStatus: 422 })
    )
    await editTextarea.setValue('仍需保留的编辑内容')
    await buttonByText(wrapper, '保存为新版本').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('该材料类型的版本已达上限（50 个），无法再保存为新版本。')
    expect(wrapper.text()).toContain('你当前的编辑内容仍保留在下方输入框中（不会丢失）')
    expect((wrapper.find('textarea').element as HTMLTextAreaElement).value).toBe('仍需保留的编辑内容')
  })

  it('导出 DOCX/PDF：下载并提示成功；失败展示服务端错误文案', async () => {
    const wrapper = await mountDetail()

    await buttonByText(wrapper, '导出 DOCX').trigger('click')
    await flushPromises()
    expect(mocks.appsApi.exportApplicationVersion).toHaveBeenCalledWith(3, 7, 'docx')
    expect(URL.createObjectURL).toHaveBeenCalled()
    expect(wrapper.text()).toContain('已导出 v4 DOCX（内容来自服务端当前版本原文，未改写）。')

    mocks.appsApi.exportApplicationVersion.mockRejectedValue(
      new ApiError({ kind: 'http', message: '导出服务暂时不可用', code: 50004, httpStatus: 500 })
    )
    await buttonByText(wrapper, '导出 PDF').trigger('click')
    await flushPromises()

    expect(mocks.appsApi.exportApplicationVersion).toHaveBeenLastCalledWith(3, 7, 'pdf')
    expect(wrapper.text()).toContain('导出服务暂时不可用')
  })

  it('面试准备：打开弹窗渲染题目/事实支撑/差距题与声明；404 时展示真实错误', async () => {
    const wrapper = await mountDetail()

    await buttonByText(wrapper, '面试准备').trigger('click')
    await flushPromises()
    expect(mocks.appsApi.getInterviewPrep).toHaveBeenCalledWith(3)

    let text = wrapper.text()
    expect(text).toContain('共 2 题（事实支撑 1 / 差距 1）')
    expect(text).toContain('请结合项目说明你如何使用 Spring Boot？')
    expect(text).toContain('事实支撑')
    expect(text).toContain('差距题')
    expect(text).toContain('可用事实：Java、Spring Boot、MySQL')
    expect(text).toContain('本面试准备由规则基于已确认事实与既有匹配报告生成')

    mocks.appsApi.getInterviewPrep.mockRejectedValue(
      new ApiError({ kind: 'http', message: '该职位尚无匹配报告，无法生成面试准备', code: 40405, httpStatus: 404 })
    )
    await buttonByText(wrapper, '面试准备').trigger('click')
    await flushPromises()
    text = wrapper.text()
    expect(text).toContain('该职位尚无匹配报告，无法生成面试准备')
  })

  it('手动报告进展：已投递直接记录并刷新详情/时间线；撤回需二次确认（取消不请求）', async () => {
    const wrapper = await mountDetail()

    const reportCard = wrapper.findAll('.el-card').find((card) =>
      card.text().includes('手动记录申请进展')
    )
    expect(reportCard).toBeTruthy()
    await reportCard!.find('textarea').setValue('已手动投递')
    await buttonByText(reportCard!, '报告已投递').trigger('click')
    await flushPromises()

    expect(mocks.appsApi.reportApplicationProgress).toHaveBeenCalledWith(3, 'delivered', {
      appliedAt: undefined,
      note: '已手动投递'
    })
    expect(mocks.appsApi.getApplication).toHaveBeenCalledTimes(2)
    expect(mocks.appsApi.getApplicationTimeline).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('报告已投递成功：已记录投递（自述，未经平台验证）')

    // 选择「撤回」：取消二次确认不发起请求
    const withdrawRadio = wrapper
      .findAll('.el-radio-button')
      .find((item) => item.text().trim() === '撤回')
    expect(withdrawRadio).toBeTruthy()
    await withdrawRadio!.find('input[type="radio"]').setValue(true)
    await flushPromises()
    await buttonByText(reportCard!, '撤回申请').trigger('click')
    await flushPromises()
    expect(confirmSpy).toHaveBeenCalled()
    expect(mocks.appsApi.reportApplicationProgress).toHaveBeenCalledTimes(1)

    // 确认撤回：发起请求；失败展示真实错误文案
    confirmSpy.mockResolvedValue('confirm' as never)
    mocks.appsApi.reportApplicationProgress.mockRejectedValue(
      new ApiError({ kind: 'business', message: '该申请已处于终态，不能变更', code: 42206, httpStatus: 422 })
    )
    await buttonByText(reportCard!, '撤回申请').trigger('click')
    await flushPromises()
    expect(mocks.appsApi.reportApplicationProgress).toHaveBeenLastCalledWith(3, 'withdrawn', {
      appliedAt: undefined,
      note: undefined
    })
    expect(reportCard!.text()).toContain('该申请已处于终态，不能变更')
  })

  it('版本审查抽屉：查看正文加载版本/对比/追溯，展示差异与证据定位成功/失败', async () => {
    const wrapper = await mountDetail()

    const viewButtons = wrapper.findAll('button').filter((b) => b.text().trim() === '查看正文')
    expect(viewButtons.length).toBe(2)
    await viewButtons[1].trigger('click')
    await flushPromises()

    expect(mocks.appsApi.getApplicationVersion).toHaveBeenCalledWith(3, 7)
    expect(mocks.appsApi.getVersionTrace).toHaveBeenCalledWith(3, 7)
    expect(mocks.appsApi.getVersionDiff).toHaveBeenCalledWith(3, 7)

    let text = wrapper.text()
    expect(text).toContain('材料正文（完整）')
    expect(text).toContain('新版简历内容 v4')
    expect(text).toContain('与上一版对比')
    expect(text).toContain('content_hash 已变化——审批绑定哈希，新内容需要重新批准')
    expect(text).toContain('新增 c_new')
    expect(text).toContain('事实原文：Java、Spring Boot、MySQL')
    expect(text).toContain('与快照一致')
    expect(text).toContain('第 1 页 · 字符 10–30 · 第 2 段（1-based）')

    await buttonByText(wrapper, '查看原文定位上下文（E.13）').trigger('click')
    await flushPromises()
    expect(mocks.claimsApi.getEvidenceLocation).toHaveBeenCalledWith('ev_1')
    expect(wrapper.text()).toContain('来源：我的简历.pdf · 版本 v4 · 原文共 1234 字符')

    mocks.claimsApi.getEvidenceLocation.mockRejectedValue(
      new ApiError({ kind: 'http', message: '证据定位接口不可用', code: 50005, httpStatus: 500 })
    )
    await buttonByText(wrapper, '查看原文定位上下文（E.13）').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('证据定位接口不可用')
  })
})
