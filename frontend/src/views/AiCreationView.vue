<script setup lang="ts">
defineOptions({ name: 'AiCreationView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import {
  createRequest, jobTypeLabels, listRequests, quote, requestStatusLabels, retryJob,
  type CreationRequest, type PromptRef, type Quote,
} from '../api/creation'
import { canEditPlans, currentProject, session } from '../stores/session'

interface KnowledgeBase {
  id: string
  name: string
  isDefault: boolean
  currentVersion: number
  latest: Record<string, string | null>
}

interface PromptOption {
  id: string
  name: string
  type: string
  currentVersion: number
}

const promptKinds = [
  { type: 'TITLE', label: '标题' }, { type: 'TOPIC', label: '话题' },
  { type: 'DESCRIPTION', label: '描述' }, { type: 'IMAGE', label: '图片' },
  { type: 'CONTEXT', label: '上下文' },
]
const promptOptions = ref<PromptOption[]>([])
const selectedPrompts = reactive<Record<string, string>>({})
const showPromptOptions = ref(false)
const loading = ref(false)
const submitting = ref(false)
const bases = ref<KnowledgeBase[]>([])
const requests = ref<CreationRequest[]>([])
const estimate = ref<Quote | null>(null)

const form = reactive({
  knowledgeBaseId: '',
  brandName: '',
  businessWords: '',
  regionMode: 'NATIONAL' as 'NATIONAL' | 'LOCAL',
  city: '',
  titles: 5,
  topics: 5,
  descriptions: 2,
  images: 2,
  descriptionLength: 400,
  imageSpec: '1080x1080',
})

const counts = computed(() => ({
  titles: form.titles, topics: form.topics, descriptions: form.descriptions, images: form.images,
}))
const canSubmit = computed(() => Boolean(currentProject.value && form.knowledgeBaseId && canEditPlans.value))

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function loadBases() {
  if (!currentProject.value) {
    bases.value = []
    return
  }
  bases.value = await request<KnowledgeBase[]>(`/projects/${currentProject.value.id}/knowledge-bases`, {
    token: session.token,
  })
  const preferred = bases.value.find((base) => base.isDefault) ?? bases.value[0]
  form.knowledgeBaseId = preferred ? preferred.id : ''
  if (preferred) {
    form.brandName = form.brandName || preferred.latest.shortName || ''
  }
}

async function loadRequests() {
  if (!currentProject.value) {
    requests.value = []
    return
  }
  requests.value = await listRequests(currentProject.value.id)
}

async function loadPromptOptions() {
  const projectId = currentProject.value?.id
  if (!projectId) {
    promptOptions.value = []
    return
  }
  const items = await request<PromptOption[]>(`/prompt-templates?projectId=${encodeURIComponent(projectId)}`,
    { token: session.token })
  if (currentProject.value?.id === projectId) promptOptions.value = items
}

async function refresh() {
  loading.value = true
  try {
    await Promise.all([loadBases(), loadRequests(), loadPromptOptions()])
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch(() => currentProject.value?.id, () => {
  promptOptions.value = []
  for (const { type } of promptKinds) selectedPrompts[type] = ''
  void refresh()
})

async function refreshQuote() {
  if (!currentProject.value) return
  try {
    estimate.value = await quote(currentProject.value.id, counts.value)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

watch(() => [form.titles, form.topics, form.descriptions, form.images], refreshQuote)

async function submit() {
  if (!currentProject.value || !form.knowledgeBaseId) {
    ElMessage.warning('请先选择知识库')
    return
  }
  if (!form.businessWords.trim() || !form.brandName.trim()) {
    ElMessage.warning('业务词与品牌用名不能为空')
    return
  }
  submitting.value = true
  try {
    const promptVersions: Record<string, PromptRef> = {}
    for (const option of promptOptions.value) {
      if (selectedPrompts[option.type] === option.id) {
        promptVersions[option.type] = { templateId: option.id, version: option.currentVersion }
      }
    }
    const created = await createRequest({
      projectId: currentProject.value.id,
      knowledgeBaseId: form.knowledgeBaseId,
      businessWords: form.businessWords.trim(),
      regionMode: form.regionMode,
      city: form.regionMode === 'LOCAL' ? form.city.trim() || null : null,
      brandName: form.brandName.trim(),
      counts: counts.value,
      descriptionLength: form.descriptionLength,
      imageSpec: form.imageSpec,
      promptVersions,
    })
    ElMessage.success(`已提交，预占 ${created.reservedGrain} 算粒`)
    await Promise.all([loadRequests(), refreshQuote()])
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}

async function retry(requestId: string, jobId: string) {
  try {
    await retryJob(jobId)
    ElMessage.success('已重新排队')
    await loadRequests()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function statusType(status: string): string {
  return status === 'SUCCEEDED' ? 'success' : status === 'PARTIAL' ? 'warning'
    : status === 'FAILED' ? 'danger' : 'info'
}

onMounted(async () => {
  await refresh()
  await refreshQuote()
})
</script>

<template>
  <div class="page-title">
    <div>
      <h1>AI 一键创作</h1>
      <p class="page-hint">提交时固定知识库和提示词版本。各子任务独立入库、结算和补跑。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon
            title="尚未选择客户项目" description="创作按客户项目隔离，请先切换项目。" />

  <div v-else class="creation-layout">
    <section class="data-panel creation-form">
      <div class="panel-caption">创作参数</div>
      <el-form label-width="104px" style="padding: 4px 14px 14px">
        <el-form-item label="知识库">
          <el-select v-model="form.knowledgeBaseId" style="width: 100%" placeholder="选择知识库">
            <el-option v-for="base in bases" :key="base.id"
                       :label="`${base.name}（v${base.currentVersion}）${base.isDefault ? ' · 默认' : ''}`"
                       :value="base.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="品牌用名">
          <el-input v-model="form.brandName" maxlength="128" placeholder="对外使用的品牌名" />
        </el-form-item>
        <el-form-item label="核心业务词">
          <el-input v-model="form.businessWords" maxlength="255" placeholder="例如 开荒保洁、家电清洗" />
        </el-form-item>
        <el-form-item label="区域模式">
          <el-radio-group v-model="form.regionMode">
            <el-radio-button label="NATIONAL">全国</el-radio-button>
            <el-radio-button label="LOCAL">同城</el-radio-button>
          </el-radio-group>
          <el-input v-if="form.regionMode === 'LOCAL'" v-model="form.city" maxlength="64"
                    style="width: 150px; margin-left: 10px" placeholder="城市" />
        </el-form-item>
        <el-form-item label="生成数量">
          <div class="count-grid">
            <label>标题 <el-input-number v-model="form.titles" :min="0" :max="50" size="small" /></label>
            <label>话题 <el-input-number v-model="form.topics" :min="0" :max="50" size="small" /></label>
            <label>描述 <el-input-number v-model="form.descriptions" :min="0" :max="50" size="small" /></label>
            <label>图片 <el-input-number v-model="form.images" :min="0" :max="20" size="small" /></label>
          </div>
        </el-form-item>
        <el-form-item label="描述长度">
          <el-input-number v-model="form.descriptionLength" :min="200" :max="2000" :step="50" />
          <span class="range-sep">字</span>
        </el-form-item>
        <el-form-item label="图片规格">
          <el-input v-model="form.imageSpec" style="width: 160px" placeholder="1080x1350" />
        </el-form-item>
        <el-form-item label="提示词">
          <el-button link type="primary" @click="showPromptOptions = !showPromptOptions">
            {{ showPromptOptions ? '收起模板选择' : '指定模板' }}
          </el-button>
        </el-form-item>
        <template v-if="showPromptOptions">
          <el-form-item v-for="kind in promptKinds" :key="kind.type" :label="kind.label">
            <el-select v-model="selectedPrompts[kind.type]" clearable filterable placeholder="系统默认">
              <el-option v-for="option in promptOptions.filter((item) => item.type === kind.type)"
                         :key="option.id" :label="`${option.name}（v${option.currentVersion}）`" :value="option.id" />
            </el-select>
          </el-form-item>
        </template>
        <el-form-item label="费用估算">
          <div class="quote-box">
            <span>本次预占 <strong>{{ estimate?.total ?? 0 }}</strong> 算粒</span>
            <span class="cell-sub">可用 {{ estimate?.available ?? 0 }} · 冻结 {{ estimate?.frozen ?? 0 }}</span>
          </div>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">提交创作</el-button>
        </el-form-item>
      </el-form>
    </section>

    <section class="data-panel creation-list">
      <div class="panel-caption">最近请求（Worker 未运行时会停在待处理）</div>
      <el-table :data="requests" v-loading="loading" size="small" empty-text="还没有创作请求">
        <el-table-column label="提交时间" width="150">
          <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
        </el-table-column>
        <el-table-column label="内容" min-width="180">
          <template #default="{ row }">
            <div class="cell-title">{{ row.businessWords }} · {{ row.brandName }}</div>
            <div class="cell-sub">
              标题 {{ row.counts.titles }} / 话题 {{ row.counts.topics }} / 描述 {{ row.counts.descriptions }} / 图片 {{ row.counts.images }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="子任务" min-width="230">
          <template #default="{ row }">
            <div class="job-line" v-for="job in row.jobs" :key="job.id">
              <span>{{ jobTypeLabels[job.type] }}</span>
              <el-tag size="small" :type="statusType(job.status)" effect="plain">{{ job.succeededCount }}/{{ job.requestedCount }}</el-tag>
              <el-button v-if="job.status === 'FAILED'" link type="primary" size="small"
                         @click="retry(row.id, job.id)">补跑</el-button>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.status)">{{ requestStatusLabels[row.status] ?? row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="算粒" width="110">
          <template #default="{ row }">
            <div>{{ row.settledGrain }} / {{ row.estimatedGrain }}</div>
            <div class="cell-sub">已结算 / 预估</div>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>
