<script setup lang="ts">
defineOptions({ name: 'PublishRecordsView' })

import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import {
  batchReceipt, batchReconcile, batchRetry, deleteEvidence, downloadEvidence, downloadMaterials,
  exportDelivery, listEvidence, listRecords, publishStatusLabels as statusLabels, recordBuckets,
  reconcileItem, retryItem, skipItem, submitReceipt, uploadEvidence, type BatchReconcileItem,
  type EvidenceView, type RecordBucket, type RecordView,
} from '../api/publishing'
import { canEditPlans, currentProject, isAdmin, session } from '../stores/session'

const route = useRoute()
const router = useRouter()
const contentType = computed(() => {
  if (route.query.contentType === 'ALL') return ''
  return route.query.contentType === 'VIDEO' ? 'VIDEO' : 'IMAGE_POST'
})
const pageTitle = computed(() => !contentType.value ? '发布记录' :
  contentType.value === 'VIDEO' ? '视频发布记录' : '图文发布记录')
const canReview = computed(() => isAdmin.value || currentProject.value?.members.some(
  (member) => member.memberId === session.operator?.memberId && member.role === 'REVIEWER',
))

const statusTypes: Record<string, string> = {
  PENDING: 'info', MANUAL_REQUIRED: 'warning', RUNNING: 'warning', LEASED: 'warning',
  DISPATCHING: 'warning', SUCCEEDED: 'success', FAILED: 'danger', SKIPPED: 'info', CANCELED: 'info',
  UNKNOWN: 'warning', BLOCKED: 'warning', RETRY_WAIT: 'warning',
}
const channelLabels: Record<string, string> = {
  DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}

const loading = ref(false)
const records = ref<RecordView[]>([])
const selected = ref<RecordView[]>([])
const statusFilter = computed({
  get: () => typeof route.query.status === 'string' ? route.query.status : '',
  set: (status: string) => void router.replace({ query: { ...route.query, status: status || undefined, bucket: undefined } }),
})
const dateFilter = computed({
  get: () => typeof route.query.date === 'string' ? route.query.date : '',
  set: (date: string | null) => void router.replace({ query: { ...route.query, date: date || undefined } }),
})
const bucket = computed(() => typeof route.query.bucket === 'string' && Object.hasOwn(recordBuckets, route.query.bucket)
  ? route.query.bucket as RecordBucket : undefined)
const pageSize = 50
const pageStarts = ref([''])
const hasNextPage = ref(false)
const exportVisible = ref(false)
const exportDates = ref<[string, string] | null>(null)
const exporting = ref(false)
let exportRequest: AbortController | undefined
const drawerVisible = ref(false)
const active = ref<RecordView | null>(null)
const receiptVisible = ref(false)
const receiptTarget = ref<RecordView | null>(null)
const receiptForm = reactive({ result: 'SUCCEEDED', receiptUrl: '', note: '', externalId: '', publishedAt: null as Date | null })
const batchVisible = ref(false)
const batchForm = reactive({ result: 'SUCCEEDED', receiptUrl: '', note: '', externalId: '', publishedAt: null as Date | null })
const batchSaving = ref(false)
const batchReconcileVisible = ref(false)
const batchReconcileForm = reactive({
  conclusion: 'SUCCEEDED', reason: '', externalId: '', receiptUrl: '', publishedAt: null as Date | null,
})
const batchReconcileSaving = ref(false)
const batchRetrySaving = ref(false)
const reconcileVisible = ref(false)
const reconcileTarget = ref<RecordView | null>(null)
const reconcileForm = reactive({ conclusion: 'SUCCEEDED', reason: '', externalId: '', receiptUrl: '', publishedAt: null as Date | null })
const evidenceVisible = ref(false)
const evidenceTarget = ref<RecordView | null>(null)
const evidences = ref<EvidenceView[]>([])
const evidenceForm = reactive({ kind: 'SEARCH', keyword: '', channel: '', region: '', source: 'MANUAL', note: '' })
const evidenceFile = ref<File | null>(null)
const evidenceSaving = ref(false)
const downloading = ref('')
const savingReceipt = ref(false)
let recordsRequest: AbortController | undefined

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.hint ? error.message + '（' + error.hint + '）' : error.message
  }
  return '请求失败，请稍后重试'
}

