<script setup lang="ts">
defineOptions({ name: 'AiImageView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { apiBaseUrl } from '../config'
import {
  createGeneration, getGeneration, listGenerations, quoteImages, retryGeneration,
  type GenerationMode, type ImageGeneration,
} from '../api/imageGeneration'
import { canEditPlans, currentProject, session } from '../stores/session'

interface MediaGroup {
  id: string
  projectId: string
  name: string
}

interface ImageAsset {
  id: string
  originalName: string
  contentType: string
  status: string
}

const specs = ['1080x1080', '1080x1350', '1080x1440', '1920x1080', '800x800', '512x512']
const statusLabels: Record<string, string> = {
  PENDING: '排队中', RUNNING: '生成中', SUCCEEDED: '已完成', PARTIAL: '部分成功', FAILED: '失败',
}
const statusTypes: Record<string, 'info' | 'warning' | 'success' | 'danger'> = {
  PENDING: 'info', RUNNING: 'warning', SUCCEEDED: 'success', PARTIAL: 'warning', FAILED: 'danger',
}
const modeLabels: Record<string, string> = { TEXT2IMG: '文生图', IMG2IMG: '图生图' }

const loading = ref(false)
const submitting = ref(false)
const retrying = ref(false)
const generations = ref<ImageGeneration[]>([])
const selected = ref<ImageGeneration>()
const groups = ref<MediaGroup[]>([])
const imageAssets = ref<ImageAsset[]>([])
const estimate = ref(0)
const thumbnails = reactive<Record<string, string>>({})

const form = reactive({
  prompt: '',
  negativePrompt: '',
  spec: '1080x1080',
  mode: 'TEXT2IMG' as GenerationMode,
  count: 2,
  groupId: '',
  referenceAssetIds: [] as string[],
})

const canSubmit = computed(() => Boolean(
  currentProject.value && canEditPlans.value && form.prompt.trim()
  && (form.mode === 'TEXT2IMG' || form.referenceAssetIds.length > 0),
))
const hasRunning = computed(() => generations.value.some(
  (item) => item.status === 'PENDING' || item.status === 'RUNNING',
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

async function loadGroups() {
  if (!currentProject.value) {
    groups.value = []
    return
  }
  groups.value = await request<MediaGroup[]>(`/media-groups?projectId=${currentProject.value.id}`, {
    token: session.token,
  })
}

async function loadImageAssets() {
  if (!currentProject.value) {
    imageAssets.value = []
    return
  }
  const query = new URLSearchParams({ projectId: currentProject.value.id, status: 'READY', limit: '100' })
  const assets = await request<ImageAsset[]>(`/media-assets?${query.toString()}`, { token: session.token })
  imageAssets.value = assets.filter((asset) => asset.contentType.startsWith('image/'))
}

async function refreshEstimates() {
  if (!currentProject.value) {
    estimate.value = 0
    return
  }
  try {
    estimate.value = await quoteImages(currentProject.value.id, form.count)
  } catch {
    // 估算失败不阻断提交，服务端仍会校验余额
    estimate.value = 0
  }
}

async function loadGenerations(silent = false) {
  if (!currentProject.value) {
    generations.value = []
    selected.value = undefined
    return
  }
  if (!silent) loading.value = true
  try {
    generations.value = await listGenerations(currentProject.value.id)
    // 列表接口只返回汇总，成品与状态明细按选中项再取一次
    const targetId = selected.value?.id ?? generations.value[0]?.id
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

async function loadThumbnails(generation: ImageGeneration) {
  const pending = generation.outputs.filter((output) => !thumbnails[output.assetId])
  for (const output of pending) {
    try {
      const response = await fetch(`${apiBaseUrl}/media-assets/${output.assetId}/thumbnail`, {
        headers: { Authorization: `Bearer ${session.token}` },
      })
      if (!response.ok) continue
      const blob = await response.blob()
      thumbnails[output.assetId] = URL.createObjectURL(blob)
    } catch {
      // 单张缩略图失败不影响其它成品展示
    }
  }
}

function schedulePoll() {
  if (pollTimer) window.clearTimeout(pollTimer)
  if (!hasRunning.value) return
  pollTimer = window.setTimeout(() => { void loadGenerations(true) }, 3000)
}

async function refresh() {
  if (!currentProject.value) return
  loading.value = true
  try {
    await Promise.all([loadGroups(), loadImageAssets(), loadGenerations(true)])
    await refreshEstimates()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!currentProject.value) return
  if (!form.prompt.trim()) {
    ElMessage.warning('请填写提示词')
    return
  }
  if (form.mode === 'IMG2IMG' && form.referenceAssetIds.length === 0) {
    ElMessage.warning('图生图需要至少选择一张参考图')
    return
  }
  submitting.value = true
  try {
    const created = await createGeneration({
      projectId: currentProject.value.id,
      prompt: form.prompt.trim(),
      negativePrompt: form.negativePrompt.trim() || undefined,
      spec: form.spec.trim() || '1080x1080',
      mode: form.mode,
      count: form.count,
      referenceAssetIds: form.mode === 'IMG2IMG' ? form.referenceAssetIds : undefined,
      groupId: form.groupId || undefined,
    })
    ElMessage.success('已提交，Worker 启动后开始出图')
    selected.value = created
    await selectById(created.id)
    await loadGenerations(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}

async function retry(item: ImageGeneration) {
  retrying.value = true
  try {
    await retryGeneration(item.id)
    ElMessage.success('已重新排队，只为缺失的张数生成')
    await loadGenerations(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    retrying.value = false
  }
}

async function preview(outputAssetId: string) {
  try {
    const link = await request<{ url: string }>(`/media-assets/${outputAssetId}/download?kind=ORIGINAL`, {
      token: session.token,
    })
    window.open(link.url, '_blank', 'noopener')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

/** 选中一条请求：列表数据只有汇总，成品明细走详情接口。 */
async function selectById(generationId: string) {
  try {
    const detail = await getGeneration(generationId)
    selected.value = detail
    await loadThumbnails(detail)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function selectRecord(item: ImageGeneration) {
  void selectById(item.id)
}

watch(() => form.count, () => { void refreshEstimates() })
watch(() => form.mode, (mode) => {
  if (mode === 'TEXT2IMG') form.referenceAssetIds = []
})
watch(() => currentProject.value?.id, () => {
  form.referenceAssetIds = []
  selected.value = undefined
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
      <h1>AI 图片创作</h1>
      <p class="page-hint">
        按提示词直接出图：文生图只填提示词，图生图需从素材库选 1～3 张参考图。成品进入素材库并留来源与任务号，
        算粒按张预占、成功才结算，失败或未生成的部分自动退回。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" :disabled="!currentProject" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="图片按客户项目隔离，请先在「客户项目」中切换项目。" />

  <div v-else class="image-layout">
    <section class="data-panel image-form-panel">
      <div class="panel-caption">生成设置</div>
      <el-form label-position="top" class="image-form">
        <el-form-item label="提示词" required>
          <el-input v-model="form.prompt" type="textarea" :rows="4" maxlength="1000" show-word-limit
            placeholder="例如：明亮整洁的客厅，家政人员正在擦拭落地窗，写实摄影风格" />
        </el-form-item>
        <el-form-item label="反向提示词（可选）">
          <el-input v-model="form.negativePrompt" type="textarea" :rows="2" maxlength="500" show-word-limit
            placeholder="例如：杂乱、文字水印、畸变" />
        </el-form-item>
        <div class="image-form-row">
          <el-form-item label="生成方式">
            <el-radio-group v-model="form.mode">
              <el-radio-button label="TEXT2IMG">文生图</el-radio-button>
              <el-radio-button label="IMG2IMG">图生图</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="图片规格">
            <el-select v-model="form.spec" filterable allow-create default-first-option>
              <el-option v-for="spec in specs" :key="spec" :label="spec" :value="spec" />
            </el-select>
          </el-form-item>
        </div>
        <div class="image-form-row">
          <el-form-item label="生成张数">
            <el-input-number v-model="form.count" :min="1" :max="10" />
          </el-form-item>
          <el-form-item label="输出分组（可选）">
            <el-select v-model="form.groupId" clearable placeholder="按请求号自动分组">
              <el-option v-for="group in groups" :key="group.id" :label="group.name" :value="group.id" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item v-if="form.mode === 'IMG2IMG'" label="参考图（1～3 张）" required>
          <el-select v-model="form.referenceAssetIds" multiple filterable collapse-tags
            placeholder="从素材库选择已就绪的图片" no-data-text="素材库还没有可用的图片">
            <el-option v-for="asset in imageAssets" :key="asset.id" :label="asset.originalName" :value="asset.id" />
          </el-select>
        </el-form-item>
        <div class="image-submit">
          <div class="quote-box">
            <span class="cell-sub">预计消耗</span>
            <strong>{{ estimate }} 算粒</strong>
            <span class="cell-sub">{{ form.count }} 张 · 成功才结算</span>
          </div>
          <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">
            立即生成
          </el-button>
        </div>
      </el-form>
    </section>

    <section class="data-panel image-result-panel">
      <div class="panel-caption">
        <span>结果</span>
        <span v-if="hasRunning" class="cell-sub">生成中，每 3 秒自动刷新…</span>
      </div>
      <template v-if="selected">
        <div class="image-result-head">
          <div>
            <div class="cell-title">{{ selected.prompt }}</div>
            <div class="cell-sub">
              {{ modeLabels[selected.mode] ?? selected.mode }} · {{ selected.spec }} · {{ selected.count }} 张 ·
              {{ formatTime(selected.createdAt) }}
            </div>
          </div>
          <el-tag :type="statusTypes[selected.status] ?? 'info'" effect="light">
            {{ statusLabels[selected.status] ?? selected.status }}
          </el-tag>
        </div>
        <div class="image-result-meta">
          <span>已入库 {{ selected.succeededCount }} / {{ selected.count }} 张</span>
          <span>预占 {{ selected.reservedGrain }}</span>
          <span>已结算 {{ selected.settledGrain }}</span>
          <el-button v-if="selected.status === 'FAILED' || selected.status === 'PARTIAL'"
            size="small" type="primary" :loading="retrying" @click="retry(selected)">补跑缺失</el-button>
        </div>
        <div v-if="selected.outputs.length" class="image-grid">
          <figure v-for="output in selected.outputs" :key="output.assetId" class="image-cell">
            <img v-if="thumbnails[output.assetId]" :src="thumbnails[output.assetId]"
              :alt="`第 ${output.outputNo} 张`" @click="preview(output.assetId)" />
            <div v-else class="image-placeholder">生成中…</div>
            <figcaption>{{ output.originalName }}</figcaption>
          </figure>
        </div>
        <p v-else class="cell-sub">还没有成品，Worker 以 worker profile 启动后会开始生成。</p>
      </template>
      <p v-else class="cell-sub">还没有提交记录。</p>
    </section>
  </div>

  <section v-if="currentProject" class="data-panel image-history">
    <div class="panel-caption">提交记录（最近 20 条）</div>
    <el-table :data="generations" v-loading="loading" size="small" empty-text="还没有提交记录"
      @row-click="selectRecord">
      <el-table-column label="时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="方式" width="90">
        <template #default="{ row }">{{ modeLabels[row.mode] ?? row.mode }}</template>
      </el-table-column>
      <el-table-column label="提示词" min-width="240">
        <template #default="{ row }">
          <div class="cell-title">{{ row.prompt }}</div>
          <div class="cell-sub">{{ row.spec }} · 参考图 {{ row.referenceAssetIds.length }} 张</div>
        </template>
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
.image-layout {
  display: grid;
  grid-template-columns: minmax(360px, 520px) 1fr;
  gap: 14px;
  align-items: start;
}
.image-form-panel { padding: 6px 18px 18px; }
.image-form { margin-top: 8px; }
.image-form-row { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.image-submit {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-top: 8px;
  border-top: 1px solid #e4eae6;
}
.image-result-panel { padding: 6px 18px 18px; min-height: 240px; }
.image-result-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; }
.image-result-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin: 10px 0 14px;
  font-size: 13px;
  color: #3f544a;
}
.image-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(150px, 1fr)); gap: 12px; }
.image-cell { margin: 0; display: grid; gap: 6px; }
.image-cell img {
  width: 100%;
  aspect-ratio: 1 / 1;
  object-fit: cover;
  border-radius: 8px;
  border: 1px solid #dce3de;
  cursor: zoom-in;
  background: #f3f6f4;
}
.image-cell figcaption { font-size: 12px; color: #5c6c65; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.image-placeholder {
  display: grid;
  place-items: center;
  aspect-ratio: 1 / 1;
  border-radius: 8px;
  background: #f3f6f4;
  color: #8a9a92;
  font-size: 12px;
}
.image-history { margin-top: 14px; padding: 6px 8px 4px; }
</style>
