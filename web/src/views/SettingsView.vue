<script setup lang="ts">
import { computed } from 'vue'

import { API_BASE_URL, DEFAULT_TIMEOUT_MS } from '../api/http'

// 设置页只读展示当前构建/运行配置，不提供任何可修改项：
// 用户偏好、租户切换与密钥管理尚未提供写入能力，避免做出"能改但无效"的假开关。
const rows = computed(() => [
  { label: 'API 基础路径', value: API_BASE_URL },
  { label: '请求超时', value: `${DEFAULT_TIMEOUT_MS} ms` },
  { label: '认证方式', value: 'JWT access token（内存中）+ HttpOnly refresh cookie' },
  { label: '会话恢复', value: '刷新页面时通过 refresh cookie 轮换恢复' }
])
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h2 class="page-title">设置</h2>
      <p class="page-sub">只读展示当前构建配置。</p>
    </header>

    <el-card shadow="never" class="page-card">
      <el-descriptions :column="1" border>
        <el-descriptions-item v-for="row in rows" :key="row.label" :label="row.label">
          {{ row.value }}
        </el-descriptions-item>
      </el-descriptions>
    </el-card>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="本页不提供写入"
      description="用户偏好、租户切换与密钥管理尚未提供编辑能力；认证会话与审批操作在各自页面完成。"
    />
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.page-title {
  margin: 0;
  font-size: 20px;
}

.page-sub {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.page-card {
  max-width: 720px;
}
</style>
