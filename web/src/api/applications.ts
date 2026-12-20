/**
 * 申请 API 客户端（E.6-A）。
 *
 * 边界：
 * - 所有内容来自真实 API；创建/编辑只有真实响应才算成功，不做本地假装成功；
 * - 申请列表的公司/职位名称由前端用已加载的职位列表映射（applications 只存 jobId）；
 * - 材料版本/引用的持久化边界以服务端 `persistenceMode` 为准：
 *   `memory` 时重启丢失，`jdbc` 时已落库保留——前端不写死某一种模式；
 * - 本阶段无任何自动投递/外部动作端点。
 */

import { AI_REQUEST_TIMEOUT_MS, http, request } from './http'
import { ApiError } from './errors'

/**
 * 材料版本容量上限的专用业务码（E.10-C / N-8，与后端
 * `ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED` 一致）。
 *
 * 为什么前端要认识这个码：后端消息已经写明"已达上限（50）"，但页面需要给出
 * <b>下一步动作</b>（新建申请 / 继续用现有版本），仅靠通用错误文案做不到；
 * 也不能靠匹配 message 文本（后端改文案即失效）。
 */
export const APPLICATION_VERSION_LIMIT_CODE = 42211

/** 是否为"材料版本数量已达上限"（HTTP 422 / code 42211）。 */
export function isVersionLimitError(error: unknown): boolean {
  return error instanceof ApiError && error.code === APPLICATION_VERSION_LIMIT_CODE
}

/** 申请列表项。 */
export interface ApplicationSummary {
  id: number
  jobId: number
  resumeVersionId: number | null
  status: string
  source: string
  createdAt: string
  updatedAt: string
}

/** 申请材料版本。 */
export interface ApplicationVersionView {
  id: number
  applicationId: number
  versionNo: number
  kind: string
  /** 版本产生原因：create / user_edit / refine / regenerate（E.10-C / N-6：后端已返回）。 */
  cause: string
  content: string
  contentHash: string
  generator: string | null
  createdAt: string
}

/** 事实引用快照（记录引用时点的 Claim 版本级 ID）。 */
export interface GenerationRefView {
  id: number
  applicationVersionId: number
  bulletIndex: number
  claimId: string
  evidenceId: string | null
  role: string
  createdAt: string
}

/** 申请详情。 */
export interface ApplicationDetail {
  id: number
  jobId: number
  resumeVersionId: number | null
  status: string
  source: string
  notes: string | null
  createdAt: string
  updatedAt: string
  /** E.16：用户自述投递时间（真实列值；null = 未记录投递）。 */
  appliedAt: string | null
  /** E.16：完成来源 user_reported / platform_verified；null = 来源未记录（不得推断为平台验证）。 */
  completionSource: string | null
  completionNote: string | null
  failureReason: string | null
  versions: ApplicationVersionView[]
  versionCount: number
  /** true = 版本历史可能因服务重启/异常丢失（服务端启发式；JDBC 模式恒为 false）。 */
  versionHistoryLostLikely: boolean
  /** 当前存储模式：memory / jdbc（据此如实展示持久化边界）。 */
  persistenceMode: string
}

export async function createApplication(payload: {
  jobId: number
  resumeVersionId?: number
  jobMatchId?: number
  content?: string
  notes?: string
}): Promise<ApplicationDetail> {
  return request<ApplicationDetail>({ method: 'post', url: '/applications', data: payload })
}

export async function listApplications(params?: {
  page?: number
  pageSize?: number
  status?: string
}): Promise<ApplicationSummary[]> {
  return request<ApplicationSummary[]>({ method: 'get', url: '/applications', params })
}

export async function getApplication(applicationId: number): Promise<ApplicationDetail> {
  return request<ApplicationDetail>({
    method: 'get',
    url: `/applications/${applicationId}`
  })
}

export async function listApplicationVersions(
  applicationId: number
): Promise<ApplicationVersionView[]> {
  return request<ApplicationVersionView[]>({
    method: 'get',
    url: `/applications/${applicationId}/versions`
  })
}

/**
 * 单版本详情（E.10-C / N-6：复用既有端点，不新增接口）。
 *
 * 返回完整正文 + cause + generator + 哈希；后端按认证上下文 userId 做租户隔离，
 * 跨用户返回 40409/40410，前端无需（也不能）传 userId。
 */
