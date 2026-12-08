<script setup lang="ts">
defineOptions({ name: 'PlansView' })
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError, request } from '../api/http'
import type { Plan, PlanSchedule, PlanVersion } from '../api/types'
import type { ConfirmResponse, PreviewCandidate, PreviewResponse } from '../api/publishing'
import { confirmPreview as confirmPreviewApi, createPreview } from '../api/publishing'
import { listExecutors, startTerminalPlan, type ExecutorDevice } from '../api/executors'
import { canEditPlans, currentProject, session } from '../stores/session'

const route = useRoute()
const entryContentType = computed<'IMAGE_POST' | 'VIDEO'>(() => (route.query.contentType === 'VIDEO' ? 'VIDEO' : 'IMAGE_POST'))
const entryMode = computed<'publish' | 'schedule'>(() => (route.query.mode === 'schedule' ? 'schedule' : 'publish'))
const entryLabel = computed(() => `${entryContentType.value === 'VIDEO' ? '视频' : '图文'}${entryMode.value === 'schedule' ? '排期' : '发布'}`)

const loading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const versionsVisible = ref(false)
const versions = ref<PlanVersion[]>([])
const previewVisible = ref(false)
const previewing = ref(false)
const confirming = ref(false)
const preview = ref<PreviewResponse | null>(null)
const previewPlan = ref<Plan | null>(null)
const acceptedSkipped = ref(false)
const candidatePage = ref(1)
const pageSize = 20
const candidateVisible = ref(false)
const selectedCandidate = ref<PreviewCandidate | null>(null)
const previewImages = ref<{ id: string; url: string | null }[]>([])
const loadingImages = ref(false)
const changingPlan = ref('')
const startVisible = ref(false)
const startTarget = ref<Plan | null>(null)
const startDeviceId = ref('')
const startDevices = ref<ExecutorDevice[]>([])
const starting = ref(false)
const editing = ref<Plan | null>(null)
const plans = ref<Plan[]>([])

interface NamedOption { id: string; name: string }
const accountOptions = ref<{ id: string; displayName: string }[]>([])
const accountGroupOptions = ref<NamedOption[]>([])
const mediaGroupOptions = ref<NamedOption[]>([])
const textGroupOptions = ref<(NamedOption & { kind: string })[]>([])
const draftOptions = ref<{ id: string; title: string }[]>([])
const loadingSources = ref(false)
const canReview = computed(() => session.operator?.tenantRole === 'ADMIN' ||
  currentProject.value?.members.some((member) => member.memberId === session.operator?.memberId &&
    member.role === 'REVIEWER'))
const candidateRows = computed(() => preview.value?.candidates.slice(
  (candidatePage.value - 1) * pageSize, candidatePage.value * pageSize) ?? [])

const resourceFields = [
  { key: 'mediaGroupId', label: '图片分组', kind: 'IMAGE' },
  { key: 'titleGroupId', label: '标题分组', kind: 'TITLE' },
  { key: 'topicGroupId', label: '话题分组', kind: 'TOPIC' },
  { key: 'descriptionGroupId', label: '描述分组', kind: 'DESCRIPTION' },
] as const

const form = reactive({
  name: '',
  purpose: 'PRODUCTION' as Plan['purpose'],
  contentType: 'IMAGE_POST' as Plan['contentType'],
  mode: 'MANUAL' as Plan['mode'],
  timezone: 'Asia/Shanghai',
  scheduleKind: 'RECURRING' as PlanSchedule['kind'],
  scheduledAt: '',
  startDate: '',
  endDate: '',
  timeMode: 'DAILY_TIMES' as 'DAILY_TIMES' | 'INTERVAL',
  dailyTimesText: '09:00,16:00',
  intervalMinutes: 60,
  intervalStartTime: '09:00',
  intervalEndTime: '21:00',
  minIntervalMinutes: null as number | null,
  accountGroupId: '',
  accountIds: [] as string[],
  contentSource: 'APPROVED' as 'APPROVED' | 'GROUPS',
  contentIds: [] as string[],
  mediaGroupId: '',
  titleGroupId: '',
  topicGroupId: '',
  descriptionGroupId: '',
  imagesPerPost: 4,
  mediaReuse: 'NO_REUSE_IN_PLAN' as 'NO_REUSE_IN_PLAN' | 'REUSE_WITHIN_ACCOUNT' | 'REUSE_ALLOWED',
})

