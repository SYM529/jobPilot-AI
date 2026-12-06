<script setup lang="ts">
import { useRoute } from 'vue-router'

// 404 页面：回显被访问的路径，但不回显任何查询参数（可能含敏感内容）。
const route = useRoute()
const attemptedPath = route.fullPath.split('?')[0]
</script>

<template>
  <section class="page">
    <el-result icon="warning" title="404" sub-title="页面不存在">
      <template #extra>
        <p class="path">请求路径：{{ attemptedPath }}</p>
        <router-link to="/">
          <el-button type="primary">返回概览</el-button>
        </router-link>
      </template>
    </el-result>
  </section>
</template>

<style scoped>
.page {
  display: flex;
  justify-content: center;
}

.path {
  margin: 0 0 12px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}
</style>