export async function getApplicationVersion(
  applicationId: number,
  versionId: number
): Promise<ApplicationVersionView> {
  return request<ApplicationVersionView>({
    method: 'get',
    url: `/applications/${applicationId}/versions/${versionId}`
  })
}

/**
 * 生成结果（E.6-E 接入；后端 E.6-B1-a 契约）。
 *
 * `modelStatus=NOT_CONFIGURED`：当前为本地规则模板生成（非大模型）；
 * `applicationStatus=drafted` 与 notice 明确"非人工批准、非已投递"——
 * 生成成功只是草稿，必须由用户编辑/审批。
 */
export interface GenerationOutcome {
  applicationId: number
  applicationVersionId: number
  kind: string
  versionNo: number
  generator: string
  content: string
  contentHash: string
  sourceClaimIds: string[]
  applicationStatus: string
  modelStatus: string
  notice: string
}

/**
 * 生成材料草稿（本地规则模板；需要已确认事实，否则 422 42207）。
 *
 * `hrMessage` 仅 `kind=reply` 允许，作为**不可信输入**提交：服务端只用它触发
 * 安全确认语，不会把原文回显或写入材料正文。
 */
export async function generateMaterial(
  applicationId: number,
  kind: string,
  matchId?: number,
  hrMessage?: string,
  jdTailored = false
): Promise<GenerationOutcome> {
  return request<GenerationOutcome>({
    method: 'post',
    url: `/applications/${applicationId}/generate`,
    data: {
      kind,
      matchId: matchId ?? null,
      hrMessage: hrMessage ?? null,
      jdTailored
    },
    timeout: AI_REQUEST_TIMEOUT_MS
  })
}

/**
 * 导出材料版本（docx / pdf 字节流，ATS 友好）。
 *
 * 复用同一 axios 实例：鉴权头与 401 刷新重放一致；响应为二进制（不走 JSON 信封）。
 * 文件名由后端 Content-Disposition 给出，前端另行传入用于本地保存。
 */
export async function exportApplicationVersion(
  applicationId: number,
  versionId: number,
  format: 'docx' | 'pdf'
): Promise<Blob> {
  const response = await http.request<Blob>({
    method: 'get',
    url: `/applications/${applicationId}/versions/${versionId}/export`,
    params: { format },
    responseType: 'blob'
  })
  return response.data
}

/** 编辑申请材料 = 追加新版本（服务端为准；历史不可覆盖）。 */
export async function editApplicationContent(
  applicationId: number,
  kind: string,
  content: string
): Promise<ApplicationVersionView> {
  return request<ApplicationVersionView>({
    method: 'put',
    url: `/applications/${applicationId}/content`,
    data: { kind, content }
  })
}

/** 引用快照（无引用 = 尚未追溯内容）。 */
export async function listGenerationRefs(
  applicationId: number,
  versionId: number
): Promise<GenerationRefView[]> {
  return request<GenerationRefView[]>({
    method: 'get',
    url: `/applications/${applicationId}/generation-refs`,
    params: { versionId }
  })
}

/**
 * 为职位"创建或获取"申请（E.11 / E11-5）。
 *
 * 幂等：同一职位只有一条申请（`uk_applications_user_job`），已存在时后端返回既有记录并
 * 置 `created=false`。前端只传 jobId——userId 由认证上下文决定，content 为空草稿，
 * 材料必须走既有生成流程（本接口不生成、不批准、不投递）。
 */
export interface EnsuredApplication {
  applicationId: number
  jobId: number
  status: string
  created: boolean
  /** 库中现绑定的简历版本 id（未绑定为 null）。 */
  resumeVersionId?: number | null
}

/**
 * 为职位取用（创建或复用）申请。可选传入 resumeVersionId：新建时绑定；
 * 已有但尚未绑定时由服务端补写绑定；已绑定不覆盖（幂等）。
 */
export async function ensureApplicationForJob(
  jobId: number,
  resumeVersionId?: number | null
): Promise<EnsuredApplication> {
  const data = resumeVersionId != null && resumeVersionId > 0 ? { resumeVersionId } : undefined
  return request<EnsuredApplication>({
    method: 'post',
    url: `/applications/by-job/${jobId}`,
    data
  })
}