const useGroups = computed(() => form.contentType === 'IMAGE_POST' && form.contentSource === 'GROUPS')
const dialogTitle = computed(() => (editing.value ? `编辑计划草稿（版本 ${editing.value.revision}）` : '新建计划草稿'))
const modeLabels: Record<Plan['mode'], string> = {
  SERVER_ON_DUE: '服务端到点（本地模拟）',
  PLATFORM_NATIVE: '平台原生定时',
  TERMINAL: '终端执行',
  MANUAL: '人工交付',
}
const purposeLabels: Record<Plan['purpose'], string> = { TRIAL: '试发', PRODUCTION: '正式' }
const statusLabels: Record<string, string> = {
  DRAFT: '草稿',
  SCHEDULED: '待执行',
  READY: '待启动',
  ACTIVE: '进行中',
  PAUSED: '已暂停',
  STOPPED: '已停止',
  COMPLETED: '已完成',
}

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.hint ? `${error.message}（${error.hint}）` : error.message
  }
  return '请求失败，请稍后重试'
}

async function refresh() {
  const projectId = currentProject.value?.id
  if (!projectId) {
    plans.value = []
    loading.value = false
    return
  }
  loading.value = true
  try {
    const result = await request<Plan[]>(`/publish-plans?projectId=${projectId}`, {
      token: session.token,
    })
    if (currentProject.value?.id === projectId) plans.value = result
  } catch (error) {
    if (currentProject.value?.id === projectId) ElMessage.error(errorMessage(error))
  } finally {
    if (currentProject.value?.id === projectId) loading.value = false
  }
}

watch(() => currentProject.value?.id, () => {
  plans.value = []
  dialogVisible.value = false
  previewVisible.value = false
  candidateVisible.value = false
  void refresh()
})

async function loadSources() {
  const projectId = currentProject.value?.id
  if (!projectId) return
  loadingSources.value = true
  accountOptions.value = []
  accountGroupOptions.value = []
  draftOptions.value = []
  mediaGroupOptions.value = []
  textGroupOptions.value = []
  const query = `projectId=${encodeURIComponent(projectId)}`
  const options = { token: session.token }
  try {
    const [accounts, groups, drafts, mediaGroups, textGroups] = await Promise.all([
      request<typeof accountOptions.value>(`/channel-accounts?${query}&status=ACTIVE`, options),
      request<NamedOption[]>(`/account-groups?${query}`, options),
      request<typeof draftOptions.value>(`/content-drafts?${query}&status=APPROVED`, options),
      request<NamedOption[]>(`/media-groups?${query}`, options),
      request<typeof textGroupOptions.value>(`/resource-groups?${query}`, options),
    ])
    if (currentProject.value?.id !== projectId) return
    accountOptions.value = accounts
    accountGroupOptions.value = groups
    draftOptions.value = drafts
    mediaGroupOptions.value = mediaGroups
    textGroupOptions.value = textGroups
  } catch (error) {
    if (currentProject.value?.id === projectId) ElMessage.error(errorMessage(error))
  } finally {
    if (currentProject.value?.id === projectId) loadingSources.value = false
  }
}

function groupsFor(kind: string): NamedOption[] {
  return kind === 'IMAGE' ? mediaGroupOptions.value : textGroupOptions.value.filter((group) => group.kind === kind)
}

