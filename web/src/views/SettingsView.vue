<script setup lang="ts">
import { computed } from 'vue'

import { API_BASE_URL, DEFAULT_TIMEOUT_MS } from '../api/http'

// 设置页只读展示当前**编译期**配置，不提供任何可修改项：
// 本阶段没有认证、租户或密钥配置，避免做出"能改但无效"的假开关。
const rows = computed(() => [
  { label: 'API 基础路径', value: API_BASE_URL },
  { label: '请求超时', value: `${DEFAULT_TIMEOUT_MS} ms` },
  { label: '前端版本阶段', value: 'E.2-A2 基础设施' },
  { label: '认证状态', value: '未实现（本阶段不引入登录态）' }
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
      description="用户偏好、租户切换与密钥管理需在具备认证与审批机制的阶段实现。"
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