export const statusLabels: Record<string, string> = {
  drafted: '草稿',
  reviewed: '已复核',
  approved: '已批准',
  user_action_required: '需要操作',
  completed: '已完成',
  failed: '失败',
  withdrawn: '已撤回'
}

export const kindLabels: Record<string, string> = {
  resume: '简历材料',
  cover: '求职信',
  greeting: '打招呼语',
  reply: '回复'
}

/** 版本产生原因文案（cause 四值，Q-17 冻结）。 */
export const causeLabels: Record<string, string> = {
  create: '创建',
  user_edit: '用户编辑',
  refine: '精修',
  regenerate: '重新生成'
}

// ------------------------------------------------------------------
// E.15：求职材料工作区（只读聚合端点）
// ------------------------------------------------------------------

/**
 * 材料工作区列表项（E15-2）。
 *
 * 职位名/公司由后端按认证上下文读取；取不到为 null（前端如实显示"职位 #id"，不编造）。
 * 所有字段来自真实后端数据，前端不做"看起来像"的补齐。
 */
export interface MaterialOverview {
  applicationId: number
  jobId: number
  jobTitle: string | null
  company: string | null
  resumeVersionId: number | null
  status: string
  source: string
  createdAt: string
  updatedAt: string
  /** 最近版本时间；无版本时为 null（不拿 updatedAt 伪装成版本时间）。 */
  latestVersionAt: string | null
  /** E.16：用户自述投递时间；null = 未记录投递（不编造）。 */
  appliedAt: string | null
  /** E.16：完成来源；null = 来源未记录。 */
  completionSource: string | null
  materials: MaterialKindState[]
}

/** 某材料类型的当前状态（E15-2 / E15-4）。 */
export interface MaterialKindState {
  kind: string
  /** 服务端当前版本指针——前端据此判定"当前版本"，不按最大 versionNo 自行推断。 */
  currentVersionId: number
  currentVersionNo: number
  cause: string
  generator: string | null
  createdAt: string
  versionCount: number
  /** 真实审批状态 approved / voided / consumed；null = 尚无审批（不伪装成已批准）。 */
  approvalStatus: string | null
  /** 展示派生信号：APPROVED 但 expiresAt 已过；不改数据库状态枚举。 */
  approvalExpired: boolean
  approvalId: number | null
}

/** 服务端当前版本指针（E15-4）。 */
export interface CurrentVersionPointer {
  kind: string
  versionId: number
  versionNo: number
}

/** 证据定位四要素（均可为 null；paragraph 1-based 且可为 null，不折算成 0）。 */
export interface TraceEvidence {
  evidenceId: string
  evidenceType: string
  evidenceText: string
  page: number | null
  paragraph: number | null
  charStart: number | null
  charEnd: number | null
  resumeVersionId: number | null
  docPage: number | null
  statementSource: string | null
  matchesSnapshot: boolean
}

/** 单条引用追溯（E15-6：版本自己的引用快照 + 事实/证据层）。 */
export interface TraceEntry {
  bulletIndex: number
  claimId: string
  evidenceId: string | null
  role: string
  /** 事实版本已不存在/软删除时为 false，此时 claimText 等为 null，note 说明原因。 */
  claimReadable: boolean
  claimFamilyId: string | null
  claimVersionNo: number | null
  claimText: string | null
  verificationStatus: string | null
  claimSourceType: string | null
  identityStatus: string | null
  /** 身份待定：历史材料可能引用过它，展示时必须标注，不当作正常已验证事实。 */
  pendingIdentity: boolean
  evidence: TraceEvidence[]
  note: string | null
}

/** 某材料版本的追溯结果。 */
export interface MaterialTrace {
  applicationId: number
  versionId: number
  versionNo: number
  kind: string
  /** 是否服务端当前版本（由后端 findCurrent 判定）。 */
  current: boolean
  items: TraceEntry[]
}

/** 材料工作区列表（只读；与 /applications 同一分页口径）。 */
export async function listMaterialsOverview(params?: {
  page?: number
  pageSize?: number
  status?: string
}): Promise<MaterialOverview[]> {
  return request<MaterialOverview[]>({
    method: 'get',
    url: '/materials/overview',
    params
  })
}

