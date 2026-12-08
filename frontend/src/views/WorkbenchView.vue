<script setup lang="ts">
defineOptions({ name: 'WorkbenchView' })
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import 'element-plus/es/components/button/style/css'
import { Box, Coin, Connection, Refresh } from '@element-plus/icons-vue'
import { checkServices, type Services, type ServiceState } from '../api/health'
import { ApiError } from '../api/http'
import { loadWorkbench, publishStatusLabels, recordBuckets, type RecordBucket, type WorkbenchSummary } from '../api/publishing'
import { loadNotifications, type Notifications } from '../api/monitoring'
import { currentProject, session } from '../stores/session'

const services = [
  { key: 'api', name: '管理 API', purpose: '管理端请求入口', icon: Connection },
  { key: 'db', name: 'MySQL', purpose: '业务数据与任务队列', icon: Coin },
  { key: 'storage', name: '对象存储', purpose: '媒体素材与交付文件', icon: Box },
] as const
const labels: Record<ServiceState, string> = {
  up: '可用', down: '不可用', unconfigured: '待配置', unknown: '未知',
}
const states = ref<Services>()
const checking = ref(false)
const checkedAt = ref<Date>()
const summary = ref<WorkbenchSummary>()
const date = ref('')
const loadingSummary = ref(false)
const summaryError = ref('')
const notifications = ref<Notifications>()
const notificationsError = ref('')
let summaryRequest: AbortController | undefined
let notificationsRequest: AbortController | undefined

// 工作台卡片按当天口径统计，跳转带日期；通知面板是全量口径，跳转不能带日期，否则计数与列表对不上
function recordsLink(bucket?: RecordBucket, withDate = true) {
  const query: Record<string, string | undefined> = { contentType: 'ALL', bucket }
  if (withDate) query.date = summary.value?.date
  return { path: '/publish-records', query }
}

async function refreshSummary() {
  summaryRequest?.abort()
  const projectId = currentProject.value?.id
  summary.value = undefined
  summaryError.value = ''
  if (!projectId) {
    loadingSummary.value = false
    return
  }
  const controller = new AbortController()
  summaryRequest = controller
  loadingSummary.value = true
  try {
    const result = await loadWorkbench(projectId, date.value,
      AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]))
    if (!controller.signal.aborted) summary.value = result
  } catch (error) {
    if (!controller.signal.aborted) {
      summaryError.value = error instanceof ApiError ? error.message : '工作台数据加载失败'
    }
  } finally {
    if (summaryRequest === controller) loadingSummary.value = false
  }
}

function alertLabel(level: string) {
  if (level === 'revoked') return { suffix: '已撤销', tag: '已撤销' }
  if (level === 'expired') return { suffix: '已失效', tag: '已失效' }
  return { suffix: '即将到期', tag: '即将到期' }
}

async function refreshNotifications() {
  notificationsRequest?.abort()
  const projectId = currentProject.value?.id
  notifications.value = undefined
  notificationsError.value = ''
  if (!projectId) {
    return
  }
  const controller = new AbortController()
  notificationsRequest = controller
  try {
    const result = await loadNotifications(projectId, 7)
    if (!controller.signal.aborted) notifications.value = result
  } catch (error) {
    if (!controller.signal.aborted) {
      notificationsError.value = error instanceof ApiError ? error.message : '通知加载失败'
    }
  }
}

async function refresh() {
  if (checking.value) return
  checking.value = true
  try {
    states.value = await checkServices()
    checkedAt.value = new Date()
  } finally {
    checking.value = false
  }
}

onMounted(refresh)
watch(() => currentProject.value?.id, () => {
  refreshSummary()
  refreshNotifications()
}, { immediate: true })
watch(date, refreshSummary)
onUnmounted(() => {
  summaryRequest?.abort()
  notificationsRequest?.abort()
})
</script>

