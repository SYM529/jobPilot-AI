import { createApp } from 'vue'
import { createPinia } from 'pinia'
import {
  ElAlert, ElAside, ElButton, ElCard, ElCollapse, ElCollapseItem,
  ElContainer, ElDatePicker, ElDescriptions, ElDescriptionsItem,
  ElDialog, ElDivider, ElDrawer, ElEmpty, ElForm, ElFormItem,
  ElHeader, ElInput, ElMain, ElMenu, ElMenuItem, ElOption,
  ElPagination, ElRadio, ElRadioButton, ElRadioGroup, ElResult,
  ElSelect, ElSkeleton, ElTable, ElTableColumn, ElTag,
  ElTimeline, ElTimelineItem, ElTooltip
} from 'element-plus'
import 'element-plus/dist/index.css'

import App from './App.vue'
import router from './router'
import './styles/main.css'

const app = createApp(App)

app.use(createPinia())
app.use(router)

// 按需注册：只挂载模板实际用到的组件（全量 app.use(ElementPlus) 会把整个组件库
// 打进主包）。命令式 API（ElMessage/ElMessageBox）由各调用方具名 import，无需全局挂载。
const components = [
  ElAlert, ElAside, ElButton, ElCard, ElCollapse, ElCollapseItem,
  ElContainer, ElDatePicker, ElDescriptions, ElDescriptionsItem,
  ElDialog, ElDivider, ElDrawer, ElEmpty, ElForm, ElFormItem,
  ElHeader, ElInput, ElMain, ElMenu, ElMenuItem, ElOption,
  ElPagination, ElRadio, ElRadioButton, ElRadioGroup, ElResult,
  ElSelect, ElSkeleton, ElTable, ElTableColumn, ElTag,
  ElTimeline, ElTimelineItem, ElTooltip
]
for (const component of components) {
  app.component(component.name!, component)
}

app.mount('#app')
