<script setup lang="ts">
defineOptions({ name: 'MonitoringView' })

import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../api/http'
import {
  loadMonitoring, runRecoveryDrill, verifyRecovery,
  type MonitoringSnapshot, type RecoveryReport, type RecoveryVerification,
} from '../api/monitoring'
import { currentProject, isAdmin } from '../stores/session'

const loading = ref(false)
const busy = ref(false)
const snapshot = ref<MonitoringSnapshot>()
const drillReport = ref<RecoveryReport>()
const verification = ref<RecoveryVerification>()

const statusLabels: Record<string, string> = {
  PENDING: '待发',
  SUBMITTED: '已提交',
  PUBLISHED: '已发布',
  MANUAL_REQUIRED: '待人工处理',
  FAILED: '失败',
  RETRY_WAIT: '等待重试',
  BLOCKED: '阻塞',
  UNKNOWN: '待确认',
  CANCELED: '已取消',
}

const metricLabels: Record<string, string> = {
  expiredLeasesReleased: '租约释放',
  timeoutToUnknown: '超时转待确认',
  retryRequeued: '等待重试重排队',
  total: '回调总数',
  processed: '已归并',
  pending: '待归并',
  available: '可用',
  unavailable: '不可用',
  frozen: '冻结',
}

const publish = computed(() => snapshot.value?.publish)
const creation = computed(() => snapshot.value?.creation)
const media = computed(() => snapshot.value?.media)
const publishedCount = computed(() => publish.value?.statusCounts.PUBLISHED ?? 0)

const statusEntries = computed(() => sortedEntries(publish.value?.statusCounts))
const eventEntries = computed(() => sortedEntries(snapshot.value?.channelEvents))
const accountEntries = computed(() => sortedEntries(snapshot.value?.accounts))
const grainEntries = computed(() => sortedEntries(snapshot.value?.grain))
const recoveryEntries = computed(() => sortedEntries(snapshot.value?.recovery))

function sortedEntries(source: Record<string, number> | undefined): Array<[string, number]> {
  return Object.entries(source ?? {}).sort((left, right) => right[1] - left[1])
}

function labelOf(key: string): string {
  return statusLabels[key] ?? metricLabels[key] ?? key
}

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function formatSeconds(seconds: number): string {
  const value = Math.max(0, Math.trunc(seconds))
  if (value === 0) return '0 秒'
  if (value < 60) return `${value} 秒`
  if (value < 3600) return `${Math.floor(value / 60)} 分 ${value % 60} 秒`
  return `${Math.floor(value / 3600)} 小时 ${Math.floor((value % 3600) / 60)} 分`
}

function formatRate(rate: number): string {
  return `${(rate * 100).toFixed(2)}%`
}

function formatTime(iso: string | undefined): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
}