async function refresh() {
  recordsRequest?.abort()
  const projectId = currentProject.value?.id
  if (!projectId) {
    records.value = []
    loading.value = false
    return
  }
  const controller = new AbortController()
  recordsRequest = controller
  loading.value = true
  try {
    const result = await listRecords(projectId, {
      status: statusFilter.value, contentType: contentType.value, date: dateFilter.value,
      bucket: bucket.value ?? '', beforeId: pageStarts.value.at(-1) ?? '', limit: pageSize + 1,
    },
      AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]))
    if (!controller.signal.aborted) {
      records.value = result.slice(0, pageSize)
      hasNextPage.value = result.length > pageSize
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      records.value = []
      hasNextPage.value = false
      ElMessage.error(errorMessage(error))
    }
  } finally {
    if (recordsRequest === controller) loading.value = false
  }
}

watch(() => currentProject.value?.id, () => {
  records.value = []
  selected.value = []
  drawerVisible.value = false
  receiptVisible.value = false
  batchVisible.value = false
  reconcileVisible.value = false
  evidenceVisible.value = false
  active.value = null
  receiptTarget.value = null
  reconcileTarget.value = null
  evidenceTarget.value = null
  exportVisible.value = false
  exportRequest?.abort()
})
watch([() => route.path, () => currentProject.value?.id, statusFilter, contentType, dateFilter, bucket], () => {
  recordsRequest?.abort()
  if (route.path !== '/publish-records') return
  records.value = []
  selected.value = []
  hasNextPage.value = false
  pageStarts.value = ['']
  void refresh()
}, { immediate: true })
onUnmounted(() => {
  recordsRequest?.abort()
  exportRequest?.abort()
})

function changePage(next: boolean) {
  if (loading.value) return
  if (next) {
    const cursor = records.value.at(-1)?.detail.id
    if (!cursor || !hasNextPage.value) return
    pageStarts.value.push(cursor)
  } else if (pageStarts.value.length > 1) {
    pageStarts.value.pop()
  }
  void refresh()
}

function openExport() {
  exportDates.value = dateFilter.value ? [dateFilter.value, dateFilter.value] : null
  exportVisible.value = true
}

async function saveExport() {
  const projectId = currentProject.value?.id
  if (!projectId || !exportDates.value || exporting.value) return
  const [from, to] = exportDates.value
  const controller = new AbortController()
  exportRequest = controller
  exporting.value = true
  try {
    const blob = await exportDelivery(projectId, from, to,
      AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]))
    if (!controller.signal.aborted) {
      downloadFile(blob, 'delivery-' + from + '-' + to + '.csv')
      exportVisible.value = false
    }
  } catch (error) {
    if (!controller.signal.aborted) ElMessage.error(errorMessage(error))
  } finally {
    exportRequest = undefined
    exporting.value = false
  }
}