/** 服务端当前版本指针（E15-4：前端不得自行推断）。 */
export async function listCurrentVersions(
  applicationId: number
): Promise<CurrentVersionPointer[]> {
  return request<CurrentVersionPointer[]>({
    method: 'get',
    url: `/applications/${applicationId}/current-versions`
  })
}

/**
 * 材料版本引用追溯（E15-6）。
 *
 * 历史版本读取它自己的引用快照；定位失败的真实原因由页面按需调用
 * `getEvidenceLocation`（E.13）获取，本接口不猜测、不伪造。
 */
export async function getVersionTrace(
  applicationId: number,
  versionId: number
): Promise<MaterialTrace> {
  return request<MaterialTrace>({
    method: 'get',
    url: `/applications/${applicationId}/versions/${versionId}/trace`
  })
}

/**
 * 版本对比（E.20-A）：正文行级差异 + 引用集合差异。
 *
 * <p>为什么需要：审批绑定 `content_hash`，批准前必须能看清"这一版相对上一版改了什么"。
 * `base` 为 null 表示该材料类型没有更早的版本（后端 `note` 会说明），
 * 此时 `lines` 为空而不是"整篇新增"。
 */
export interface VersionDiffPointer {
  versionId: number
  versionNo: number
  kind: string
  cause: string
  generator: string | null
  contentHash: string
  createdAt: string
}

export interface VersionDiffLine {
  /** unchanged / added / removed */
  type: string
  baseLineNo: number | null
  targetLineNo: number | null
  text: string
}

export interface VersionDiff {
  applicationId: number
  kind: string
  base: VersionDiffPointer | null
  target: VersionDiffPointer
  /** 以 content_hash 为准（行差分只是展示）；无基准时恒 false */
  contentChanged: boolean
  contentHashEqual: boolean
  addedLines: number
  removedLines: number
  unchangedLines: number
  /** 明细被截断时统计仍为全量 */
  linesTruncated: boolean
  lines: VersionDiffLine[]
  addedClaimIds: string[]
  removedClaimIds: string[]
  keptClaimIds: string[]
  referencesChanged: boolean
  note: string | null
}

/** 取某版本与基准版本的差异；省略 baseVersionId 时后端取同类型上一版。 */
export async function getVersionDiff(
  applicationId: number,
  versionId: number,
  baseVersionId?: number
): Promise<VersionDiff> {
  return request<VersionDiff>({
    method: 'get',
    url: `/applications/${applicationId}/versions/${versionId}/diff`,
    params: baseVersionId === undefined ? undefined : { baseVersionId }
  })
}

/**
 * 审批状态展示文案（E15-9）：只使用后端真实枚举 + 明确的派生信号，
 * 不新增数据库状态，不混淆"材料生成状态 ≠ 审批状态 ≠ 投递状态"。
 */
export function materialApprovalText(state: MaterialKindState): string {
  if (state.approvalStatus === null) return '未审批（草稿）'
  if (state.approvalStatus === 'approved') {
    return state.approvalExpired ? '已批准（已过期）' : '已批准'
  }
  if (state.approvalStatus === 'voided') return '已作废'
  if (state.approvalStatus === 'consumed') return '已消费'
  return state.approvalStatus
}

/** 审批状态标签类型（仅用于展示，不改业务语义）。 */
export function materialApprovalTagType(
  state: MaterialKindState
): 'success' | 'warning' | 'info' | 'danger' {
  if (state.approvalStatus === null) return 'info'
  if (state.approvalStatus === 'approved') {
    return state.approvalExpired ? 'warning' : 'success'
  }
  if (state.approvalStatus === 'voided') return 'danger'
  return 'info'
}

/** 证据定位页码 / 字符区间 / 证明材料页码（不含段落，段落单独展示）。 */
export function traceLocatorText(evidence: TraceEvidence): string {
  const parts: string[] = []
  parts.push(evidence.page === null ? '页码：不可用' : `第 ${evidence.page} 页`)
  if (evidence.charStart !== null && evidence.charEnd !== null) {
    parts.push(`字符 ${evidence.charStart}–${evidence.charEnd}`)
  }
  if (evidence.docPage !== null) parts.push(`证明材料页码 ${evidence.docPage}`)
  return parts.join(' · ')
}