async function refresh() {
  if (!currentProject.value) {
    snapshot.value = undefined
    return
  }
  loading.value = true
  try {
    snapshot.value = await loadMonitoring(currentProject.value.id)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function runDrill() {
  try {
    await ElMessageBox.confirm(
      '恢复演练会释放过期租约、把超时项转待确认、重排等待重试项并归并渠道回调，影响到本租户的全部项目。',
      '执行恢复演练',
      { type: 'warning', confirmButtonText: '执行', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busy.value = true
  try {
    drillReport.value = await runRecoveryDrill()
    ElMessage.success('恢复演练已执行')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    busy.value = false
  }
}

async function runVerify() {
  busy.value = true
  try {
    verification.value = await verifyRecovery()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    busy.value = false
  }
}

watch(() => currentProject.value?.id, () => {
  drillReport.value = undefined
  verification.value = undefined
  void refresh()
})

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>运行监控</h1>
      <p class="page-hint">
        积压、阻塞与失败按租户口径统计，账号信息只统计当前项目。恢复演练与账务核验仅租户管理员可执行，演练会修改数据。
      </p>
    </div>
    <div class="page-actions">
      <span v-if="snapshot" class="checked-at">采样于 <time>{{ formatTime(snapshot.generatedAt) }}</time></span>
      <el-button :loading="loading" :disabled="!currentProject" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="运行指标按客户项目读取，请先在「客户项目」中切换项目。" />

  <template v-else>
    <div class="grain-cards" v-loading="loading">
      <div class="grain-card">
        <span class="cell-sub">到期未执行</span>
        <strong>{{ publish?.queueBacklog ?? 0 }}</strong>
        <span class="cell-sub">可执行且已到点，等待 Worker 或终端认领</span>
      </div>
      <div class="grain-card">
        <span class="cell-sub">最老延迟</span>
        <strong>{{ formatSeconds(publish?.oldestDelaySeconds ?? 0) }}</strong>
        <span class="cell-sub">最老一项超过计划时刻的时间</span>
      </div>
      <div class="grain-card">
        <span class="cell-sub">待确认 / 待人工</span>
        <strong>{{ publish?.unknownCount ?? 0 }} / {{ publish?.manualRequiredCount ?? 0 }}</strong>
        <span class="cell-sub">需要人工对账与回执</span>
      </div>
      <div class="grain-card">
        <span class="cell-sub">阻塞</span>
        <strong>{{ publish?.blockedCount ?? 0 }}</strong>
        <span class="cell-sub">账号授权或额度不满足</span>
      </div>
      <div class="grain-card">
        <span class="cell-sub">尝试失败率</span>
        <strong>{{ formatRate(publish?.attemptFailureRate ?? 0) }}</strong>
        <span class="cell-sub">{{ publish?.attemptsFailed ?? 0 }} / {{ publish?.attemptsTotal ?? 0 }} 次尝试</span>
      </div>
      <div class="grain-card">
        <span class="cell-sub">已发布</span>
        <strong>{{ publishedCount }}</strong>
        <span class="cell-sub">按发布项状态统计</span>
      </div>
    </div>

    <div class="monitor-grid">
      <section class="data-panel monitor-card">
        <div class="panel-caption">发布项状态分布</div>
        <div v-if="statusEntries.length" class="monitor-chips">
          <el-tag v-for="[key, count] in statusEntries" :key="key" effect="plain" size="small"
            :type="key === 'PUBLISHED' ? 'success' : key === 'FAILED' || key === 'BLOCKED' ? 'danger' : key === 'UNKNOWN' || key === 'MANUAL_REQUIRED' ? 'warning' : 'info'">
            {{ labelOf(key) }} {{ count }}
          </el-tag>
        </div>
        <p v-else class="monitor-empty">本租户还没有发布项。</p>
      </section>

      <section class="data-panel monitor-card">
        <div class="panel-caption">创作任务</div>
        <dl class="monitor-list">
          <div><dt>子任务总数</dt><dd>{{ creation?.jobsTotal ?? 0 }}</dd></div>
          <div><dt>待处理</dt><dd>{{ creation?.jobsPending ?? 0 }}</dd></div>
          <div><dt>失败</dt><dd>{{ creation?.jobsFailed ?? 0 }}</dd></div>
          <div><dt>失败率</dt><dd>{{ formatRate(creation?.failureRate ?? 0) }}</dd></div>
        </dl>
        <p class="monitor-note">待处理数长期不为 0 说明 Worker 没有以 worker profile 启动。</p>
      </section>

      <section class="data-panel monitor-card">
        <div class="panel-caption">素材派生队列</div>
        <dl class="monitor-list">
          <div><dt>待处理</dt><dd>{{ media?.pending ?? 0 }}</dd></div>
          <div><dt>处理中</dt><dd>{{ media?.running ?? 0 }}</dd></div>
          <div><dt>失败</dt><dd>{{ media?.failed ?? 0 }}</dd></div>
          <div><dt>最老等待</dt><dd>{{ formatSeconds(media?.oldestPendingSeconds ?? 0) }}</dd></div>
        </dl>
      </section>

      <section class="data-panel monitor-card">
        <div class="panel-caption">渠道回调事件</div>
        <dl v-if="eventEntries.length" class="monitor-list">
          <div v-for="[key, count] in eventEntries" :key="key"><dt>{{ labelOf(key) }}</dt><dd>{{ count }}</dd></div>
        </dl>
        <p v-else class="monitor-empty">还没有收到渠道回调。</p>
      </section>

      <section class="data-panel monitor-card">
        <div class="panel-caption">账号与算粒</div>
        <dl class="monitor-list">
          <div v-for="[key, count] in accountEntries" :key="`account-${key}`">
            <dt>账号 · {{ labelOf(key) }}</dt><dd>{{ count }}</dd>
          </div>
          <div v-for="[key, count] in grainEntries" :key="`grain-${key}`">
            <dt>算粒 · {{ key === 'available' ? '可用' : key === 'frozen' ? '冻结' : key }}</dt><dd>{{ count }}</dd>
          </div>
        </dl>
      </section>

      <section class="data-panel monitor-card">
        <div class="panel-caption">恢复累计</div>
        <dl v-if="recoveryEntries.length" class="monitor-list">
          <div v-for="[key, count] in recoveryEntries" :key="key"><dt>{{ labelOf(key) }}</dt><dd>{{ count }}</dd></div>
        </dl>
        <p v-else class="monitor-empty">还没有尝试记录。</p>
        <p class="monitor-note">租约释放与超时转待确认由后台恢复任务累计，不是单次演练结果。</p>
      </section>
    </div>

    <section class="data-panel monitor-actions">
      <div class="panel-caption">恢复演练与账务核验</div>
      <div class="monitor-action-row">
        <div>
          <strong>执行一轮恢复</strong>
          <p class="monitor-note">释放过期租约、超时项转待确认、等待重试项重排队、归并渠道回调。仅租户管理员可执行。</p>
        </div>
        <el-button type="primary" :disabled="!isAdmin" :loading="busy" @click="runDrill">执行恢复演练</el-button>
      </div>
      <div v-if="drillReport" class="monitor-result">
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="释放租约">{{ drillReport.expiredLeases }}</el-descriptions-item>
          <el-descriptions-item label="超时转待确认">{{ drillReport.timeoutToUnknown }}</el-descriptions-item>
          <el-descriptions-item label="重排队">{{ drillReport.retryRequeued }}</el-descriptions-item>
          <el-descriptions-item label="回调归并">{{ drillReport.eventsReplayed }}</el-descriptions-item>
          <el-descriptions-item label="剩余待归并">{{ drillReport.eventsRemaining }}</el-descriptions-item>
          <el-descriptions-item label="尝试计数修复">{{ drillReport.attemptsRepaired }}</el-descriptions-item>
        </el-descriptions>
        <p class="monitor-note">完成于 {{ formatTime(drillReport.completedAt) }}</p>
      </div>

      <div class="monitor-action-row">
        <div>
          <strong>核验账务一致性</strong>
          <p class="monitor-note">核对算粒总账、钱包余额与已确认作品数，只读不修改数据。</p>
        </div>
        <el-button :loading="busy" @click="runVerify">开始核验</el-button>
      </div>
      <div v-if="verification" class="monitor-result">
        <el-alert :type="verification.grainConsistent && verification.attemptMismatches === 0 ? 'success' : 'warning'"
          :closable="false" show-icon
          :title="verification.grainConsistent ? '算粒总账一致' : '算粒总账存在差异，需要人工排查'"
          :description="`流水 ${verification.ledgerEntries} 条；钱包 ${verification.walletAvailable} 可用 / ${verification.walletFrozen} 冻结；重算 ${verification.recomputedAvailable} 可用 / ${verification.recomputedFrozen} 冻结；已确认作品 ${verification.confirmedWorks} 件；尝试计数不一致 ${verification.attemptMismatches} 项。`" />
        <p class="monitor-note">核验于 {{ formatTime(verification.verifiedAt) }}</p>
      </div>
    </section>
  </template>
</template>

<style scoped>
.monitor-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 14px;
  margin: 14px 0;
}
.monitor-card { padding: 6px 14px 14px; }
.monitor-chips { display: flex; flex-wrap: wrap; gap: 8px; padding-top: 6px; }
.monitor-list { display: grid; gap: 8px; margin: 6px 0 0; }
.monitor-list > div { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; font-size: 13px; }
.monitor-list dt { color: #5c6c65; }
.monitor-list dd { margin: 0; font-weight: 600; color: #1f4b3d; font-variant-numeric: tabular-nums; }
.monitor-empty { padding: 6px 0 0; color: #8a9a92; font-size: 13px; }
.monitor-note { margin: 8px 0 0; color: #8a9a92; font-size: 12px; line-height: 1.6; }
.monitor-actions { padding: 6px 18px 18px; }
.monitor-action-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 14px 0;
  border-top: 1px solid #e4eae6;
}
.monitor-action-row strong { font-size: 14px; color: #202f2d; }
.monitor-result { padding-bottom: 6px; }
</style>
