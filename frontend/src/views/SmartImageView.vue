<script setup lang="ts">
defineOptions({ name: 'SmartImageView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { apiBaseUrl } from '../config'
import {
  createSmartImageTask, getSmartImageTask, listSmartImageTasks, retrySmartImageTask,
  type SmartImageTask,
} from '../api/smartImage'
import { canEditPlans, currentProject, session } from '../stores/session'

interface TemplateOption {
  id: string
  name: string
  width: number
  height: number
  status: string
}

interface KnowledgeOption {
  id: string
  name: string
  isDefault: boolean
}

interface MediaGroupOption {
  id: string
  name: string
}

const statusLabels: Record<string, string> = {
  PENDING: '排队中', RUNNING: '生成中', SUCCEEDED: '已完成', PARTIAL: '部分成功', FAILED: '失败',
}
const statusTypes: Record<string, 'info' | 'warning' | 'success' | 'danger'> = {
  PENDING: 'info', RUNNING: 'warning', SUCCEEDED: 'success', PARTIAL: 'warning', FAILED: 'danger',
}

const loading = ref(false)
const submitting = ref(false)
const retrying = ref(false)
const tasks = ref<SmartImageTask[]>([])
const selected = ref<SmartImageTask>()
const categories = ref<string[]>([])
const templates = ref<TemplateOption[]>([])
const bases = ref<KnowledgeOption[]>([])
const groups = ref<MediaGroupOption[]>([])
const thumbnails = reactive<Record<string, string>>({})

const form = reactive({
  titleCategory: '',
  templateId: '',
  knowledgeBaseId: '',
  articleLength: 200,
  count: 3,
  groupId: '',
})

const canSubmit = computed(() => Boolean(
  currentProject.value && canEditPlans.value && form.titleCategory && form.templateId,
))
const hasRunning = computed(() => tasks.value.some(
  (task) => task.status === 'PENDING' || task.status === 'RUNNING',
))

let pollTimer: number | undefined

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function formatTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
}

async function loadOptions() {
  if (!currentProject.value) {
    categories.value = []
    templates.value = []
    bases.value = []
    groups.value = []
    return
  }
  const projectId = currentProject.value.id
  const [categoryRows, templateRows, baseRows, groupRows] = await Promise.all([
    request<string[]>(`/text-resources/categories?projectId=${projectId}&kind=TITLE`, { token: session.token }),
    request<TemplateOption[]>(`/image-templates?projectId=${projectId}&status=ACTIVE`, { token: session.token }),
    request<KnowledgeOption[]>(`/projects/${projectId}/knowledge-bases`, { token: session.token }),
    request<MediaGroupOption[]>(`/media-groups?projectId=${projectId}`, { token: session.token }),
  ])
  categories.value = categoryRows
  templates.value = templateRows.filter((row) => row.status === 'ACTIVE')
  bases.value = baseRows
  groups.value = groupRows
  if (!form.titleCategory && categoryRows.length) form.titleCategory = categoryRows[0]
  if (!form.templateId && templates.value.length) form.templateId = templates.value[0].id
  if (!form.knowledgeBaseId) {
    form.knowledgeBaseId = (baseRows.find((row) => row.isDefault) ?? baseRows[0])?.id ?? ''
  }
}

async function loadThumbnails(task: SmartImageTask) {
  for (const output of task.outputs) {
    if (thumbnails[output.assetId]) continue
    try {
      const response = await fetch(`${apiBaseUrl}/media-assets/${output.assetId}/thumbnail`, {
        headers: { Authorization: `Bearer ${session.token}` },
      })
      if (!response.ok) continue
      const blob = await response.blob()
      thumbnails[output.assetId] = URL.createObjectURL(blob)
    } catch {
      // 单张缩略图失败不影响其它成品
    }
  }
}

async function selectById(taskId: string) {
  try {
    const detail = await getSmartImageTask(taskId)
    selected.value = detail
    await loadThumbnails(detail)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function loadTasks(silent = false) {
  if (!currentProject.value) {
    tasks.value = []
    selected.value = undefined
    return
  }
  if (!silent) loading.value = true
  try {
    tasks.value = await listSmartImageTasks(currentProject.value.id)
    const targetId = selected.value?.id ?? tasks.value[0]?.id
    if (targetId) {
      await selectById(targetId)
    } else {
      selected.value = undefined
    }
  } catch (error) {
    if (!silent) ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
    schedulePoll()
  }
}

function schedulePoll() {
  if (pollTimer) window.clearTimeout(pollTimer)
  if (!hasRunning.value) return
  pollTimer = window.setTimeout(() => { void loadTasks(true) }, 4000)
}

async function refresh() {
  if (!currentProject.value) return
  loading.value = true
  try {
    await loadOptions()
    await loadTasks(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!currentProject.value) return
  if (!form.titleCategory) {
    ElMessage.warning('请选择标题分类')
    return
  }
  if (!form.templateId) {
    ElMessage.warning('请选择图片模板')
    return
  }
  submitting.value = true
  try {
    const created = await createSmartImageTask({
      projectId: currentProject.value.id,
      titleCategory: form.titleCategory,
      templateId: form.templateId,
      knowledgeBaseId: form.knowledgeBaseId || undefined,
      articleLength: form.articleLength,
      count: form.count,
      groupId: form.groupId || undefined,
    })
    ElMessage.success(`已冻结 ${created.titles.length} 个标题，Worker 启动后开始出图`)
    selected.value = created
    await loadTasks(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}

async function retry(task: SmartImageTask) {
  retrying.value = true
  try {
    await retrySmartImageTask(task.id)
    ElMessage.success('已重新排队，只补缺失的短文与成品')
    await loadTasks(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    retrying.value = false
  }
}

async function preview(assetId: string) {
  try {
    const link = await request<{ url: string }>(`/media-assets/${assetId}/download?kind=ORIGINAL`, {
      token: session.token,
    })
    window.open(link.url, '_blank', 'noopener')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function selectRecord(task: SmartImageTask) {
  void selectById(task.id)
}

watch(() => currentProject.value?.id, () => {
  selected.value = undefined
  form.titleCategory = ''
  form.templateId = ''
  void refresh()
})

onMounted(refresh)
onBeforeUnmount(() => {
  if (pollTimer) window.clearTimeout(pollTimer)
  for (const url of Object.values(thumbnails)) URL.revokeObjectURL(url)
})
</script>

<template>
  <div class="page-title">
    <div>
      <h1>智能制图</h1>
      <p class="page-hint">
        按标题分类取标题，用知识库补一段 GEO 短文，再套版本化模板批量出图。提交时冻结标题与模板，
        短文按张预占算粒、出图不额外计费；补跑只补缺失项。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" :disabled="!currentProject" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="智能制图按客户项目隔离，请先在「客户项目」中切换项目。" />

  <div v-else class="smart-layout">
    <section class="data-panel smart-form-panel">
      <div class="panel-caption">生成设置</div>
      <el-form label-position="top" class="smart-form">
        <el-form-item label="标题分类" required>
          <el-select v-model="form.titleCategory" filterable placeholder="选择已归类的标题"
            no-data-text="还没有归类的标题，先在「标题」页归类">
            <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="图片模板" required>
          <el-select v-model="form.templateId" filterable placeholder="选择可用模板"
            no-data-text="还没有可用模板，先去「模板制图」建一个">
            <el-option v-for="item in templates" :key="item.id"
              :label="`${item.name}（${item.width}×${item.height}）`" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="知识库（决定品牌名与短文素材）">
          <el-select v-model="form.knowledgeBaseId" clearable placeholder="默认库">
            <el-option v-for="item in bases" :key="item.id"
              :label="item.isDefault ? `${item.name}（默认）` : item.name" :value="item.id" />
          </el-select>
        </el-form-item>
        <div class="smart-form-row">
          <el-form-item label="短文长度">
            <el-input-number v-model="form.articleLength" :min="100" :max="600" :step="50" />
          </el-form-item>
          <el-form-item label="最多取标题数">
            <el-input-number v-model="form.count" :min="1" :max="10" />
          </el-form-item>
        </div>
        <el-form-item label="输出分组（可选）">
          <el-select v-model="form.groupId" clearable placeholder="按任务号自动分组">
            <el-option v-for="item in groups" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </el-form-item>
        <div class="smart-submit">
          <div class="quote-box">
            <span class="cell-sub">计费口径</span>
            <strong>短文按张预占</strong>
            <span class="cell-sub">模板渲染不计算粒，缺失部分自动退回</span>
          </div>
          <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">
            开始制图
          </el-button>
        </div>
      </el-form>
    </section>

    <section class="data-panel smart-result-panel">
      <div class="panel-caption">
        <span>结果</span>
        <span v-if="hasRunning" class="cell-sub">生成中，每 4 秒自动刷新…</span>
      </div>
      <template v-if="selected">
        <div class="smart-result-head">
          <div>
            <div class="cell-title">分类「{{ selected.titleCategory }}」· {{ selected.titles.length }} 个标题</div>
            <div class="cell-sub">{{ formatTime(selected.createdAt) }} · 短文 {{ selected.articleLength }} 字</div>
          </div>
          <el-tag :type="statusTypes[selected.status] ?? 'info'" effect="light">
            {{ statusLabels[selected.status] ?? selected.status }}
          </el-tag>
        </div>
        <div class="smart-result-meta">
          <span>已出图 {{ selected.succeededCount }} / {{ selected.count }}</span>
          <span>预占 {{ selected.reservedGrain }}</span>
          <span>已结算 {{ selected.settledGrain }}</span>
          <el-button v-if="selected.status === 'FAILED' || selected.status === 'PARTIAL'"
            size="small" type="primary" :loading="retrying" @click="retry(selected)">补跑缺失</el-button>
        </div>
        <div v-if="selected.outputs.length" class="smart-grid">
          <figure v-for="output in selected.outputs" :key="output.assetId" class="smart-cell">
            <img v-if="thumbnails[output.assetId]" :src="thumbnails[output.assetId]"
              :alt="`第 ${output.outputNo} 张`" @click="preview(output.assetId)" />
            <div v-else class="smart-placeholder">生成中…</div>
            <figcaption>{{ output.originalName }}</figcaption>
          </figure>
        </div>
        <p v-else class="cell-sub">还没有成品，Worker 以 worker profile 启动后会开始生成。</p>
        <div v-if="selected.descriptions.length" class="smart-texts">
          <div class="panel-caption">本批 GEO 短文（已入描述资源，可按分类复用）</div>
          <div v-for="item in selected.descriptions" :key="item.id" class="smart-text">
            {{ item.content }}
          </div>
        </div>
      </template>
      <p v-else class="cell-sub">还没有提交记录。</p>
    </section>
  </div>

  <section v-if="currentProject" class="data-panel smart-history">
    <div class="panel-caption">提交记录（最近 20 条）</div>
    <el-table :data="tasks" v-loading="loading" size="small" empty-text="还没有提交记录" @row-click="selectRecord">
      <el-table-column label="时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="分类" width="140" prop="titleCategory" />
      <el-table-column label="标题数" width="90">
        <template #default="{ row }">{{ row.count }}</template>
      </el-table-column>
      <el-table-column label="进度" width="110">
        <template #default="{ row }">{{ row.succeededCount }} / {{ row.count }}</template>
      </el-table-column>
      <el-table-column label="算粒" width="150">
        <template #default="{ row }">
          <span class="cell-sub">{{ row.settledGrain }} / {{ row.estimatedGrain }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTypes[row.status] ?? 'info'">
            {{ statusLabels[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="120">
        <template #default="{ row }">
          <el-button v-if="row.status === 'FAILED' || row.status === 'PARTIAL'" link type="primary"
            :loading="retrying" @click.stop="retry(row)">补跑</el-button>
          <el-button link type="primary" @click.stop="selectRecord(row)">查看</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<style scoped>
.smart-layout {
  display: grid;
  grid-template-columns: minmax(360px, 500px) 1fr;
  gap: 14px;
  align-items: start;
}
.smart-form-panel { padding: 6px 18px 18px; }
.smart-form { margin-top: 8px; }
.smart-form-row { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.smart-submit {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-top: 8px;
  border-top: 1px solid #e4eae6;
}
.smart-result-panel { padding: 6px 18px 18px; min-height: 240px; }
.smart-result-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; }
.smart-result-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin: 10px 0 14px;
  font-size: 13px;
  color: #3f544a;
}
.smart-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(140px, 1fr)); gap: 12px; }
.smart-cell { margin: 0; display: grid; gap: 6px; }
.smart-cell img {
  width: 100%;
  aspect-ratio: 1 / 1;
  object-fit: cover;
  border-radius: 8px;
  border: 1px solid #dce3de;
  cursor: zoom-in;
  background: #f3f6f4;
}
.smart-cell figcaption { font-size: 12px; color: #5c6c65; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.smart-placeholder {
  display: grid;
  place-items: center;
  aspect-ratio: 1 / 1;
  border-radius: 8px;
  background: #f3f6f4;
  color: #8a9a92;
  font-size: 12px;
}
.smart-texts { margin-top: 14px; display: grid; gap: 8px; }
.smart-text {
  font-size: 13px;
  line-height: 1.7;
  color: #33443c;
  background: #f7faf8;
  border: 1px solid #e4eae6;
  border-radius: 8px;
  padding: 10px 12px;
  max-height: 120px;
  overflow: auto;
}
.smart-history { margin-top: 14px; padding: 6px 8px 4px; }
</style>