/** paragraph 为 null 时如实提示（1-based，不折算成 0 或 1）。 */
export function traceParagraphText(paragraph: number | null): string {
  return paragraph === null ? '段落：无法确定（允许为空）' : `第 ${paragraph} 段（1-based）`
}

// ------------------------------------------------------------------
// E.16：求职申请跟踪（时间线 + 用户报告进展）
// ------------------------------------------------------------------

/** 完成来源展示（E16-9：只有两种语义；null = 来源未记录，不得推断为平台验证）。 */
export function completionSourceText(source: string | null): string {
  if (source === 'user_reported') return '用户自述（未经平台验证）'
  if (source === 'platform_verified') return '平台验证'
  return '来源未记录'
}

/** 申请活动时间线事件（E16-8：每条都有真实时间与来源）。 */
export interface TimelineEvent {
  time: string
  /** application_created / material_version / approval_audit / progress_reported */
  type: string
  label: string
  detail: string | null
  /** system = 系统记录；user_reported = 用户自述（不混同）。 */
  source: string
  approvalId: number | null
  /** true = 事件由申请当前真实记录派生（进展审计不可用时的补充展示）。 */
  derived: boolean
}

/** 报告前后的申请状态快照（弥补进展审计不可用时的展示）。 */
export interface ApplicationStateView {
  id: number
  status: string
  appliedAt: string | null
  completionSource: string | null
  completionNote: string | null
  failureReason: string | null
  updatedAt: string
}

/** 报告结果（before/after + 如实提示）。 */
export interface ReportResult {
  event: string
  before: ApplicationStateView
  after: ApplicationStateView
  notice: string
}

/** 申请活动时间线（只读；后端按认证上下文隔离）。 */
export async function getApplicationTimeline(
  applicationId: number
): Promise<TimelineEvent[]> {
  return request<TimelineEvent[]>({
    method: 'get',
    url: `/applications/${applicationId}/timeline`
  })
}

/**
 * 用户报告申请进展（全部为 user_reported 自述）。
 *
 * event=delivered：记录投递（不改申请状态）；completed/failed/withdrawn：回填终态。
 * 不传任何来源参数——来源由服务端固定 user_reported，前端无法（也不允许）
 * 把用户自述标记为平台验证。
 */
export async function reportApplicationProgress(
  applicationId: number,
  event: 'delivered' | 'completed' | 'failed' | 'withdrawn',
  options?: { appliedAt?: string; note?: string }
): Promise<ReportResult> {
  return request<ReportResult>({
    method: 'post',
    url: `/applications/${applicationId}/report`,
    data: {
      event,
      appliedAt: options?.appliedAt ?? null,
      note: options?.note ?? null
    }
  })
}

/** 时间线事件类型 → 展示标签（服务端 label 已含真实摘要，此处仅做类型级标注）。 */
export function timelineSourceTagType(
  source: string
): 'info' | 'warning' | 'success' {
  return source === 'user_reported' ? 'warning' : 'info'
}

// ------------------------------------------------------------------
// 材料核验（Verifier）：程序检查 + 语义审查三态（只读、按需计算）
// ------------------------------------------------------------------

/** 三态：passed / needs_review / failed（后端冻结三值）。 */
export type VerificationStatus = 'passed' | 'needs_review' | 'failed'

/** 语义审查结构化问题。 */
export interface VerificationIssue {
  location: string
  problem: string
  severity: string
  fix: string
}

/** 程序检查结果（确定性代码，非 LLM）。 */
export interface VerificationProgramCheck {
  /** 阻断性错误（存在即 failed）。 */
  errors: string[]
  /** 非阻断提示（存在即 needs_review）。 */
  warnings: string[]
  /** 无引用事实行（存在即 needs_review）。 */
  unverifiedTokens: string[]
}

/** 语义审查结果。 */
export interface VerificationSemanticReview {
  /** STRUCTURAL_ONLY = LLM 未接入，结构替代；LLM = 真实语义审查。 */
  mode: string
  /** CLEAN / MINOR_ISSUES / MUST_FIX / UNCERTAIN。 */
  status: string
  issues: VerificationIssue[]
  note: string
}