function resetForm() {
  editing.value = null
  form.name = ''
  form.purpose = 'PRODUCTION'
  // 菜单入口（图文/视频 × 发布/排期）决定新建草稿的默认内容类型与排期方式
  form.contentType = entryContentType.value
  form.mode = 'MANUAL'
  form.timezone = 'Asia/Shanghai'
  form.scheduleKind = entryMode.value === 'schedule' ? 'RECURRING' : 'SINGLE'
  form.scheduledAt = ''
  form.startDate = ''
  form.endDate = ''
  form.timeMode = 'DAILY_TIMES'
  form.dailyTimesText = '09:00,16:00'
  form.intervalMinutes = 60
  form.intervalStartTime = '09:00'
  form.intervalEndTime = '21:00'
  form.minIntervalMinutes = null
  form.accountGroupId = ''
  form.accountIds = []
  form.contentIds = []
  form.contentSource = 'APPROVED'
  for (const field of resourceFields) form[field.key] = ''
  form.imagesPerPost = 4
  form.mediaReuse = 'NO_REUSE_IN_PLAN'
}

function openCreate() {
  resetForm()
  dialogVisible.value = true
  void loadSources()
}

function openEdit(plan: Plan) {
  editing.value = plan
  form.name = plan.name
  form.purpose = plan.purpose
  form.contentType = plan.contentType
  form.mode = plan.mode
  form.timezone = plan.timezone
  form.scheduleKind = plan.schedule.kind
  form.scheduledAt = plan.schedule.scheduledAt ?? ''
  form.startDate = plan.schedule.startDate ?? ''
  form.endDate = plan.schedule.endDate ?? ''
  form.timeMode = plan.schedule.intervalMinutes ? 'INTERVAL' : 'DAILY_TIMES'
  form.dailyTimesText = (plan.schedule.dailyTimes ?? []).join(',')
  form.intervalMinutes = plan.schedule.intervalMinutes ?? 60
  form.intervalStartTime = plan.schedule.intervalStartTime ?? '09:00'
  form.intervalEndTime = plan.schedule.intervalEndTime ?? '21:00'
  form.minIntervalMinutes = plan.schedule.minIntervalMinutes ?? null
  form.accountGroupId = plan.selection.accountGroupId ?? ''
  form.accountIds = [...(plan.selection.accountIds ?? [])]
  form.contentIds = [...(plan.selection.contentIds ?? [])]
  form.contentSource = resourceFields.some((field) => plan.selection[field.key]) ? 'GROUPS' : 'APPROVED'
  for (const field of resourceFields) form[field.key] = plan.selection[field.key] ?? ''
  form.imagesPerPost = plan.selection.imagesPerPost ?? 4
  form.mediaReuse = plan.selection.mediaReuse ?? 'NO_REUSE_IN_PLAN'
  dialogVisible.value = true
  void loadSources()
}

function buildSchedule(): PlanSchedule {
  // 三种排期方式都带每账号最小间隔；留空（null）时服务端不限制
  const minIntervalMinutes = form.minIntervalMinutes ?? null
  if (form.scheduleKind === 'IMMEDIATE') {
    return { kind: 'IMMEDIATE', minIntervalMinutes }
  }
  if (form.scheduleKind === 'SINGLE') {
    return { kind: 'SINGLE', scheduledAt: form.scheduledAt, minIntervalMinutes }
  }
  const base = { kind: 'RECURRING' as const, startDate: form.startDate, endDate: form.endDate, minIntervalMinutes }
  if (form.timeMode === 'DAILY_TIMES') {
    const dailyTimes = form.dailyTimesText
      .split(/[,，\s]+/u)
      .map((item) => item.trim())
      .filter(Boolean)
    return { ...base, dailyTimes }
  }
  return {
    ...base,
    intervalMinutes: form.intervalMinutes,
    intervalStartTime: form.intervalStartTime,
    intervalEndTime: form.intervalEndTime,
  }
}

function payload() {
  return {
    name: form.name.trim(),
    purpose: form.purpose,
    contentType: form.contentType,
    mode: form.mode,
    timezone: form.timezone.trim(),
    schedule: buildSchedule(),
    selection: {
      accountGroupId: form.accountGroupId || null,
      accountIds: form.accountIds,
      contentIds: useGroups.value ? [] : form.contentIds,
      mediaGroupId: useGroups.value ? form.mediaGroupId : null,
      titleGroupId: useGroups.value ? form.titleGroupId : null,
      topicGroupId: useGroups.value ? form.topicGroupId : null,
      descriptionGroupId: useGroups.value ? form.descriptionGroupId : null,
      imagesPerPost: form.contentType === 'IMAGE_POST' ? form.imagesPerPost : null,
      mediaReuse: form.mediaReuse,
    },
  }
}