<template>
  <div class="page-title">
    <div>
      <h1>工作台</h1>
      <p class="page-hint">
        当前项目：{{ currentProject ? (currentProject.displayName || currentProject.name) : '未选择' }}
        · 身份：{{ session.operator ? `${session.operator.displayName}（${session.operator.tenantRole}）` : '未登录' }}
      </p>
    </div>
    <ElButton :icon="Refresh" :loading="checking || loadingSummary" @click="refresh(); refreshSummary()">刷新状态</ElButton>
  </div>
  <section v-if="currentProject" class="service-panel workbench-overview" aria-labelledby="workbench-heading">
    <div class="workbench-header">
      <div>
        <h2 id="workbench-heading">发布概况</h2>
        <p v-if="summary" class="cell-sub">{{ summary.date }}（{{ summary.timezone }}） · 成功按回执确认时间统计</p>
      </div>
      <el-date-picker v-model="date" type="date" value-format="YYYY-MM-DD" placeholder="租户今天" aria-label="统计日期" />
    </div>
    <el-alert v-if="summaryError" :title="summaryError" type="error" :closable="false" show-icon />
    <div v-else-if="summary" class="workbench-counts">
      <router-link v-for="(label, key) in recordBuckets" :key="key" :to="recordsLink(key)">
        <span>{{ label }}</span>
        <strong>{{ summary.counts[key] ?? 0 }}</strong>
      </router-link>
    </div>
    <p v-else aria-live="polite" class="cell-sub">正在加载发布概况</p>
    <div v-if="summary" class="workbench-details">
      <div>
        <h3>当日发布项</h3>
        <ul v-if="summary.recent.length">
          <li v-for="item in summary.recent" :key="item.id">
            {{ item.planName }} · {{ item.accountName }} · {{ publishStatusLabels[item.status] ?? item.status }}
            <el-tag v-if="item.purpose === 'TRIAL'" size="small" effect="plain">试发</el-tag>
          </li>
        </ul>
        <p v-else class="cell-sub">当日没有发布记录</p>
        <router-link class="workbench-detail-link" :to="recordsLink()">查看发布记录</router-link>
      </div>
      <div>
        <h3>矩阵账号</h3>
        <p class="cell-sub">可用 {{ summary.availableAccounts }} · 不可用 {{ summary.unavailableAccounts }}</p>
        <router-link class="workbench-detail-link" to="/channel-accounts">查看矩阵账号</router-link>
        <router-link class="workbench-detail-link" to="/plans">查看排期</router-link>
      </div>
    </div>
  </section>
  <section v-if="currentProject" class="service-panel" aria-labelledby="notifications-heading">
    <div class="panel-heading">
      <h2 id="notifications-heading">需人工介入</h2>
    </div>
    <el-alert v-if="notificationsError" :title="notificationsError" type="error" :closable="false" show-icon />
    <div v-else-if="notifications" class="notifications-grid">
      <div>
        <h3>发布项</h3>
        <ul v-if="notifications.publish.some((bucket) => bucket.count > 0)">
          <li v-for="bucket in notifications.publish" :key="bucket.bucket">
            {{ recordBuckets[bucket.bucket as RecordBucket] ?? bucket.bucket }}：{{ bucket.count }}
            <router-link class="workbench-detail-link" :to="recordsLink(bucket.bucket as RecordBucket, false)">查看</router-link>
          </li>
        </ul>
        <p v-else class="cell-sub">无需人工介入的发布项</p>
      </div>
      <div>
        <h3>账号授权</h3>
        <ul v-if="notifications.accounts.length">
          <li v-for="alert in notifications.accounts" :key="alert.accountId">
            {{ alert.displayName }} · 授权{{ alertLabel(alert.level).suffix }}
            <el-tag :type="alert.level === 'expiring' ? 'warning' : 'danger'" size="small">
              {{ alertLabel(alert.level).tag }}
            </el-tag>
          </li>
        </ul>
        <p v-else class="cell-sub">账号授权状态正常</p>
        <router-link class="workbench-detail-link" to="/channel-accounts">查看矩阵账号</router-link>
      </div>
    </div>
    <p v-else class="cell-sub">正在加载通知</p>
  </section>

  <section class="service-panel" aria-labelledby="services-heading">
    <div class="panel-heading">
      <h2 id="services-heading">基础服务</h2>
      <span v-if="checkedAt" class="checked-at">
        最近检查 <time :datetime="checkedAt.toISOString()">{{ checkedAt.toLocaleTimeString('zh-CN', { hour12: false }) }}</time>
      </span>
    </div>
    <ul class="service-list" aria-live="polite" :aria-busy="checking">
      <li v-for="service in services" :key="service.key" class="service">
        <span class="service-icon" aria-hidden="true"><component :is="service.icon" /></span>
        <div class="service-name">
          <h3>{{ service.name }}</h3>
          <p>{{ service.purpose }}</p>
        </div>
        <span class="status" :class="states?.[service.key]">
          {{ states ? labels[states[service.key]] : '检查中' }}
        </span>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.workbench-overview { margin-bottom: 16px; padding: 18px 22px; }
.workbench-header { display: flex; flex-wrap: wrap; gap: 12px; justify-content: space-between; align-items: center; }
.workbench-header h2, .workbench-details h3 { margin: 0 0 6px; }
.workbench-header h2 { font-size: 17px; }
.workbench-counts { display: grid; grid-template-columns: repeat(auto-fit, minmax(128px, 1fr)); gap: 10px; margin: 14px 0; }
.workbench-counts a { padding: 12px; border: 1px solid #dce3de; border-radius: 8px; color: inherit; text-decoration: none; }
.workbench-counts a:hover, .workbench-counts a:focus-visible { border-color: var(--el-color-primary); }
.workbench-counts span, .workbench-counts strong { display: block; }
.workbench-counts strong { margin-top: 5px; font-size: 23px; }
.workbench-details { display: flex; flex-wrap: wrap; gap: 24px; padding-top: 14px; border-top: 1px solid #dce3de; }
.workbench-details > div { flex: 1 1 240px; }
.workbench-details ul { display: grid; gap: 4px; padding-left: 18px; }
.workbench-detail-link { display: inline-block; margin-right: 16px; color: var(--el-color-primary); }
.notifications-grid { display: flex; flex-wrap: wrap; gap: 24px; }
.notifications-grid > div { flex: 1 1 240px; }
.notifications-grid h3 { margin: 0 0 6px; font-size: 15px; }
.notifications-grid ul { display: grid; gap: 4px; padding-left: 18px; }
</style>
