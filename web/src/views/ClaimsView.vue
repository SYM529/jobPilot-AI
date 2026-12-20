<template>
  <div class="claims-page page">
    <header class="page-head">
      <h1 class="page-title">事实库</h1>
      <p class="page-sub">
        事实是“可以从简历或你自己的陈述里被引用的一句话”。只有你确认过的事实才会进入匹配与生成。
      </p>
    </header>

    <!-- E.13 / E13-5：身份待定工作区（只读；无解除待定入口） -->
    <el-card shadow="never" class="block">
      <template #header>
        <div class="card-head">
          <span class="card-title">身份待定（{{ pendingItems.length }}）</span>
          <el-button size="small" plain :loading="pendingLoading" @click="loadPending">刷新</el-button>
        </div>
      </template>
      <el-alert type="warning" :closable="false" show-icon
        :title="`身份待定（${pendingItems.length} 条）不参与匹配和生成`"
        description="这部分是只读记录，你无需处理；继续在下方核对并确认待确认事实即可。" />
      <el-alert v-if="pendingError" class="mt8" type="error" :closable="false" show-icon
        :title="pendingError" />
      <p v-else-if="!pendingLoading && pendingItems.length === 0" class="subtle small">
        当前没有身份待定的事实。
      </p>
      <div v-else v-loading="pendingLoading">
        <div v-for="item in pendingItems" :key="item.claimId" class="pending-item">
          <div class="pending-head">
            <el-tag size="small" type="warning" effect="dark">身份待定</el-tag>
            <el-tag size="small" type="info" effect="plain">{{ typeLabel(item.claimType) }}</el-tag>
            <span class="mono small">{{ item.claimFamilyId }}</span>
            <span class="subtle small">v{{ item.versionNo }}</span>
            <span class="spacer" />
            <el-button size="small" link type="primary" @click="openDetail(item.claimId)">查看</el-button>
          </div>
          <p class="claim-text-full">{{ item.claimText }}</p>
        </div>
      </div>
    </el-card>

    <el-card shadow="never" class="block">
      <template #header>
        <div class="card-head">
          <span class="card-title">事实库</span>
          <div class="head-actions">
            <el-tag
              v-if="resumeVersionFilter !== null"
              class="version-chip"
              closable
              type="info"
              @close="clearVersionFilter"
            >
              简历版本 #{{ resumeVersionFilter }} 的事实
            </el-tag>
            <el-select v-model="statusFilter" size="small" placeholder="全部状态"
              style="width: 140px" @change="reload">
              <el-option label="全部状态" value="" />
              <el-option label="待确认（候选）" value="needs_review" />
              <el-option label="已确认" value="verified" />
              <el-option label="已拒绝" value="rejected" />
            </el-select>
            <el-button size="small" type="success" plain :disabled="selectedIds.length === 0 || batchBusy"
              :loading="batchBusy" @click="runBatch('confirm')">
              批量确认（{{ selectedIds.length }}）
            </el-button>
            <el-button size="small" type="danger" plain :disabled="selectedIds.length === 0 || batchBusy"
              @click="runBatch('reject')">
              批量拒绝（{{ selectedIds.length }}）
            </el-button>
            <el-button size="small" type="primary" @click="openCreate">新增事实</el-button>
          </div>
        </div>
      </template>

      <p class="hint">
        事实是"可以从简历或你自己的陈述里被引用的一句话"。只有<b>你确认过</b>的事实才会进入匹配与生成；
        AI 抽取的内容默认是"待确认"，系统不会自动替你确认。
      </p>

      <el-alert v-if="errorKind === 'unavailable'" type="warning" :closable="false" show-icon
        title="事实暂时加载失败，请稍后重试。" />
      <el-alert v-else-if="errorKind === 'notfound'" type="info" :closable="false" show-icon
        title="该事实不存在，或不属于当前账号。" />
      <el-alert v-else-if="errorKind === 'other'" type="error" :closable="false" show-icon
        :title="errorMessage" />

      <!-- E.5-E：批量审核结果（部分成功如实反馈；失败条目保留原状态） -->
      <el-alert v-if="batchError" type="error" :closable="false" show-icon :title="batchError" />
      <el-alert v-if="batchResult && batchResult.failed === 0" type="success" :closable="false" show-icon
        :title="`批量${batchResult.action === 'confirm' ? '确认' : '拒绝'}完成：${batchResult.succeeded}/${batchResult.requested} 条成功`" />
      <el-alert v-else-if="batchResult" type="warning" :closable="false" show-icon
        :title="`部分成功：${batchResult.succeeded}/${batchResult.requested} 条成功，${batchResult.failed} 条失败（失败条目保持原状态）`"
        :description="batchResult.results.filter((item) => !item.success)
          .map((item) => `${item.claimId}：${errorCodeTexts[item.errorCode ?? 0] ?? '失败'}${batchItemText(item.message) ? '（' + batchItemText(item.message) + '）' : ''}`)
          .join('；')" />

      <el-table v-loading="loading" :data="items" size="small" class="block" empty-text="还没有任何事实"
        @selection-change="(rows: ClaimItem[]) => { selectedIds = rows.map((row) => row.claimId) }">
        <el-table-column type="selection" width="42" :selectable="(row: ClaimItem) => row.verificationStatus === 'needs_review'" />
        <el-table-column label="内容" min-width="280">
          <template #default="{ row }">
            <span class="claim-text">{{ row.claimText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ typeLabel(row.claimType) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTag(row.verificationStatus)">
              {{ statusLabel(row.verificationStatus) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="身份" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.pendingIdentity" size="small" type="warning">身份待定</el-tag>
            <span v-else class="subtle small">—</span>
          </template>
        </el-table-column>
        <el-table-column label="版本" width="80">
          <template #default="{ row }">v{{ row.versionNo }}</template>
        </el-table-column>
        <el-table-column label="来源" width="130">
          <template #default="{ row }">{{ sourceLabel(row.sourceType) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openDetail(row.claimId)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="total > 0"
        class="block"
        layout="prev, pager, next, total"
        :total="total"
        :page-size="pageSize"
        :current-page="page"
        @current-change="onPageChange" />
    </el-card>

    <!-- 详情 -->
    <el-drawer v-model="detailVisible" :title="detail ? `事实 ${detail.claim.claimId}` : '事实详情'" size="620px">
      <div v-if="detailLoading" class="subtle">加载中…</div>
      <div v-else-if="detail">
        <el-alert
          v-if="detail.pendingIdentity"
          type="error"
          :closable="false"
          show-icon
          title="身份待定：该事实族下的任何版本都不会进入匹配或生成，也不能在此确认。" />
        <el-alert
          v-else-if="statusOf(detail) === 'verified'"
          type="success"
          :closable="false"
          show-icon
          title="已确认：该事实可以进入匹配与生成，并会引用下方证据。" />
        <el-alert
          v-else-if="statusOf(detail) === 'needs_review'"
          type="warning"
          :closable="false"
          show-icon
          :title="needsReviewHint" />
        <el-alert
          v-else
          type="info"
          :closable="false"
          show-icon
          title="已拒绝：拒绝是终态，系统不会为它创建任何证据。要修改请新建版本。" />

        <el-descriptions :column="isNarrow ? 1 : 2" border size="small" class="block">
          <el-descriptions-item label="内容" :span="2">{{ detail.claim.claimText }}</el-descriptions-item>
          <el-descriptions-item label="事实 ID">
            <span class="mono small">{{ detail.claim.claimId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="事实族 ID">
            <span class="mono small">{{ detail.claim.claimFamilyId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="类型">{{ typeLabel(detail.claim.claimType) }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ sourceLabel(detail.claim.sourceType) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ statusLabel(detail.claim.verificationStatus) }}</el-descriptions-item>
          <el-descriptions-item label="身份">{{ identityLabel(detail.identityStatus) }}</el-descriptions-item>
          <el-descriptions-item label="置信度">
            {{ detail.claim.confidence === null ? '—（用户提供，无模型置信度）' : detail.claim.confidence }}
          </el-descriptions-item>
          <el-descriptions-item label="版本">v{{ detail.claim.versionNo }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ formatTime(detail.claim.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ formatTime(detail.claim.updatedAt) }}</el-descriptions-item>
        </el-descriptions>

        <div v-if="versionConflictHint" class="block">
          <el-alert type="info" :closable="false" show-icon :title="versionConflictHint" />
        </div>

        <h3 class="section-title">版本链（历史版本永不被覆盖）</h3>
        <el-table :data="detail.versions" size="small" class="block">
          <el-table-column label="版本" width="70">
            <template #default="{ row }">v{{ row.versionNo }}</template>
          </el-table-column>
          <el-table-column label="内容" min-width="200">
            <template #default="{ row }">
              {{ row.claimText }}
              <el-tag v-if="row.latest" size="small" type="success" effect="plain">当前</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.verificationStatus)">
                {{ statusLabel(row.verificationStatus) }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>

        <!-- E.20-C / E.20-D：影响面（反向引用）。按需加载，未查询时不冒充"没有被引用"。 -->
        <h3 class="section-title">影响面（改这条事实会波及哪些材料）</h3>
        <div class="usages-block">
          <el-alert v-if="detail.pendingIdentity" type="warning" :closable="false" show-icon
            title="该事实尚未确认身份，不参与新的匹配；历史引用仅供查看。" />
          <div class="usages-head">
            <el-button size="small" :loading="usagesLoading" @click="loadUsages">
              {{ usages === null ? '查看引用情况' : '重新查询' }}
            </el-button>
            <span v-if="usages" class="subtle small">
              共 <strong>{{ usages.totalUsages }}</strong> 条引用 ·
              {{ usages.applicationCount }} 个申请 · {{ usages.versionCount }} 个材料版本
              <br />
              材料侧：当前 {{ usages.currentVersionUsages }} 条 / 历史 {{ usages.historicalUsages }} 条 ·
              事实侧：引用当前版本 {{ usages.currentClaimVersionUsages }} 条 /
              引用旧版本 <strong>{{ usages.staleClaimVersionUsages }}</strong> 条
            </span>
            <span v-else-if="!usagesLoading && !usagesError" class="subtle small">尚未查询</span>
          </div>

          <el-alert v-if="usagesError" class="mt8" type="error" :closable="false" show-icon
            :title="usagesError" />

          <!-- E.20-D：已批准引用的风险提示（最需要被看见的一条） -->
          <el-alert v-else-if="usageRisk?.hasApproved" class="mt8" type="warning" :closable="false"
            show-icon title="该事实已被已批准的材料引用">
            <p class="small">
              有 <strong>{{ usageRisk.approved }}</strong> 条引用落在<b>已批准</b>的材料版本上。
              已批准材料保留批准时的正文与 content_hash，<b>不会</b>因为这次修改被改动或自动撤销审批；
              但新事实与已批准内容之间会出现差异，是否重新生成并重新审批由你判断。
            </p>
          </el-alert>

          <el-alert v-else-if="usageRisk?.onlyUnreadable" class="mt8" type="info" :closable="false"
            show-icon title="没有可展示的引用明细，但存在无法读取的引用记录">
            <p class="small">
              {{ usageRisk.unreadable }} 条引用的目标事实版本已不可读，无法判定属于哪份材料。
              这不等于"没有被引用"，请谨慎修改。
            </p>
          </el-alert>

          <el-alert v-else-if="usageRisk && usageRisk.total === 0" class="mt8" type="success"
            :closable="false" show-icon title="该事实目前没有材料引用，修改不会影响已生成的材料" />

          <template v-else-if="usages">
            <p v-if="usages.note" class="subtle small mt8">{{ usages.note }}</p>
            <p v-if="usages.usages.length > 0" class="subtle small mt8">
              当前事实版本为 <b>v{{ usages.familyCurrentVersionNo }}</b>。
              下方按"引用的<b>事实</b>版本"分组，每条引用只出现一次；
              审批状态是每行的属性，不作为分组（已批准 {{ approvedRowCount }} 条 ·
              审批已消费 {{ consumedRowCount }} 条）。
              "打开材料"只做导航，系统不记录"已复核"状态。
            </p>

            <!-- 组 1：仍引用旧事实版本（最需要人工判断，排在前） -->
            <template v-if="staleClaimRefs.length > 0">
              <h4 class="section-title">
                仍引用旧事实版本的材料（{{ staleClaimRefs.length }}）
              </h4>
              <el-alert class="mt8" type="warning" :closable="false" show-icon
                title="旧版本引用不等于事实错误">
                <p class="small">
                  这些材料在生成时引用的是该事实的较早版本，引用快照不会被自动改写。
                  是否需要重新生成并重新审批，由你判断。
                </p>
              </el-alert>
              <el-table :data="staleClaimRefs" size="small" border class="mt8">
                <el-table-column label="材料（申请 / 职位）" min-width="180">
                  <template #default="{ row }">
                    <span class="mono small">#{{ row.applicationId }}</span>
                    <br />
                    <span class="small">
                      {{ materialKindLabels[row.kind] ?? row.kind }} v{{ row.versionNo }}
                    </span>
                    <el-tag size="small" :type="row.currentVersion ? 'success' : 'info'"
                      effect="plain">
                      {{ row.currentVersion ? '当前' : '历史' }}
                    </el-tag>
                    <br />
                    <span class="subtle small">{{ row.jobTitle ?? '职位信息不可用' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="引用的旧版本" width="120">
                  <template #default="{ row }">
                    v{{ row.claimVersionNo }}
                    <el-tag size="small" type="warning" effect="plain">旧</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="审批状态" width="120">
                  <template #default="{ row }">
                    <el-tag size="small" :type="usageApprovalTagType(row)" effect="plain">
                      {{ usageApprovalText(row) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="位置" width="90">
                  <template #default="{ row }">
                    #{{ row.bulletIndex }} · {{ row.role === 'primary' ? '主' : '辅' }}
                  </template>
                </el-table-column>
                <el-table-column label="复核" width="150">
                  <template #default="{ row }">
                    <el-button link type="primary" size="small"
                      @click="openApplication(row.applicationId)">打开材料</el-button>
                    <br />
                    <el-button link type="primary" size="small"
                      :loading="creatingReviewFor === rowKey(row)"
                      @click="startReview(row)">发起复核</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </template>

            <!-- 组 2：引用当前事实版本 -->
            <template v-if="currentClaimRefs.length > 0">
              <h4 class="section-title">
                引用当前事实版本的材料（{{ currentClaimRefs.length }}）
              </h4>
              <el-table :data="currentClaimRefs" size="small" border class="mt8">
                <el-table-column label="材料（申请 / 职位）" min-width="180">
                  <template #default="{ row }">
                    <span class="mono small">#{{ row.applicationId }}</span>
                    <br />
                    <span class="small">
                      {{ materialKindLabels[row.kind] ?? row.kind }} v{{ row.versionNo }}
                    </span>
                    <el-tag size="small" :type="row.currentVersion ? 'success' : 'info'"
                      effect="plain">
                      {{ row.currentVersion ? '当前' : '历史' }}
                    </el-tag>
                    <br />
                    <span class="subtle small">{{ row.jobTitle ?? '职位信息不可用' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="引用版本" width="120">
                  <template #default="{ row }">
                    v{{ row.claimVersionNo }}
                    <el-tag size="small" type="success" effect="plain">当前</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="审批状态" width="120">
                  <template #default="{ row }">
                    <el-tag size="small" :type="usageApprovalTagType(row)" effect="plain">
                      {{ usageApprovalText(row) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="位置" width="90">
                  <template #default="{ row }">
                    #{{ row.bulletIndex }} · {{ row.role === 'primary' ? '主' : '辅' }}
                  </template>
                </el-table-column>
                <el-table-column label="复核" width="150">
                  <template #default="{ row }">
                    <el-button link type="primary" size="small"
                      @click="openApplication(row.applicationId)">打开材料</el-button>
                    <br />
                    <el-button link type="primary" size="small"
                      :loading="creatingReviewFor === rowKey(row)"
                      @click="startReview(row)">发起复核</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </template>

            <!-- 组 3：无法判断 -->
            <template v-if="usages.unreadableRefCount > 0">
              <h4 class="section-title">无法判断的引用（{{ usages.unreadableRefCount }}）</h4>
              <el-alert class="mt8" type="info" :closable="false" show-icon
                title="这些引用无法归属到具体材料">
                <p class="small">
                  引用快照指向的事实版本已不可读（可能已删除），系统无法确定它属于哪份材料，
                  因此只保留数量、不猜测归属，也不计入上面的分组。
                </p>
              </el-alert>
            </template>
          </template>
        </div>

        <h3 class="section-title">证据（逐字原文 + 定位）</h3>
        <p v-if="detail.evidence.length === 0" class="subtle small">
          没有证据。简历类事实的证据随解析写入；你手动提交的陈述在"确认"时会自动生成一条用户陈述证据。
        </p>
        <div v-for="ev in detail.evidence" :key="ev.evidenceId" class="evidence-item"
          :class="{ superseded: ev.supersededByEvidenceId !== null }">
          <div class="evidence-head">
            <el-tag size="small" type="info" effect="plain">{{ evidenceTypeLabel(ev.evidenceType) }}</el-tag>
            <span class="mono small">{{ ev.evidenceId }}</span>
            <el-tag v-if="ev.supersededByEvidenceId" size="small" type="warning">已被替代</el-tag>
          </div>
          <blockquote class="evidence-quote">{{ ev.evidenceText }}</blockquote>
          <p v-if="ev.locator" class="subtle small">
            已保存的定位：{{ pageText(ev.locator.page) }} /
            {{ paragraphText(ev.locator.paragraph) }} /
            字符 {{ ev.locator.charStart }}–{{ ev.locator.charEnd }}
          </p>
          <p v-else class="subtle small">该证据为你的自述，没有简历原文定位。</p>

          <!-- E13-3：原文追溯（后端返回真实上下文与偏移，前端只做高亮渲染） -->
          <div class="evidence-actions">
            <el-button size="small" link type="primary" :loading="locatingId === ev.evidenceId"
              @click="locateEvidence(ev.evidenceId)">查看原文定位</el-button>
            <span v-if="ev.supersededByEvidenceId" class="subtle small">已被替代，仅用于追溯</span>
          </div>
          <el-alert v-if="locationErrors[ev.evidenceId]" class="mt8" type="error" :closable="false"
            show-icon :title="locationErrors[ev.evidenceId]" />
          <div v-else-if="locations[ev.evidenceId]" class="location-box">
            <template v-if="locations[ev.evidenceId].locatable">
              <p class="subtle small">
                来源：{{ locations[ev.evidenceId].resumeTitle ?? '（简历名称不可用）' }}
                · 版本 v{{ locations[ev.evidenceId].versionNo ?? '—' }}
                · {{ pageText(locations[ev.evidenceId].locator?.page ?? null) }}
                · {{ paragraphText(locations[ev.evidenceId].locator?.paragraph ?? null) }}
                · 字符 {{ locations[ev.evidenceId].locator?.charStart }}–{{ locations[ev.evidenceId].locator?.charEnd }}
                （原文共 {{ locations[ev.evidenceId].contentLength }} 字符）
              </p>
              <p class="context-text">
                <span>{{ contextParts(locations[ev.evidenceId]).before }}</span>
                <mark>{{ contextParts(locations[ev.evidenceId]).excerpt }}</mark>
                <span>{{ contextParts(locations[ev.evidenceId]).after }}</span>
              </p>
            </template>
            <template v-else>
              <p class="subtle small">
                无法定位原文：{{ locationFailureText(locations[ev.evidenceId].failureReason ?? '') }}
              </p>
              <p v-if="locations[ev.evidenceId].locator" class="subtle small">
                已保存的定位元数据：{{ pageText(locations[ev.evidenceId].locator?.page ?? null) }} /
                {{ paragraphText(locations[ev.evidenceId].locator?.paragraph ?? null) }} /
                字符 {{ locations[ev.evidenceId].locator?.charStart }}–{{ locations[ev.evidenceId].locator?.charEnd }}
              </p>
            </template>
          </div>
        </div>

        <div class="detail-actions">
          <el-button
            v-if="statusOf(detail) === 'needs_review' && !detail.pendingIdentity"
            type="primary"
            :loading="acting"
            @click="onConfirm">
            确认这条事实
          </el-button>
          <el-button
            v-if="statusOf(detail) === 'needs_review' && !detail.pendingIdentity"
            type="danger"
            plain
            :loading="acting"
            @click="onReject">
            拒绝
          </el-button>
          <el-button :disabled="detail.pendingIdentity" @click="openEdit">修改（生成新版本）</el-button>
        </div>

        <!-- E.5-E：AI 抽取事实的来源追溯（只用真实保存的信息，缺失如实标注） -->
        <template v-if="detail.claim.sourceType === 'ai_extracted' && resumeAnchoredEvidence">
          <el-divider content-position="left">来源追溯</el-divider>
          <el-descriptions :column="1" border size="small" class="block">
            <el-descriptions-item label="来源简历版本">
              版本 #{{ resumeAnchoredEvidence.resumeVersionId ?? '—' }}
              （简历与版本详情可在简历管理页查看）
            </el-descriptions-item>
            <el-descriptions-item label="抽取任务 / 抽取器版本">
              来源信息不可用——抽取任务历史保存在服务内存中，未随事实落库；系统不会用当前抽取器版本推断历史来源。
            </el-descriptions-item>
            <el-descriptions-item label="候选原文摘录">
              「{{ resumeAnchoredEvidence.evidenceText }}」
              <template v-if="resumeAnchoredEvidence.locator">
                · {{ paragraphText(resumeAnchoredEvidence.locator.paragraph) }} · 字符
                {{ resumeAnchoredEvidence.locator.charStart }}–{{ resumeAnchoredEvidence.locator.charEnd }}
              </template>
            </el-descriptions-item>
            <el-descriptions-item label="当前版本 / 审核状态">
              v{{ detail.claim.versionNo }} · {{ statusLabel(detail.claim.verificationStatus) }}
            </el-descriptions-item>
          </el-descriptions>
        </template>

        <el-divider content-position="left">修改内容</el-divider>
        <!-- E.20-D：保存前的影响提示（真实统计，不猜测） -->
        <div v-if="usageRisk" class="edit-impact">
          <p class="small">
            <strong>本次修改的影响：</strong>
            引用该事实的材料版本 {{ usageRisk.total }} 条
            （当前版本 {{ usageRisk.current }} 条 · 历史版本 {{ usageRisk.historical }} 条 ·
            已批准 {{ usageRisk.approved }} 条<template v-if="usageRisk.unreadable > 0"> ·
            另有 {{ usageRisk.unreadable }} 条不可读引用</template>）。
          </p>
          <p class="small subtle">
            保存只会生成新版本：历史版本、已批准正文与其 content_hash 均不会被改动，
            也不会自动撤销任何审批。
          </p>
        </div>
        <el-alert v-else-if="usagesError" class="mt8" type="warning" :closable="false" show-icon
          title="影响面查询失败：保存前会再次提示你确认" />
        <el-input v-model="editText" type="textarea" :rows="3" placeholder="修改后的事实内容（保存会生成新版本，旧版本保留）" />
        <div class="detail-actions">
          <el-button type="primary" :loading="acting" :disabled="!editText.trim()" @click="onEdit">
            保存为新版本
          </el-button>
        </div>
      </div>
    </el-drawer>

    <!-- 新增 -->
    <el-dialog v-model="createVisible" title="新增事实" width="520px">
      <el-form label-width="80px">
        <el-form-item label="类型">
          <el-select v-model="createType" style="width: 100%">
            <el-option label="技能" value="skill" />
            <el-option label="经历" value="experience" />
            <el-option label="教育" value="education" />
            <el-option label="项目" value="project" />
            <el-option label="成果" value="achievement" />
            <el-option label="证书" value="certification" />
          </el-select>
        </el-form-item>
        <el-form-item label="内容">
          <el-input v-model="createText" type="textarea" :rows="3" placeholder="一句可被引用的事实，例如：6 年后端开发经验，主要使用 Java" />
        </el-form-item>
      </el-form>
      <p class="subtle small">
        提交后状态是<b>待确认</b>，此时没有任何证据，也不会进入匹配——直到你确认。
      </p>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="!createText.trim()" @click="onCreate">提交</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'

import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'

import { ApiError } from '../api/errors'
import { createReview } from '../api/reviews'
import { useIsNarrow } from '../composables/useIsNarrow'
import { formatDateTime } from '../utils/datetime'
import {
  batchReviewClaims,
  confirmClaim,
  getClaim,
  getClaimUsages,
  getEvidenceLocation,
  listClaims,
  listPendingIdentityClaims,
  locationFailureText,
  rejectClaim,
  submitClaim,
  updateClaimContent,
  type BatchReviewResult,
  type ClaimDetail,
  type ClaimItem,
  type ClaimUsage,
  type ClaimUsageReport,
  type EvidenceLocation
} from '../api/claims'

const items = ref<ClaimItem[]>([])
/** 窄屏时 el-descriptions 降为单列，避免标签被挤成竖排。 */
const isNarrow = useIsNarrow()
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const route = useRoute()
const router = useRouter()

/**
 * E.13 / E13-5：身份待定工作区（只读）。
 *
 * 数据来自专用端点，不靠"把列表逐页拉下来在内存里筛"——后者会随分页给出
 * 不完整结果。这里没有任何"解除待定/确认身份"的按钮：该能力尚未裁决，
 * 前端不伪造入口。
 */
const pendingItems = ref<ClaimItem[]>([])
const pendingLoading = ref(false)
const pendingError = ref<string | null>(null)

/** E.13 / E13-3：证据原文定位（按 evidenceId 缓存，避免重复请求）。 */
const locations = ref<Record<string, EvidenceLocation>>({})
const locationErrors = ref<Record<string, string>>({})
const locatingId = ref<string | null>(null)

/**
 * E.20-C：事实影响面（这条事实被哪些材料引用过）。
 *
 * 按需加载而非随详情一起拉：它要反向扫描该用户的全部申请与版本引用，
 * 打开详情就算一次并不划算。未加载时明确显示"未查询"，不显示成"没有被引用"。
 */
const usages = ref<ClaimUsageReport | null>(null)
const usagesLoading = ref(false)
const usagesError = ref<string | null>(null)

const statusFilter = ref('')

/**
 * E.5-E：批量审核——多选待确认事实后批量确认/拒绝。
 * 逐条走服务端单条语义（状态机、审计、CAS 不变），部分成功逐条反馈；
 * 失败条目保留原状态（以服务器响应为准，重新加载列表）。
 */
const selectedIds = ref<string[]>([])
const batchBusy = ref(false)
const batchResult = ref<BatchReviewResult | null>(null)
const batchError = ref<string | null>(null)

/** E.5-B：按简历版本过滤（从简历页「关联事实」跳转而来）。 */
const resumeVersionFilter = ref<number | null>(null)
const loading = ref(false)
const acting = ref(false)

const errorKind = ref<'unavailable' | 'notfound' | 'other' | ''>('')
const errorMessage = ref('')

const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref<ClaimDetail | null>(null)
const editText = ref('')

const createVisible = ref(false)
const createType = ref('skill')
const createText = ref('')

const typeLabels: Record<string, string> = {
  skill: '技能',
  experience: '经历',
  education: '教育',
  project: '项目',
  achievement: '成果',
  certification: '证书'
}

const sourceLabels: Record<string, string> = {
  resume_parsed: '简历解析',
  user_provided: '我的陈述',
  ai_extracted: 'AI 抽取'
}

const statusLabels: Record<string, string> = {
  verified: '已确认',
  needs_review: '待确认',
  rejected: '已拒绝'
}

const evidenceTypeLabels: Record<string, string> = {
  resume_excerpt: '简历原文',
  user_statement: '用户陈述',
  supporting_doc: '证明材料'
}

function clearVersionFilter(): void {
  resumeVersionFilter.value = null
  page.value = 1
  void reload()
}

function typeLabel(value: string): string {
  return typeLabels[value] ?? value
}

function sourceLabel(value: string): string {
  return sourceLabels[value] ?? value
}

function statusLabel(value: string): string {
  return statusLabels[value] ?? value
}

function evidenceTypeLabel(value: string): string {
  return evidenceTypeLabels[value] ?? value
}

function statusTag(value: string): 'success' | 'warning' | 'info' | 'danger' {
  if (value === 'verified') return 'success'
  if (value === 'needs_review') return 'warning'
  if (value === 'rejected') return 'info'
  return 'danger'
}

function formatTime(value: string | null): string {
  return formatDateTime(value)
}

function statusOf(value: ClaimDetail): string {
  return value.claim.verificationStatus
}

/** 同族多个版本且内容不同：提示"以最新版本为准"，不谎称已做语义冲突检测。 */
const versionConflictHint = computed(() => {
  const current = detail.value
  if (!current) return ''
  const texts = new Set(current.versions.map((item) => item.claimText))
  if (texts.size <= 1) return ''
  return `该事实族有 ${current.versions.length} 个版本、${texts.size} 种不同表述。系统只使用最新版本；语义冲突检测由事实核验器负责，本阶段尚未实现。`
})

/**
 * E.5-E：AI 抽取事实的来源追溯——取当前版本证据中锚定简历的那条
 * （数据来自真实保存的证据行；抽取任务 ID/抽取器版本未落库，如实显示不可用）。
 */
const resumeAnchoredEvidence = computed(() => {
  const current = detail.value
  if (!current) return null
  return current.evidence.find((item) => item.resumeVersionId !== null) ?? null
})

/**
 * E.5-D：待确认提示按来源区分——AI 抽取候选必须逐条核对原文摘录后人工确认；
 * 用户自述确认时才生成陈述证据。
 */
const needsReviewHint = computed(() => {
  const current = detail.value
  if (!current) return ''
  if (current.claim.sourceType === 'ai_extracted') {
    return current.evidence.length === 0
      ? 'AI 抽取候选（待确认），但当前没有可用证据——请在事实抽取结果中核对原文定位。'
      : 'AI 抽取候选（待确认）：请先核对下方原文摘录与定位，再决定确认或拒绝。确认后才会进入匹配。'
  }
  return current.evidence.length === 0
    ? '待确认，且还没有证据——确认后系统会以你的陈述原文生成一条「用户陈述」证据。'
    : '待确认：确认后该事实才会进入匹配与生成。'
})

function describeError(error: unknown): void {
  if (error instanceof ApiError) {
    if (error.httpStatus === 503) {
      errorKind.value = 'unavailable'
      return
    }
    if (error.httpStatus === 404) {
      errorKind.value = 'notfound'
      return
    }
    errorKind.value = 'other'
    errorMessage.value = error.message
    return
  }
  errorKind.value = 'other'
  errorMessage.value = error instanceof Error ? error.message : '请求失败，请稍后重试。'
}

async function reload(): Promise<void> {
  loading.value = true
  errorKind.value = ''
  try {
    const result = await listClaims({
      page: page.value,
      pageSize: pageSize.value,
      status: statusFilter.value || undefined,
      resumeVersionId: resumeVersionFilter.value ?? undefined
    })
    items.value = result.items
    total.value = result.total
  } catch (error) {
    items.value = []
    total.value = 0
    describeError(error)
  } finally {
    loading.value = false
  }
}

function onPageChange(next: number): void {
  page.value = next
  void reload()
}

/** E13-5：加载身份待定工作区（独立于列表分页与筛选）。 */
async function loadPending(): Promise<void> {
  pendingLoading.value = true
  pendingError.value = null
  try {
    pendingItems.value = await listPendingIdentityClaims()
  } catch (error) {
    pendingItems.value = []
    pendingError.value = error instanceof ApiError ? error.toDisplayText() : '身份待定事实加载失败'
  } finally {
    pendingLoading.value = false
  }
}

/**
 * E13-3：证据原文定位。
 *
 * 只展示服务端返回的真实数据（简历名、版本、页码、段落、字符区间与上下文），
 * 不可定位时如实显示原因，不猜测位置、不伪造高亮。
 */
async function locateEvidence(evidenceId: string): Promise<void> {
  if (locatingId.value !== null) return
  locatingId.value = evidenceId
  delete locationErrors.value[evidenceId]
  try {
    locations.value[evidenceId] = await getEvidenceLocation(evidenceId)
  } catch (error) {
    locationErrors.value[evidenceId] =
      error instanceof ApiError ? error.toDisplayText() : '原文定位加载失败'
  } finally {
    locatingId.value = null
  }
}

/** 上下文三段切分：高亮区间由服务端给出的偏移决定，前端不自己找位置。 */
function contextParts(location: EvidenceLocation): { before: string; excerpt: string; after: string } {
  const text = location.contextText ?? ''
  const start = Math.max(0, Math.min(location.excerptStartInContext, text.length))
  const end = Math.max(start, Math.min(location.excerptEndInContext, text.length))
  return {
    before: text.slice(0, start),
    excerpt: text.slice(start, end),
    after: text.slice(end)
  }
}

function identityLabel(value: string): string {
  return value === 'pending_identity' ? '身份待定' : '身份已确认'
}

function paragraphText(value: number | null): string {
  return value === null ? '未提供段落定位（允许）' : `第 ${value} 段`
}

function pageText(value: number | null): string {
  return value === null ? '页码未标注' : `第 ${value} 页`
}

/** E.5-E：批量审核执行；逐条结果如实反馈，失败条目保留原状态。 */
async function runBatch(action: 'confirm' | 'reject'): Promise<void> {
  if (selectedIds.value.length === 0 || batchBusy.value) return
  batchBusy.value = true
  batchResult.value = null
  batchError.value = null
  try {
    batchResult.value = await batchReviewClaims(action, selectedIds.value)
    selectedIds.value = []
    await reload() // 以服务器状态为准刷新列表
  } catch (error) {
    batchError.value = error instanceof ApiError ? error.toDisplayText() : '批量操作失败'
  } finally {
    batchBusy.value = false
  }
}

const errorCodeTexts: Record<number, string> = {
  40407: '不存在或不属于你',
  40906: '状态已变更（可能已确认/已拒绝）',
  42203: '没有可用证据，无法确认',
  42204: '身份待定，整族排除'
}

function batchItemText(message: string | null): string {
  if (!message) return ''
  if (message === 'superseded_by_new_version') return '已有更新的版本，旧版本不能被审核覆盖'
  return message
}

async function openDetail(claimId: string): Promise<void> {
  detailVisible.value = true
  detailLoading.value = true
  detail.value = null
  usages.value = null
  usagesError.value = null
  acknowledgedClaimId.value = null
  editText.value = ''
  try {
    detail.value = await getClaim(claimId)
    editText.value = detail.value.claim.claimText
  } catch (error) {
    describeError(error)
  } finally {
    detailLoading.value = false
  }
}

/** E.20-C：按需查询影响面；失败如实提示，不退回"没有被引用"。 */
async function loadUsages(): Promise<void> {
  const current = detail.value
  if (!current) return
  usagesLoading.value = true
  usagesError.value = null
  try {
    usages.value = await getClaimUsages(current.claim.claimId)
  } catch (error) {
    usages.value = null
    usagesError.value = error instanceof ApiError ? error.toDisplayText() : '影响面加载失败'
  } finally {
    usagesLoading.value = false
  }
}

/** 材料类型文案（与材料页保持一致的口径）。 */
const materialKindLabels: Record<string, string> = {
  resume: '简历',
  cover: '求职信',
  greeting: '打招呼语',
  reply: '回复'
}

/**
 * E.20-D：审批状态文案与标签色。
 *
 * 只用后端返回的真实审批状态：null = 尚未审批（不是"未批准"的推断结果），
 * 已消费/已作废与已批准严格区分——它们对"能不能再改"的含意完全不同。
 */
const usageApprovalLabels: Record<string, string> = {
  approved: '已批准',
  voided: '已作废',
  consumed: '审批已消费'
}

function usageApprovalText(usage: ClaimUsage): string {
  if (!usage.approvalStatus) return '尚未审批'
  const base = usageApprovalLabels[usage.approvalStatus] ?? usage.approvalStatus
  return usage.approvalStatus === 'approved' && usage.approvalExpired
    ? `${base}（已过期）`
    : base
}

function usageApprovalTagType(usage: ClaimUsage): 'success' | 'info' | 'danger' | 'warning' {
  if (usage.approvalStatus === 'approved') {
    return usage.approvalExpired ? 'warning' : 'success'
  }
  if (usage.approvalStatus === 'consumed') return 'info'
  if (usage.approvalStatus === 'voided') return 'danger'
  return 'info'
}

/** 是否已获得"知情确认"（同一个事实版本只问一次，避免重复弹窗）。 */
const acknowledgedClaimId = ref<string | null>(null)

/** 影响面的风险摘要（只做陈述，不替用户判断该不该改）。 */
const usageRisk = computed(() => {
  const report = usages.value
  if (!report) return null
  return {
    hasApproved: report.approvedUsages > 0,
    approved: report.approvedUsages,
    historical: report.historicalUsages,
    current: report.currentVersionUsages,
    unreadable: report.unreadableRefCount,
    total: report.totalUsages,
    onlyUnreadable: report.totalUsages === 0 && report.unreadableRefCount > 0,
    staleClaimRefs: report.staleClaimVersionUsages,
    currentClaimRefs: report.currentClaimVersionUsages
  }
})

/**
 * E.20-E：按"引用的<b>事实</b>版本是否当前"分组。
 *
 * 每条引用只会落在一个分组里（互斥），因此不会重复展示。
 * 审批状态是行属性而不是分组——把"已批准"也做成分组会让同一条引用出现两次。
 */
const staleClaimRefs = computed(
  () => usages.value?.usages.filter((row) => !row.referencesCurrentClaimVersion) ?? []
)

const currentClaimRefs = computed(
  () => usages.value?.usages.filter((row) => row.referencesCurrentClaimVersion) ?? []
)

/** 已批准 / 已消费条数（来自真实审批状态，用于概览，不当作分组）。 */
const approvedRowCount = computed(
  () => usages.value?.usages.filter((row) => row.approvalStatus === 'approved').length ?? 0
)
const consumedRowCount = computed(
  () => usages.value?.usages.filter((row) => row.approvalStatus === 'consumed').length ?? 0
)

/** 打开材料详情（人工复核的唯一入口；本系统不记录"已复核"状态）。 */
function openApplication(applicationId: number): void {
  router.push(`/applications/${applicationId}`)
}

/** E.20-H：为某条材料引用发起人工复核（任务绑定该材料版本与该引用定格的事实版本）。 */
const creatingReviewFor = ref<string | null>(null)

function rowKey(row: ClaimUsage): string {
  return `${row.applicationId}#${row.versionId}#${row.bulletIndex}#${row.claimId}`
}

async function startReview(row: ClaimUsage): Promise<void> {
  const report = usages.value
  if (!report || creatingReviewFor.value) return
  creatingReviewFor.value = rowKey(row)
  try {
    const task = await createReview({
      claimFamilyId: report.claimFamilyId,
      claimId: row.claimId,
      applicationId: row.applicationId,
      applicationVersionId: row.versionId
    })
    await router.push(`/reviews/${task.taskId}`)
  } catch (error) {
    if (error instanceof ApiError && error.code === 40912) {
      await ElMessageBox.confirm(
        '该材料版本已有待复核任务。要前往复核列表查看吗？',
        '已有待复核任务',
        { confirmButtonText: '前往列表', cancelButtonText: '留在本页', type: 'info' }
      )
      await router.push('/reviews')
    } else {
      describeError(error)
    }
  } finally {
    creatingReviewFor.value = null
  }
}

function openCreate(): void {
  createType.value = 'skill'
  createText.value = ''
  createVisible.value = true
}

async function onCreate(): Promise<void> {
  acting.value = true
  try {
    const created = await submitClaim({ claimType: createType.value, claimText: createText.value })
    createVisible.value = false
    await reload()
    detail.value = created
    detailVisible.value = true
    editText.value = created.claim.claimText
  } catch (error) {
    describeError(error)
  } finally {
    acting.value = false
  }
}

async function onConfirm(): Promise<void> {
  if (!detail.value) return
  acting.value = true
  try {
    detail.value = await confirmClaim(detail.value.claim.claimId)
    await reload()
  } catch (error) {
    describeError(error)
  } finally {
    acting.value = false
  }
}

async function onReject(): Promise<void> {
  if (!detail.value) return
  acting.value = true
  try {
    detail.value = await rejectClaim(detail.value.claim.claimId)
    await reload()
  } catch (error) {
    describeError(error)
  } finally {
    acting.value = false
  }
}

/**
 * E.20-D：进入编辑前先确保影响面已加载。
 *
 * 不在这里弹确认框——确认放在"保存"那一刻（见 onEdit），
 * 避免用户只是想看看影响面就被弹窗拦住。
 */
async function openEdit(): Promise<void> {
  editText.value = detail.value?.claim.claimText ?? ''
  if (usages.value === null && !usagesLoading.value) {
    await loadUsages()
  }
}

async function onEdit(): Promise<void> {
  if (!detail.value) return
  const claimId = detail.value.claim.claimId

  // E.20-D：保存前必须已经查过影响面；没查过就先查一次（不凭猜测放行）
  if (usages.value === null && !usagesLoading.value) {
    await loadUsages()
  }

  const risk = usageRisk.value
  if (risk === null) {
    // 查询失败：不假设"没有影响"，而是明确告知"无法确认"并要求知情
    try {
      await ElMessageBox.confirm(
        '影响面查询失败，无法确认这次修改是否会影响已生成或已批准的材料。' +
          '你仍可以保存（会生成新版本，历史版本与已批准内容都不会被改动）。',
        '无法确认影响范围',
        { confirmButtonText: '仍要保存', cancelButtonText: '取消', type: 'warning' }
      )
    } catch {
      return
    }
  } else if (risk.hasApproved && acknowledgedClaimId.value !== claimId) {
    try {
      await ElMessageBox.confirm(
        `该事实被 ${risk.approved} 条已批准材料引用。修改会生成新版本，` +
          '已批准材料仍保留批准时的正文与 content_hash，不会被自动改动或撤销审批；' +
          '但新事实与已批准内容之间会出现差异，是否重新生成并重新审批由你决定。',
        '该事实已被已批准材料引用',
        { confirmButtonText: '我已了解，继续保存', cancelButtonText: '取消修改', type: 'warning' }
      )
      acknowledgedClaimId.value = claimId
    } catch {
      return
    }
  }

  acting.value = true
  try {
    const updated = await updateClaimContent(detail.value.claim.claimId, editText.value)
    // 已产生新版本：旧的影响面结论与知情标记立即作废，绝不沿用旧数据冒充最新
    usages.value = null
    acknowledgedClaimId.value = null
    detail.value = updated
    editText.value = updated.claim.claimText
    await reload()
    // E.20-E：保存成功后按新版本重新拉取影响面（失败时由 loadUsages 设置 usagesError，
    // 界面显示错误并提供重新查询入口，不会显示旧结果）
    await loadUsages()
  } catch (error) {
    // 失败保留用户输入，不清空编辑框
    describeError(error)
  } finally {
    acting.value = false
  }
}

/**
 * 同步路由里的 `?resumeVersionId=`，返回筛选条件是否真的发生了变化。
 *
 * E.5-E-FIX：进入页面必须以默认筛选（全部状态、第 1 页）加载一次列表。
 * 之前的实现只在筛选值发生变化时才 reload，于是默认进入时列表为空，
 * 界面显示"还没有任何事实"，必须手动切换一次下拉才看得到数据——
 * 这是显示错误，会让人误以为事实丢了。
 */
function applyRouteFilter(): boolean {
  const raw = route.query.resumeVersionId
  const parsed = typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : null
  if (parsed === resumeVersionFilter.value) {
    return false
  }
  resumeVersionFilter.value = parsed
  page.value = 1
  return true
}

watch(() => route.query.resumeVersionId, () => {
  if (applyRouteFilter()) void reload()
})

onMounted(() => {
  applyRouteFilter()
  void reload()
  void loadPending()
})
</script>

<style scoped>
.claims-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.block {
  margin-bottom: 12px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
}

.version-chip {
  margin-right: 8px;
}

.head-actions {
  display: flex;
  gap: 8px;
}

.hint {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.7;
}

.claim-text {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.section-title {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
}

.evidence-item {
  padding: 8px 10px;
  margin-bottom: 8px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-fill-color-lighter);
}

.evidence-item.superseded {
  border-left-color: var(--el-color-warning);
  opacity: 0.75;
}

.evidence-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.evidence-quote {
  margin: 4px 0;
  padding-left: 8px;
  border-left: 2px solid var(--el-border-color);
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.detail-actions {
  display: flex;
  gap: 8px;
  margin: 12px 0;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

.subtle {
  color: var(--el-text-color-secondary);
}

.small {
  font-size: 12px;
}

/* E.13：身份待定工作区与证据定位 */
.spacer {
  flex: 1;
}

.mt8 {
  margin-top: 8px;
}

/* E.20-C：事实影响面区块 */
.usages-block {
  margin-bottom: 8px;
}

.usages-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 8px;
}

/* E.20-D：编辑区的影响提示 */
.edit-impact {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  padding: 8px 10px;
  margin-bottom: 8px;
  background: var(--el-fill-color-lighter);
}

.edit-impact p {
  margin: 0 0 4px;
}

.edit-impact p:last-child {
  margin-bottom: 0;
}

.pending-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 8px 10px;
  margin-top: 10px;
}

.pending-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.claim-text-full {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.6;
}

.evidence-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 2px;
}

.location-box {
  margin-top: 6px;
  padding: 8px 10px;
  border: 1px dashed var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-blank);
}

.context-text {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}

.context-text mark {
  background: var(--el-color-warning-light-5);
  color: var(--el-text-color-primary);
  padding: 0 2px;
}
</style>