async function save() {
  if (!currentProject.value) {
    ElMessage.warning('请先选择客户项目')
    return
  }
  if (!form.name.trim()) {
    ElMessage.warning('任务名不能为空')
    return
  }
  if (useGroups.value && resourceFields.some((field) => !form[field.key])) {
    ElMessage.warning('请选齐图片、标题、话题和描述分组')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await request<Plan>(`/publish-plans/${editing.value.id}`, {
        method: 'PATCH',
        token: session.token,
        body: { planRevision: editing.value.revision, ...payload() },
      })
      ElMessage.success('计划已保存为新版本')
    } else {
      await request<Plan>('/publish-plans', {
        method: 'POST',
        token: session.token,
        idempotencyKey: `plan-${crypto.randomUUID()}`,
        body: { projectId: currentProject.value.id, ...payload() },
      })
      ElMessage.success('计划草稿已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    if (error instanceof ApiError && error.code === 'PLAN_REVISION_STALE') {
      ElMessage.warning(`${error.message}，已刷新列表`)
      await refresh()
    } else {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    saving.value = false
  }
}

async function openPreview(plan: Plan) {
  previewing.value = true
  try {
    const result = await createPreview(plan.id, plan.revision)
    if (currentProject.value?.id !== plan.projectId) return
    previewPlan.value = plan
    acceptedSkipped.value = false
    candidatePage.value = 1
    preview.value = result
    previewVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    previewing.value = false
  }
}

async function confirmPreview() {
  if (!preview.value) return
  if (preview.value.grouped && !canReview.value) return
  const skipped = preview.value.candidates.filter((candidate) => candidate.conflicts.length).map((candidate) => candidate.index)
  if (skipped.length && !acceptedSkipped.value) return
  confirming.value = true
  try {
    const result: ConfirmResponse = await confirmPreviewApi(preview.value.id, preview.value.planRevision, skipped)
    ElMessage.success(`已确认 ${result.createdItems} 条发布项${result.skippedItems ? `，跳过 ${result.skippedItems} 条冲突` : ''}`)
    previewVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    confirming.value = false
  }
}

async function showCandidate(candidate: PreviewCandidate) {
  const previewId = preview.value?.id
  if (!previewId || !candidate.draftSnapshot) return
  selectedCandidate.value = candidate
  previewImages.value = []
  candidateVisible.value = true
  if (previewPlan.value?.contentType !== 'IMAGE_POST') return
  loadingImages.value = true
  const images = await Promise.all(candidate.draftSnapshot.mediaIds.map(async (id) => {
    try {
      const link = await request<{ url: string }>(`/media-assets/${id}/download?kind=THUMBNAIL`, { token: session.token })
      return { id, url: link.url }
    } catch (error) {
      if (error instanceof ApiError && error.status === 404) {
        try {
          const link = await request<{ url: string }>(`/media-assets/${id}/download`, { token: session.token })
          return { id, url: link.url }
        } catch {
          return { id, url: null }
        }
      }
      return { id, url: null }
    }
  }))
  if (preview.value?.id === previewId && selectedCandidate.value?.index === candidate.index) {
    previewImages.value = images
    loadingImages.value = false
  }
}

function conflictText(candidate: { conflicts: string[]; messages: string[] }): string {
  return candidate.messages.join('；') || ''
}

async function openVersions(plan: Plan) {
  try {
    versions.value = await request<PlanVersion[]>(`/publish-plans/${plan.id}/versions`, { token: session.token })
    versionsVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function changePlan(plan: Plan, action: 'pause' | 'resume' | 'stop') {
  if (changingPlan.value) return
  if (action === 'stop') {
    const confirmed = await ElMessageBox.confirm('停止计划会取消尚未开始的发布项，并保留已到期的人工回执入口。',
      '停止排期', { type: 'warning', confirmButtonText: '停止', cancelButtonText: '返回' })
      .then(() => true, () => false)
    if (!confirmed) return
  }
  if (currentProject.value?.id !== plan.projectId) return
  changingPlan.value = plan.id
  try {
    const result = await request<{ status: string; canceledItems: number }>(`/publish-plans/${plan.id}/${action}`, {
      method: 'POST', token: session.token,
    })
    ElMessage.success(action === 'stop' ? `已停止，取消 ${result.canceledItems} 条` :
      (statusLabels[result.status] ?? result.status))
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    changingPlan.value = ''
  }
}

async function openStart(plan: Plan) {
  if (currentProject.value?.id !== plan.projectId) return
  startTarget.value = plan
  startDeviceId.value = ''
  startDevices.value = []
  startVisible.value = true
  try {
    const rows = await listExecutors(plan.projectId)
    startDevices.value = rows.filter((device) => device.status === 'ACTIVE')
    const online = startDevices.value.filter((device) => device.online)
    if (online.length === 1) startDeviceId.value = online[0].id
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function submitStart() {
  if (!startTarget.value) return
  if (!startDeviceId.value) {
    ElMessage.warning('请选择一台在线终端')
    return
  }
  starting.value = true
  try {
    const result = await startTerminalPlan(startTarget.value.id, startDeviceId.value)
    ElMessage.success(`终端计划${statusLabels[result.status] ?? result.status}`)
    startVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    starting.value = false
  }
}

function scheduleSummary(schedule: PlanSchedule): string {
  const spacing = schedule.minIntervalMinutes ? ` · 每账号间隔 ≥ ${schedule.minIntervalMinutes} 分钟` : ''
  if (schedule.kind === 'IMMEDIATE') return `立即${spacing}`
  if (schedule.kind === 'SINGLE') return `单次 ${schedule.scheduledAt ?? ''}${spacing}`
  const window = schedule.dailyTimes?.length
    ? schedule.dailyTimes.join(' / ')
    : `${schedule.intervalStartTime}–${schedule.intervalEndTime} 每 ${schedule.intervalMinutes} 分钟`
  return `${schedule.startDate} 至 ${schedule.endDate}：${window}${spacing}`
}

/** 预览冲突码的中文名；汇总标签与明细都用它，未知码原样显示。 */
const conflictLabels: Record<string, string> = {
  INTERVAL_TOO_SHORT: '间隔过短',
  SLOT_TAKEN: '时点已占用',
  QUOTA_INSUFFICIENT: '额度不足',
  ACCOUNT_UNAVAILABLE: '账号不可用',
  PUBLISH_DISABLED: '发布已关闭',
  PAST_TIME: '时点已过',
  INVALID_LOCAL_TIME: '本地时点无效',
  NO_DRAFT: '缺少稿件',
  MEDIA_UNAVAILABLE: '素材不可用',
  TEXT_INSUFFICIENT: '文案不足',
  ASSET_INSUFFICIENT: '图片不足',
}
function conflictLabel(code: string): string {
  return conflictLabels[code] ?? code
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>发布计划</h1>
      <p class="page-hint">
        {{ entryLabel }} · 保存草稿后预览时点、稿件与冲突，再确认排期。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">新建计划草稿</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon
            title="尚未选择客户项目" description="请先在「客户项目」中创建或切换到某个项目。" />

  <section v-else class="data-panel">
    <div class="panel-caption">
      项目：{{ currentProject.displayName || currentProject.name }}
    </div>
    <el-table :data="plans" v-loading="loading" stripe empty-text="该项目还没有计划">
      <el-table-column label="任务名" min-width="200">
        <template #default="{ row }">
          <div class="cell-title">{{ row.name }}</div>
          <div class="cell-sub">{{ row.purpose === 'TRIAL' ? purposeLabels.TRIAL : purposeLabels.PRODUCTION }} ·
            {{ modeLabels[row.mode as Plan['mode']] }} · {{ row.timezone }}</div>
        </template>
      </el-table-column>
      <el-table-column label="排期" min-width="240">
        <template #default="{ row }">
          <span class="cell-sub">{{ scheduleSummary(row.schedule) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ statusLabels[row.status] ?? row.status }}</el-tag>
          <div class="cell-sub">版本 {{ row.revision }}</div>
          <div v-if="row.mode === 'TERMINAL' && row.status === 'READY'" class="cell-sub">等待终端启动</div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="230">
        <template #default="{ row }">
          <el-button link type="primary" @click="openVersions(row)">版本</el-button>
          <el-button v-if="canEditPlans && row.status === 'DRAFT'" link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button v-if="(canEditPlans || canReview) && row.status === 'DRAFT'" link type="success"
                     :loading="previewing" @click="openPreview(row)">预览</el-button>
          <el-button v-if="canEditPlans && row.mode === 'TERMINAL' && row.status === 'READY'" link type="success"
                     :disabled="!!changingPlan" @click="openStart(row)">启动</el-button>
          <el-button v-if="canReview && ['SCHEDULED', 'ACTIVE'].includes(row.status)" link
                     :disabled="!!changingPlan" @click="changePlan(row, 'pause')">暂停</el-button>
          <el-button v-if="canReview && row.status === 'PAUSED'" link type="primary"
                     :disabled="!!changingPlan" @click="changePlan(row, 'resume')">恢复</el-button>
          <el-button v-if="canReview && ['READY', 'SCHEDULED', 'ACTIVE', 'PAUSED'].includes(row.status)"
                     link type="danger" :disabled="!!changingPlan" @click="changePlan(row, 'stop')">停止</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="dialogTitle" width="680px">
    <el-form label-width="108px">
      <el-form-item label="任务名" required>
        <el-input v-model="form.name" maxlength="128" placeholder="例如 客户甲-家政-第1批" />
      </el-form-item>
      <el-form-item label="计划用途">
        <el-radio-group v-model="form.purpose">
          <el-radio-button label="PRODUCTION">正式批次</el-radio-button>
          <el-radio-button label="TRIAL">试发</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="内容类型">
        <el-radio-group v-model="form.contentType">
          <el-radio-button label="IMAGE_POST">图文</el-radio-button>
          <el-radio-button label="VIDEO">视频</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="执行方式">
        <el-select v-model="form.mode" style="width: 220px">
          <el-option label="人工交付" value="MANUAL" />
          <el-option :label="modeLabels.SERVER_ON_DUE" value="SERVER_ON_DUE" />
          <el-option :label="modeLabels.PLATFORM_NATIVE" value="PLATFORM_NATIVE" />
          <el-option :label="modeLabels.TERMINAL" value="TERMINAL" />
        </el-select>
      </el-form-item>
      <el-form-item label="计划时区">
        <el-input v-model="form.timezone" style="width: 220px" placeholder="Asia/Shanghai" />
      </el-form-item>
      <el-form-item label="排期方式">
        <el-radio-group v-model="form.scheduleKind">
          <el-radio-button label="IMMEDIATE">立即</el-radio-button>
          <el-radio-button label="SINGLE">单次定时</el-radio-button>
          <el-radio-button label="RECURRING">周期</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.scheduleKind === 'SINGLE'" label="执行时间">
        <el-date-picker v-model="form.scheduledAt" type="datetime" value-format="YYYY-MM-DDTHH:mm"
                        placeholder="按计划时区的本地时间" style="width: 260px" />
      </el-form-item>
      <template v-if="form.scheduleKind === 'RECURRING'">
        <el-form-item label="起止日期">
          <el-date-picker v-model="form.startDate" type="date" value-format="YYYY-MM-DD" placeholder="开始"
                          style="width: 150px" />
          <span class="range-sep">至</span>
          <el-date-picker v-model="form.endDate" type="date" value-format="YYYY-MM-DD" placeholder="结束"
                          style="width: 150px" />
        </el-form-item>
        <el-form-item label="时点方式">
          <el-radio-group v-model="form.timeMode">
            <el-radio-button label="DAILY_TIMES">每日时点</el-radio-button>
            <el-radio-button label="INTERVAL">起止加间隔</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.timeMode === 'DAILY_TIMES'" label="每日时点">
          <el-input v-model="form.dailyTimesText" placeholder="09:00,16:00" />
        </el-form-item>
        <el-form-item v-else label="间隔">
          <el-input-number v-model="form.intervalMinutes" :min="15" :max="1440" :step="15" />
          <span class="range-sep">分钟，窗口</span>
          <el-input v-model="form.intervalStartTime" style="width: 92px" placeholder="09:00" />
          <span class="range-sep">至</span>
          <el-input v-model="form.intervalEndTime" style="width: 92px" placeholder="21:00" />
        </el-form-item>
      </template>
      <el-form-item label="账号最小间隔">
        <el-input-number v-model="form.minIntervalMinutes" :min="1" :max="1440" :step="5" :precision="0"
                         placeholder="不限制" />
        <span class="range-sep">分钟，留空不限制</span>
        <div class="cell-sub">
          同一账号相邻两条发布项的最小间距；会同时对照本项目里其他计划的现存发布项。与上方"间隔"（生成时点的间隔）不同。
        </div>
      </el-form-item>
      <el-form-item label="账号分组">
        <el-select v-model="form.accountGroupId" clearable filterable :loading="loadingSources" placeholder="可选">
          <el-option v-for="group in accountGroupOptions" :key="group.id" :label="group.name" :value="group.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="指定账号">
        <el-select v-model="form.accountIds" multiple clearable filterable :loading="loadingSources"
                   placeholder="两处均留空时使用所有可用账号">
          <el-option v-for="account in accountOptions" :key="account.id" :label="account.displayName" :value="account.id" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="form.contentType === 'IMAGE_POST'" label="内容来源">
        <el-radio-group v-model="form.contentSource">
          <el-radio-button label="APPROVED">已审稿件</el-radio-button>
          <el-radio-button label="GROUPS">资源组稿</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="!useGroups" label="已审稿件">
        <el-select v-model="form.contentIds" multiple clearable filterable :loading="loadingSources"
                   placeholder="留空时使用项目的已审稿件">
          <el-option v-for="draft in draftOptions" :key="draft.id" :label="draft.title" :value="draft.id" />
        </el-select>
      </el-form-item>
      <template v-if="useGroups">
        <el-form-item v-for="field in resourceFields" :key="field.key" :label="field.label" required>
          <el-select v-model="form[field.key]" filterable :loading="loadingSources" :placeholder="'选择' + field.label">
            <el-option v-for="group in groupsFor(field.kind)" :key="group.id" :label="group.name" :value="group.id" />
          </el-select>
        </el-form-item>
      </template>
      <el-form-item v-if="useGroups" label="每条配图">
        <el-input-number v-model="form.imagesPerPost" :min="1" :max="18" />
        <span class="range-sep">张</span>
      </el-form-item>
      <el-form-item v-if="useGroups" label="图片复用">
        <el-select v-model="form.mediaReuse" style="width: 240px">
          <el-option label="计划内不复用" value="NO_REUSE_IN_PLAN" />
          <el-option label="同账号内复用" value="REUSE_WITHIN_ACCOUNT" />
          <el-option label="允许复用" value="REUSE_ALLOWED" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存草稿</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="versionsVisible" title="版本历史" width="620px">
    <el-table :data="versions" empty-text="暂无版本">
      <el-table-column prop="revision" label="版本" width="80" />
      <el-table-column label="任务名" min-width="200">
        <template #default="{ row }">{{ row.snapshot.name }}</template>
      </el-table-column>
      <el-table-column label="保存时间" min-width="180">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>

  <el-dialog v-model="previewVisible" title="预览与确认" width="860px" top="5vh">
    <div v-if="preview" class="preview-panel">
      <div class="preview-summary">
        <span>计划：<strong>{{ previewPlan?.name }}</strong></span>
        <span>时区 {{ preview.timezone }}</span>
        <span>候选 {{ preview.candidateCount }} 条</span>
        <span :class="preview.conflictCount ? 'preview-warn' : ''">
          冲突 {{ preview.conflictCount }} 条
        </span>
        <span v-if="preview.imageCapacity">
          需图 {{ preview.imageCapacity.required }} 张 · 可用 {{ preview.imageCapacity.available }} 张
          · 未分配 {{ preview.imageCapacity.remaining }} 张
        </span>
      </div>
      <div v-if="Object.keys(preview.conflictSummary).length" class="preview-chips">
        <el-tag v-for="(count, code) in preview.conflictSummary" :key="code" type="warning" effect="plain">
          {{ conflictLabel(String(code)) }} × {{ count }}
        </el-tag>
      </div>
      <el-table :data="candidateRows" size="small" max-height="420" empty-text="没有候选">
        <el-table-column label="计划时点" width="150">
          <template #default="{ row }">{{ row.scheduledLocal }}</template>
        </el-table-column>
        <el-table-column label="账号" width="150">
          <template #default="{ row }">{{ row.accountName }}</template>
        </el-table-column>
        <el-table-column label="稿件" min-width="180">
          <template #default="{ row }">
            <el-button v-if="row.draftSnapshot" link type="primary" @click="showCandidate(row)">
              {{ row.draftTitle }}{{ row.draftVersion ? `（v${row.draftVersion}）` : '' }}
            </el-button>
            <span v-else-if="row.draftTitle">{{ row.draftTitle }}</span>
            <span v-else class="cell-sub">无可用稿件</span>
          </template>
        </el-table-column>
        <el-table-column label="冲突" min-width="200">
          <template #default="{ row }">
            <span v-if="!row.conflicts.length" class="preview-ok">可发布</span>
            <span v-else class="preview-warn">{{ conflictText(row) }}</span>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="preview.candidateCount > pageSize" v-model:current-page="candidatePage"
                     layout="prev, pager, next" :total="preview.candidateCount" :page-size="pageSize" />
      <div v-if="preview.grouped && !canReview" class="cell-sub">请由项目审核人员或租户管理员审阅并确认排期。</div>
      <el-checkbox v-if="preview.conflictCount && preview.candidateCount > preview.conflictCount"
                   v-model="acceptedSkipped">明确跳过以上 {{ preview.conflictCount }} 个冲突候选</el-checkbox>
    </div>
    <template #footer>
      <el-button @click="previewVisible = false">关闭</el-button>
      <el-button type="primary" :loading="confirming"
                 :disabled="!preview || preview.candidateCount === preview.conflictCount ||
                   (preview.grouped && !canReview) || (preview.conflictCount > 0 && !acceptedSkipped)"
                 @click="confirmPreview">确认排期</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="startVisible" title="启动终端计划" width="560px">
    <el-form label-width="96px">
      <el-form-item label="执行终端" required>
        <el-select v-model="startDeviceId" style="width: 100%" placeholder="选择一台在线终端">
          <el-option v-for="device in startDevices" :key="device.id"
                     :label="`${device.name}（${device.online ? '在线' : '离线'} · ${device.version || '未上报版本'}）`"
                     :value="device.id" :disabled="!device.online" />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert type="info" :closable="false" show-icon
              title="启动会记录操作者、设备与时间；设备须在线且已授权计划内全部账号。重复启动不会新增发布项。" />
    <template #footer>
      <el-button @click="startVisible = false">取消</el-button>
      <el-button type="primary" :loading="starting" @click="submitStart">启动</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="candidateVisible" title="候选稿件" width="620px">
    <article v-if="selectedCandidate?.draftSnapshot" class="candidate-copy">
      <h3>{{ selectedCandidate.draftSnapshot.title }}</h3>
      <p class="cell-sub" v-if="selectedCandidate.draftSnapshot.topics.length">
        {{ selectedCandidate.draftSnapshot.topics.map((topic) => '#' + topic.replace(/^#/, '')).join('　') }}
      </p>
      <p>{{ selectedCandidate.draftSnapshot.description }}</p>
      <p v-if="selectedCandidate.draftSnapshot.promotionArea" class="cell-sub">
        推广区域 {{ selectedCandidate.draftSnapshot.promotionArea }}
      </p>
      <div class="candidate-images" v-loading="loadingImages">
        <template v-for="(image, index) in previewImages" :key="image.id">
          <img v-if="image.url" :src="image.url" :alt="`配图 ${index + 1}`" />
          <span v-else class="cell-sub">配图 {{ index + 1 }} 暂不可预览</span>
        </template>
      </div>
    </article>
  </el-dialog>
</template>
