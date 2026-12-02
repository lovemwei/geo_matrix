<script setup lang="ts">
defineOptions({ name: 'PublishRecordsView' })

import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import {
  downloadMaterials, exportDelivery, listRecords, publishStatusLabels as statusLabels, recordBuckets,
  retryItem, skipItem, submitReceipt, type RecordBucket, type RecordView,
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
const canExport = computed(() => isAdmin.value || currentProject.value?.members.some(
  (member) => member.memberId === session.operator?.memberId && member.role === 'REVIEWER',
))

const statusTypes: Record<string, string> = {
  PENDING: 'info', MANUAL_REQUIRED: 'warning', RUNNING: 'warning',
  SUCCEEDED: 'success', FAILED: 'danger', SKIPPED: 'info', CANCELED: 'info',
  UNKNOWN: 'warning', BLOCKED: 'warning',
}
const channelLabels: Record<string, string> = {
  DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}

const loading = ref(false)
const records = ref<RecordView[]>([])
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
const receiptForm = reactive({ result: 'SUCCEEDED', receiptUrl: '', note: '', externalId: '' })
const downloading = ref('')
const savingReceipt = ref(false)
let recordsRequest: AbortController | undefined

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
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
  drawerVisible.value = false
  receiptVisible.value = false
  active.value = null
  receiptTarget.value = null
  exportVisible.value = false
  exportRequest?.abort()
})
watch([() => route.path, () => currentProject.value?.id, statusFilter, contentType, dateFilter, bucket], () => {
  recordsRequest?.abort()
  if (route.path !== '/publish-records') return
  records.value = []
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
      downloadFile(blob, `delivery-${from}-${to}.csv`)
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

async function download(record: RecordView) {
  if (downloading.value) return
  const id = record.detail.id
  downloading.value = id
  try {
    downloadFile(await downloadMaterials(id), `publish-${id}.zip`)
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

function canReceipt(record: RecordView): boolean {
  return record.detail.mode === 'MANUAL' && ['MANUAL_REQUIRED', 'RUNNING', 'FAILED'].includes(record.detail.status)
}

function receiptLink(value: string | null): string | undefined {
  return value && /^https?:\/\//i.test(value) ? value : undefined
}
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ pageTitle }}</h1>
      <p v-if="dateFilter" class="page-hint">日期按租户时区。成功按回执确认日期，其他状态按计划日期。</p>
      <p v-else class="page-hint">筛选「待人工处理」，下载稿件素材包并在平台发布后登记回执。</p>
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
      <el-button v-if="canExport" type="primary" @click="openExport">导出交付</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <el-table :data="records" v-loading="loading" stripe empty-text="还没有发布记录">
      <el-table-column label="计划 / 稿件" min-width="230">
        <template #default="{ row }">
          <div class="cell-title">{{ row.detail.draftTitle }}（v{{ row.detail.draftVersion }}）</div>
          <div class="cell-sub">
            {{ row.detail.planName }} · {{ row.detail.mode === 'MANUAL' ? '人工交付' : '模拟执行' }}
            <el-tag v-if="row.detail.purpose === 'TRIAL'" size="small" effect="plain">试发</el-tag>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="账号" width="170">
        <template #default="{ row }">
          <div>{{ row.detail.accountName }}</div>
          <div class="cell-sub">{{ channelLabels[row.detail.channel] ?? row.detail.channel }}</div>
        </template>
      </el-table-column>
      <el-table-column label="计划时点" width="150">
        <template #default="{ row }">{{ row.detail.scheduledLocal }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTypes[row.detail.status] ?? 'info'">
            {{ statusLabels[row.detail.status] ?? row.detail.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="尝试" width="70">
        <template #default="{ row }">{{ row.detail.attempts }}</template>
      </el-table-column>
      <el-table-column label="回执" min-width="160">
        <template #default="{ row }">
          <a v-if="receiptLink(row.detail.receiptUrl)" :href="receiptLink(row.detail.receiptUrl)"
             target="_blank" rel="noreferrer">查看凭证</a>
          <div v-if="row.detail.externalId" class="cell-sub">{{ row.detail.externalId }}</div>
          <span v-if="!receiptLink(row.detail.receiptUrl) && !row.detail.externalId" class="cell-sub">
            {{ row.detail.lastError || '—' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="265">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">尝试</el-button>
          <el-button v-if="row.detail.mode === 'MANUAL'" link type="primary" :loading="downloading === row.detail.id"
                     :disabled="Boolean(downloading) && downloading !== row.detail.id" @click="download(row)">下载素材包</el-button>
          <el-button v-if="canEditPlans && canReceipt(row)" link type="success" @click="openReceipt(row)">回执</el-button>
          <el-button v-if="canEditPlans && row.detail.status === 'FAILED'" link type="primary" @click="retry(row)">重试</el-button>
          <el-button v-if="canEditPlans && ['PENDING', 'MANUAL_REQUIRED', 'FAILED'].includes(row.detail.status)" link type="danger"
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
          <template #default="{ row }">{{ new Date(row.finishedAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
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
.records-pagination { display: flex; gap: 12px; align-items: center; justify-content: flex-end; padding: 12px; }
</style>