/** 材料核验报告（绑定版本与 content_hash；不持久化）。 */
export interface VerificationReport {
  status: string
  applicationId: number
  versionId: number
  versionNo: number
  kind: string
  contentHash: string
  programCheck: VerificationProgramCheck
  semanticReview: VerificationSemanticReview
  verifiedAt: string
}

/**
 * 核验指定材料版本（只读）。
 *
 * 后端按认证上下文做租户隔离，跨用户/不存在统一 40410；本接口不写状态、
 * 不触发审批，报告不持久化——正文或事实变化后需要重新核验。
 */
export async function getVersionVerification(
  applicationId: number,
  versionId: number
): Promise<VerificationReport> {
  return request<VerificationReport>({
    method: 'get',
    url: `/applications/${applicationId}/versions/${versionId}/verification`,
    timeout: AI_REQUEST_TIMEOUT_MS
  })
}

/** 面试准备：一条可引用的事实片段（claimId 为空 = 纯简历摘录证据）。 */
export interface InterviewFactSnippet {
  claimId: string | null
  text: string
}

/** 面试准备：一道题（kind: fact_based 事实支撑题 | gap 差距题）。 */
export interface InterviewQuestionItem {
  requirementId: string
  category: string
  level: string
  requirementText: string
  verdict: string
  matchedKeywords: string[]
  facts: InterviewFactSnippet[]
  question: string
  starHint: string
  kind: string
}

/** 面试准备结果（只读，不落库、不修改任何材料）。 */
export interface InterviewPrep {
  applicationId: number
  jobId: number
  jobTitle: string
  company: string
  matchId: number | null
  verdict: string
  scoreText: string
  questionCount: number
  factBasedCount: number
  gapCount: number
  questions: InterviewQuestionItem[]
  notice: string
}

/**
 * 面试准备（只读）：基于已确认事实 + 该职位最新匹配报告的确定性问答草稿。
 * 该职位尚无匹配报告时 404（需先发起匹配）。
 */
export async function getInterviewPrep(applicationId: number): Promise<InterviewPrep> {
  return request<InterviewPrep>({
    method: 'get',
    url: `/applications/${applicationId}/interview-prep`,
    timeout: AI_REQUEST_TIMEOUT_MS
  })
}

/** 单条跟进提醒（kind: action_required 待处理 | stale 超期未更新）。 */
export interface FollowUpReminder {
  applicationId: number
  jobId: number
  jobTitle: string | null
  company: string | null
  status: string
  appliedAt: string | null
  updatedAt: string | null
  daysSinceUpdate: number
  kind: string
  suggestion: string
}

/** 跟进提醒 + 结果复盘（只读派生，不改任何申请状态）。 */
export interface FollowUpReview {
  totalApplications: number
  byStatus: Record<string, number>
  activeCount: number
  completedCount: number
  failedCount: number
  withdrawnCount: number
  reminderCount: number
  reminders: FollowUpReminder[]
  generatedAt: string
  notice: string
}

/** 读取当前用户的跟进提醒与结果复盘（只读）。 */
export async function getFollowUpReview(): Promise<FollowUpReview> {
  return request<FollowUpReview>({
    method: 'get',
    url: '/follow-ups',
    timeout: AI_REQUEST_TIMEOUT_MS
  })
}

export function verificationStatusText(status: string): string {
  if (status === 'passed') return '已通过（passed）'
  if (status === 'needs_review') return '需人工审核（needs_review）'
  if (status === 'failed') return '未通过（failed）'
  return status
}

export function verificationTagType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'passed') return 'success'
  if (status === 'needs_review') return 'warning'
  if (status === 'failed') return 'danger'
  return 'info'
}

export function semanticModeText(mode: string): string {
  if (mode === 'STRUCTURAL_ONLY') return '结构替代模式（LLM 未接入）'
  if (mode === 'LLM') return 'LLM 语义审查'
  return mode
}

export function semanticStatusText(status: string): string {
  const labels: Record<string, string> = {
    CLEAN: '未发现问题',
    MINOR_ISSUES: '轻微问题',
    MUST_FIX: '必须修复',
    UNCERTAIN: '无法判断'
  }
  return labels[status] ?? status
}

export function semanticTagType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'CLEAN') return 'success'
  if (status === 'MUST_FIX') return 'danger'
  if (status === 'MINOR_ISSUES' || status === 'UNCERTAIN') return 'warning'
  return 'info'
}