function downloadFile(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function openDetail(record: RecordView) {
  active.value = record
  drawerVisible.value = true
}

function openReceipt(record: RecordView) {
  receiptTarget.value = record
  receiptForm.result = 'SUCCEEDED'
  receiptForm.receiptUrl = ''
  receiptForm.note = ''
  receiptForm.externalId = ''
  receiptForm.publishedAt = null
  receiptVisible.value = true
}

async function saveReceipt() {
  if (!receiptTarget.value || savingReceipt.value) return
  if (receiptForm.result === 'SUCCEEDED' && !receiptForm.externalId.trim() && !receiptForm.receiptUrl.trim()) {
    ElMessage.warning('已发布回执须填写作品 ID 或凭证链接')
    return
  }
  if (receiptForm.result === 'FAILED' && !receiptForm.note.trim()) {
    ElMessage.warning('未发布回执须填写原因')
    return
  }
  savingReceipt.value = true
  try {
    await submitReceipt(receiptTarget.value.detail.id, {
      result: receiptForm.result,
      receiptUrl: receiptForm.receiptUrl.trim() || null,
      note: receiptForm.note.trim() || null,
      externalId: receiptForm.externalId.trim() || null,
      publishedAt: receiptForm.result === 'SUCCEEDED' ? receiptForm.publishedAt?.toISOString() : undefined,
    })
    ElMessage.success('回执已登记')
    receiptVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    savingReceipt.value = false
  }
}

function openBatch() {
  if (selected.value.length === 0) {
    ElMessage.warning('请先选择需要回执的发布项')
    return
  }
  batchForm.result = 'SUCCEEDED'
  batchForm.receiptUrl = ''
  batchForm.note = ''
  batchForm.externalId = ''
  batchForm.publishedAt = null
  batchVisible.value = true
}

async function saveBatch() {
  const itemIds = selected.value.map((record) => record.detail.id)
  if (batchForm.result === 'SUCCEEDED' && !batchForm.externalId.trim() && !batchForm.receiptUrl.trim()) {
    ElMessage.warning('已发布回执须填写作品 ID 或凭证链接')
    return
  }
  if (batchForm.result === 'FAILED' && !batchForm.note.trim()) {
    ElMessage.warning('未发布回执须填写原因')
    return
  }
  batchSaving.value = true
  try {
    const results = await batchReceipt(itemIds, {
      result: batchForm.result,
      receiptUrl: batchForm.receiptUrl.trim() || null,
      note: batchForm.note.trim() || null,
      externalId: batchForm.externalId.trim() || null,
      publishedAt: batchForm.result === 'SUCCEEDED' ? batchForm.publishedAt?.toISOString() : undefined,
    })
    ElMessage.success('已登记 ' + results.length + ' 条回执')
    batchVisible.value = false
    selected.value = []
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    batchSaving.value = false
  }
}

function openBatchReconcile() {
  const targets = selected.value.filter((record) => record.detail.status === 'UNKNOWN')
  if (targets.length === 0) {
    ElMessage.warning('请先选择待确认的发布项')
    return
  }
  batchReconcileForm.conclusion = 'SUCCEEDED'
  batchReconcileForm.reason = ''
  batchReconcileForm.externalId = ''
  batchReconcileForm.receiptUrl = ''
  batchReconcileForm.publishedAt = null
  batchReconcileVisible.value = true
}

async function saveBatchReconcile() {
  const targets = selected.value.filter((record) => record.detail.status === 'UNKNOWN')
  if (targets.length === 0 || batchReconcileSaving.value) return
  if (!batchReconcileForm.reason.trim()) {
    ElMessage.warning('对账须填写核对理由')
    return
  }
  if (batchReconcileForm.conclusion === 'SUCCEEDED' && !batchReconcileForm.externalId.trim()
      && !batchReconcileForm.receiptUrl.trim()) {
    ElMessage.warning('已发布还须提供作品 ID 或凭证链接')
    return
  }
  const items: BatchReconcileItem[] = targets.map((record) => ({
    itemId: record.detail.id,
    conclusion: batchReconcileForm.conclusion,
    reason: batchReconcileForm.reason.trim(),
    externalId: batchReconcileForm.externalId.trim() || null,
    receiptUrl: batchReconcileForm.receiptUrl.trim() || null,
    publishedAt: batchReconcileForm.conclusion === 'SUCCEEDED'
        && batchReconcileForm.publishedAt ? batchReconcileForm.publishedAt.toISOString() : undefined,
  }))
  batchReconcileSaving.value = true
  try {
    await batchReconcile(items)
    ElMessage.success('已批量对账 ' + items.length + ' 条')
    batchReconcileVisible.value = false
    selected.value = []
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    batchReconcileSaving.value = false
  }
}

async function batchRetrySelected() {
  // 阻塞项也要能批量重排队：设备上报阻塞后，持有人处理完只能在页面上重试
  const targets = selected.value.filter((record) => ['FAILED', 'RETRY_WAIT', 'BLOCKED'].includes(record.detail.status))
  if (targets.length === 0) {
    ElMessage.warning('请先选择失败、等待重试或阻塞的发布项')
    return
  }
  if (batchRetrySaving.value) return
  batchRetrySaving.value = true
  try {
    await batchRetry(targets.map((record) => record.detail.id))
    ElMessage.success('已批量重试 ' + targets.length + ' 条')
    selected.value = []
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    batchRetrySaving.value = false
  }
}

function openReconcile(record: RecordView) {
  reconcileTarget.value = record
  reconcileForm.conclusion = 'SUCCEEDED'
  reconcileForm.reason = ''
  reconcileForm.externalId = ''
  reconcileForm.receiptUrl = ''
  reconcileForm.publishedAt = null
  reconcileVisible.value = true
}

async function saveReconcile() {
  if (!reconcileTarget.value || !reconcileForm.reason.trim()) {
    ElMessage.warning('对账须填写核对理由')
    return
  }
  if (reconcileForm.conclusion === 'SUCCEEDED' && !reconcileForm.externalId.trim() && !reconcileForm.receiptUrl.trim()) {
    ElMessage.warning('已发布对账须填写作品 ID 或凭证链接')
    return
  }
  try {
    await reconcileItem(reconcileTarget.value.detail.id, {
      conclusion: reconcileForm.conclusion,
      reason: reconcileForm.reason.trim(),
      externalId: reconcileForm.externalId.trim() || null,
      receiptUrl: reconcileForm.receiptUrl.trim() || null,
      publishedAt: reconcileForm.conclusion === 'SUCCEEDED' ? reconcileForm.publishedAt?.toISOString() : undefined,
    })
    ElMessage.success('对账结论已记录')
    reconcileVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function download(record: RecordView) {
  if (downloading.value) return
  const id = record.detail.id
  downloading.value = id
  try {
    downloadFile(await downloadMaterials(id), 'publish-' + id + '.zip')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    downloading.value = ''
  }
}

async function retry(record: RecordView) {
  try {
    await retryItem(record.detail.id)
    ElMessage.success('已重新排队')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function skip(record: RecordView) {
  try {
    await skipItem(record.detail.id)
    ElMessage.success('已跳过')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function openEvidence(record: RecordView) {
  evidenceTarget.value = record
  evidenceForm.kind = 'SEARCH'
  evidenceForm.keyword = ''
  evidenceForm.channel = record.detail.channel
  evidenceForm.region = ''
  evidenceForm.source = 'MANUAL'
  evidenceForm.note = ''
  evidenceFile.value = null
  await loadEvidence()
  evidenceVisible.value = true
}

async function loadEvidence() {
  if (!evidenceTarget.value) return
  try {
    evidences.value = await listEvidence(evidenceTarget.value.detail.id)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function onEvidenceFile(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  evidenceFile.value = file ?? null
}

async function saveEvidence() {
  if (!evidenceTarget.value || evidenceSaving.value) return
  const form = new FormData()
  form.set('kind', evidenceForm.kind)
  form.set('keyword', evidenceForm.keyword)
  form.set('channel', evidenceForm.channel)
  form.set('region', evidenceForm.region)
  form.set('source', evidenceForm.source)
  form.set('note', evidenceForm.note)
  if (evidenceFile.value) {
    form.set('screenshot', evidenceFile.value)
  }
  evidenceSaving.value = true
  try {
    await uploadEvidence(evidenceTarget.value.detail.id, form)
    ElMessage.success('凭证已保存')
    evidenceForm.keyword = ''
    evidenceForm.region = ''
    evidenceForm.note = ''
    evidenceFile.value = null
    await loadEvidence()
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    evidenceSaving.value = false
  }
}

async function removeEvidence(evidence: EvidenceView) {
  try {
    await deleteEvidence(evidence.id)
    ElMessage.success('凭证已删除')
    await loadEvidence()
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function saveEvidenceFile(evidence: EvidenceView) {
  if (!evidence.objectKey) return
  try {
    const file = await downloadEvidence(evidence.id)
    downloadFile(file, evidence.objectKey.split('/').at(-1) ?? 'evidence')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function canReceipt(record: RecordView): boolean {
  return record.detail.mode === 'MANUAL' && ['MANUAL_REQUIRED', 'RUNNING', 'FAILED'].includes(record.detail.status)
}

function receiptLink(value: string | null): string | undefined {
  return value && /^https?:\/\//i.test(value) ? value : undefined
}

function publishedLabel(record: RecordView): string {
  return record.detail.publishedAt
    ? new Date(record.detail.publishedAt).toLocaleString('zh-CN', { hour12: false })
    : '—'
}
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ pageTitle }}</h1>
      <p v-if="dateFilter" class="page-hint">日期按租户时区。成功按回执确认日期，其他状态按计划日期。</p>
      <p v-else class="page-hint">筛选「待人工处理」，下载稿件素材包并在平台发布后登记回执；待确认项需核对后对账。</p>
    </div>
    <div class="page-actions records-filters">
      <el-tag v-if="bucket" closable @close="router.replace({ query: { ...route.query, bucket: undefined } })">
        {{ recordBuckets[bucket] }}
      </el-tag>
      <el-date-picker v-model="dateFilter" type="date" size="small" value-format="YYYY-MM-DD"
                      style="width: 136px" placeholder="记录日期" aria-label="记录日期" />
      <el-select v-if="!bucket" v-model="statusFilter" size="small" style="width: 140px" placeholder="全部状态" aria-label="发布状态筛选">
        <el-option label="全部状态" value="" />
        <el-option v-for="(label, status) in statusLabels" :key="status" :label="label" :value="status" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canReview" type="primary" @click="openExport">导出交付</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <div class="records-toolbar">
      <el-button v-if="canEditPlans" size="small" type="success" plain :disabled="selected.length === 0" @click="openBatch">
        批量回执（{{ selected.length }}）
      </el-button>
      <el-button v-if="canEditPlans" size="small" type="warning" plain :disabled="selected.length === 0" @click="openBatchReconcile">
        批量对账
      </el-button>
      <el-button v-if="canEditPlans" size="small" type="primary" plain :disabled="selected.length === 0"
                 :loading="batchRetrySaving" @click="batchRetrySelected">
        批量重试
      </el-button>
    </div>
    <el-table :data="records" v-loading="loading" stripe empty-text="还没有发布记录"
              @selection-change="(rows: RecordView[]) => selected = rows">
      <el-table-column type="selection" width="44" :selectable="(row: RecordView) => canReceipt(row)" />
      <el-table-column label="计划 / 稿件" min-width="220">
        <template #default="{ row }">
          <div class="cell-title">{{ row.detail.draftTitle }}（v{{ row.detail.draftVersion }}）</div>
          <div class="cell-sub">
            {{ row.detail.planName }} · {{ row.detail.mode === 'MANUAL' ? '人工交付' : '模拟执行' }}
            <el-tag v-if="row.detail.purpose === 'TRIAL'" size="small" effect="plain">试发</el-tag>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="账号" width="160">
        <template #default="{ row }">
          <div>{{ row.detail.accountName }}</div>
          <div class="cell-sub">{{ channelLabels[row.detail.channel] ?? row.detail.channel }}</div>
        </template>
      </el-table-column>
      <el-table-column label="计划时点" width="140">
        <template #default="{ row }">{{ row.detail.scheduledLocal }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTypes[row.detail.status] ?? 'info'">
            {{ statusLabels[row.detail.status] ?? row.detail.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="实际发布" width="150">
        <template #default="{ row }">{{ publishedLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="凭证" width="70">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEvidence(row)">{{ row.detail.searchEvidenceCount }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="尝试" width="60">
        <template #default="{ row }">{{ row.detail.attempts }}</template>
      </el-table-column>
      <el-table-column label="回执" min-width="150">
        <template #default="{ row }">
          <a v-if="receiptLink(row.detail.receiptUrl)" :href="receiptLink(row.detail.receiptUrl)"
             target="_blank" rel="noreferrer">查看凭证</a>
          <div v-if="row.detail.externalId" class="cell-sub">{{ row.detail.externalId }}</div>
          <span v-if="!receiptLink(row.detail.receiptUrl) && !row.detail.externalId" class="cell-sub">
            {{ row.detail.lastError || '—' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">尝试</el-button>
          <el-button v-if="row.detail.mode === 'MANUAL'" link type="primary" :loading="downloading === row.detail.id"
                     :disabled="Boolean(downloading) && downloading !== row.detail.id" @click="download(row)">下载素材包</el-button>
          <el-button v-if="canEditPlans && canReceipt(row)" link type="success" @click="openReceipt(row)">回执</el-button>
          <el-button v-if="canReview && row.detail.status === 'UNKNOWN'" link type="warning" @click="openReconcile(row)">对账</el-button>
          <el-button v-if="canEditPlans && ['FAILED', 'RETRY_WAIT', 'BLOCKED'].includes(row.detail.status)" link type="primary"
                     @click="retry(row)">重试</el-button>
          <el-button v-if="canEditPlans && ['PENDING', 'MANUAL_REQUIRED', 'FAILED', 'RETRY_WAIT', 'BLOCKED'].includes(row.detail.status)" link type="danger"
                     @click="skip(row)">跳过</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="hasNextPage || pageStarts.length > 1" class="records-pagination">
      <el-button size="small" :disabled="loading || pageStarts.length === 1" @click="changePage(false)">上一页</el-button>
      <span>第 {{ pageStarts.length }} 页</span>
      <el-button size="small" :disabled="loading || !hasNextPage" @click="changePage(true)">下一页</el-button>
    </div>
  </section>

  <el-drawer v-model="drawerVisible" title="执行尝试" size="42%">
    <div v-if="active" class="prompt-detail">
      <div class="cell-sub">{{ active.detail.draftTitle }} · {{ active.detail.accountName }}</div>
      <el-table :data="active.attempts" size="small" empty-text="还没有尝试记录">
        <el-table-column label="#" width="50">
          <template #default="{ row }">{{ row.attemptNo }}</template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTypes[row.result] ?? 'info'" effect="plain">
              {{ statusLabels[row.result] ?? row.result }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="凭证 / 错误" min-width="200">
          <template #default="{ row }">
            <a v-if="receiptLink(row.receiptUrl)" :href="receiptLink(row.receiptUrl)" target="_blank" rel="noreferrer">查看凭证</a>
            <div v-if="row.externalId" class="cell-sub">{{ row.externalId }}</div>
            <div class="cell-sub">{{ row.error || row.receiptNote || (!row.externalId && !receiptLink(row.receiptUrl) ? '—' : '') }}</div>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ new Date(row.finishedAt ?? row.startedAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
        </el-table-column>
      </el-table>
    </div>
  </el-drawer>

  <el-dialog v-model="receiptVisible" title="登记人工回执" width="520px">
    <el-form label-width="90px">
      <el-form-item label="结果">
        <el-radio-group v-model="receiptForm.result">
          <el-radio-button label="SUCCEEDED">已发布</el-radio-button>
          <el-radio-button label="FAILED">未发布</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="receiptForm.result === 'SUCCEEDED'" label="作品 ID">
        <el-input v-model="receiptForm.externalId" maxlength="128" placeholder="作品 ID 与凭证链接至少填一项" />
      </el-form-item>
      <el-form-item label="凭证链接">
        <el-input v-model="receiptForm.receiptUrl" maxlength="1024" placeholder="平台作品链接或截图链接" />
      </el-form-item>
      <el-form-item v-if="receiptForm.result === 'SUCCEEDED'" label="实际发布时间" label-width="110px">
        <el-date-picker v-model="receiptForm.publishedAt" type="datetime" placeholder="可选，填写已核实的时间" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="receiptForm.note" type="textarea" :rows="3" maxlength="500"
                  :placeholder="receiptForm.result === 'FAILED' ? '未发布原因（必填）' : '可选'" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="receiptVisible = false">取消</el-button>
      <el-button type="primary" :loading="savingReceipt" @click="saveReceipt">保存回执</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="batchVisible" title="批量登记回执" width="520px">
    <p class="cell-sub">对选中的 {{ selected.length }} 条人工发布项应用同一回执结果。</p>
    <el-form label-width="90px">
      <el-form-item label="结果">
        <el-radio-group v-model="batchForm.result">
          <el-radio-button label="SUCCEEDED">已发布</el-radio-button>
          <el-radio-button label="FAILED">未发布</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="batchForm.result === 'SUCCEEDED'" label="作品 ID">
        <el-input v-model="batchForm.externalId" maxlength="128" placeholder="作品 ID 与凭证链接至少填一项" />
      </el-form-item>
      <el-form-item label="凭证链接">
        <el-input v-model="batchForm.receiptUrl" maxlength="1024" />
      </el-form-item>
      <el-form-item v-if="batchForm.result === 'SUCCEEDED'" label="实际发布时间" label-width="110px">
        <el-date-picker v-model="batchForm.publishedAt" type="datetime" placeholder="可选，填写已核实的共同时间" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="batchForm.note" type="textarea" :rows="3" maxlength="500"
                  :placeholder="batchForm.result === 'FAILED' ? '未发布原因（必填）' : '可选'" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="batchVisible = false">取消</el-button>
      <el-button type="primary" :loading="batchSaving" @click="saveBatch">批量保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="batchReconcileVisible" title="批量对账待确认项" width="560px">
    <p class="cell-sub">对选中的 {{ selected.filter((record: RecordView) => record.detail.status === "UNKNOWN").length }} 条待确认项应用同一对账结论。</p>
    <el-form label-width="90px">
      <el-form-item label="结论">
        <el-radio-group v-model="batchReconcileForm.conclusion">
          <el-radio-button label="SUCCEEDED">已发布</el-radio-button>
          <el-radio-button label="FAILED">未发布</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="作品 ID">
        <el-input v-model="batchReconcileForm.externalId" maxlength="128" />
      </el-form-item>
      <el-form-item label="凭证链接">
        <el-input v-model="batchReconcileForm.receiptUrl" maxlength="1024" />
      </el-form-item>
      <el-form-item label="发布时间">
        <el-date-picker v-model="batchReconcileForm.publishedAt" type="datetime"
                        placeholder="可选，填写已核实的共同时间" />
      </el-form-item>
      <el-form-item label="核对理由" required>
        <el-input v-model="batchReconcileForm.reason" type="textarea" :rows="3" maxlength="500"
                  placeholder="人工核对平台作品后的结论依据" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="batchReconcileVisible = false">取消</el-button>
      <el-button type="primary" :loading="batchReconcileSaving" @click="saveBatchReconcile">批量保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="reconcileVisible" title="待确认项对账" width="520px">
    <el-form label-width="90px">
      <el-form-item label="结论">
        <el-radio-group v-model="reconcileForm.conclusion">
          <el-radio-button label="SUCCEEDED">已发布</el-radio-button>
          <el-radio-button label="FAILED">未发布</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="作品 ID">
        <el-input v-model="reconcileForm.externalId" maxlength="128" />
      </el-form-item>
      <el-form-item label="凭证链接">
        <el-input v-model="reconcileForm.receiptUrl" maxlength="1024" />
      </el-form-item>
      <el-form-item v-if="reconcileForm.conclusion === 'SUCCEEDED'" label="实际发布时间" label-width="110px">
        <el-date-picker v-model="reconcileForm.publishedAt" type="datetime" placeholder="可选，填写已核实的时间" />
      </el-form-item>
      <el-form-item label="核对理由" required>
        <el-input v-model="reconcileForm.reason" type="textarea" :rows="3" maxlength="500" placeholder="人工核对平台作品后的结论依据" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="reconcileVisible = false">取消</el-button>
      <el-button type="primary" @click="saveReconcile">保存对账</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="evidenceVisible" title="发布凭证" width="640px">
    <el-table :data="evidences" size="small" empty-text="还没有凭证">
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ row.kind === 'SEARCH' ? '搜索截图' : '发布回执' }}</template>
      </el-table-column>
      <el-table-column label="关键词" min-width="120">
        <template #default="{ row }">{{ row.keyword || '—' }}</template>
      </el-table-column>
      <el-table-column label="渠道 / 地区" min-width="130">
        <template #default="{ row }">{{ channelLabels[row.channel ?? ''] ?? row.channel ?? '—' }} · {{ row.region || '—' }}</template>
      </el-table-column>
      <el-table-column label="采集时间" width="150">
        <template #default="{ row }">{{ row.capturedAt ? new Date(row.capturedAt).toLocaleString('zh-CN', { hour12: false }) : '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button v-if="row.objectKey" link type="primary" @click="saveEvidenceFile(row)">下载</el-button>
          <el-button v-if="canEditPlans" link type="danger" @click="removeEvidence(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-divider v-if="canEditPlans" content-position="left">新增凭证</el-divider>
    <el-form v-if="canEditPlans" label-width="80px">
      <el-form-item label="类型">
        <el-select v-model="evidenceForm.kind" style="width: 160px">
          <el-option label="搜索截图" value="SEARCH" />
          <el-option label="发布回执" value="PUBLISH_RECEIPT" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model="evidenceForm.keyword" maxlength="255" placeholder="搜索关键词" />
      </el-form-item>
      <el-form-item label="渠道">
        <el-select v-model="evidenceForm.channel" clearable style="width: 140px">
          <el-option label="抖音" value="DOUYIN" />
          <el-option label="小红书" value="XIAOHONGSHU" />
          <el-option label="视频号" value="VIDEO_ACCOUNT" />
        </el-select>
      </el-form-item>
      <el-form-item label="地区">
        <el-input v-model="evidenceForm.region" maxlength="64" />
      </el-form-item>
      <el-form-item label="截图">
        <input type="file" accept="image/*" @change="onEvidenceFile" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="evidenceForm.note" type="textarea" :rows="2" maxlength="500" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="evidenceVisible = false">关闭</el-button>
      <el-button v-if="canEditPlans" type="primary" :loading="evidenceSaving" @click="saveEvidence">保存凭证</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="exportVisible" title="导出交付记录" width="520px">
    <el-form label-width="82px">
      <el-form-item label="日期范围">
        <el-date-picker v-model="exportDates" type="daterange" value-format="YYYY-MM-DD"
                        start-placeholder="开始日期" end-placeholder="结束日期" />
      </el-form-item>
    </el-form>
    <p class="cell-sub">导出当前项目的图文和视频，最多 31 天、1000 条。日期按租户时区计算。</p>
    <template #footer>
      <el-button :disabled="exporting" @click="exportVisible = false">取消</el-button>
      <el-button type="primary" :loading="exporting" :disabled="!exportDates" @click="saveExport">下载 CSV</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.records-filters { flex-wrap: wrap; flex-shrink: 1; }
.records-toolbar { display: flex; justify-content: flex-end; padding: 8px 0 12px; }
.records-pagination { display: flex; gap: 12px; align-items: center; justify-content: flex-end; padding: 12px; }
</style>
