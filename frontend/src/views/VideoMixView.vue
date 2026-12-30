<script setup lang="ts">
defineOptions({ name: 'VideoMixView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { apiBaseUrl } from '../config'
import {
  createVideoMixTask, getVideoMixTask, listVideoMixTasks, retryVideoMixTask, type VideoMixTask,
} from '../api/videoMix'
import { canEditPlans, currentProject, session } from '../stores/session'

interface VideoAsset {
  id: string
  originalName: string
  contentType: string
  status: string
  durationMs: number | null
}

interface MediaGroupOption {
  id: string
  name: string
}

const specs = ['1080x1920', '1920x1080', '1080x1080', '720x1280', '512x512']
const statusLabels: Record<string, string> = {
  PENDING: '排队中', RUNNING: '合成中', SUCCEEDED: '已完成', FAILED: '失败',
}
const statusTypes: Record<string, 'info' | 'warning' | 'success' | 'danger'> = {
  PENDING: 'info', RUNNING: 'warning', SUCCEEDED: 'success', FAILED: 'danger',
}

const loading = ref(false)
const submitting = ref(false)
const retrying = ref(false)
const tasks = ref<VideoMixTask[]>([])
const selected = ref<VideoMixTask>()
const videos = ref<VideoAsset[]>([])
const groups = ref<MediaGroupOption[]>([])
const thumbnails = reactive<Record<string, string>>({})

const form = reactive({
  title: '',
  script: '',
  subtitleEnabled: true,
  durationSeconds: 8,
  spec: '1080x1920',
  clipAssetIds: [] as string[],
  groupId: '',
})

const canSubmit = computed(() => Boolean(
  currentProject.value && canEditPlans.value && form.title.trim() && form.clipAssetIds.length > 0,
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

function formatDuration(ms: number | null): string {
  if (!ms || ms <= 0) return '时长未知'
  return `${Math.round(ms / 1000)} 秒`
}

async function loadOptions() {
  if (!currentProject.value) {
    videos.value = []
    groups.value = []
    return
  }
  const projectId = currentProject.value.id
  const query = new URLSearchParams({ projectId, status: 'READY', limit: '100' })
  const [assets, groupRows] = await Promise.all([
    request<VideoAsset[]>(`/media-assets?${query.toString()}`, { token: session.token }),
    request<MediaGroupOption[]>(`/media-groups?projectId=${projectId}`, { token: session.token }),
  ])
  videos.value = assets.filter((asset) => asset.contentType.startsWith('video/'))
  groups.value = groupRows
}

async function loadThumbnail(task: VideoMixTask) {
  if (!task.outputAssetId || thumbnails[task.outputAssetId]) return
  try {
    const response = await fetch(`${apiBaseUrl}/media-assets/${task.outputAssetId}/thumbnail`, {
      headers: { Authorization: `Bearer ${session.token}` },
    })
    if (!response.ok) return
    const blob = await response.blob()
    thumbnails[task.outputAssetId] = URL.createObjectURL(blob)
  } catch {
    // 封面帧由 Worker 生成，未就绪时静默等待下一轮刷新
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
    tasks.value = await listVideoMixTasks(currentProject.value.id)
    const targetId = selected.value?.id ?? tasks.value[0]?.id
    if (targetId) {
      const detail = await getVideoMixTask(targetId)
      selected.value = detail
      await loadThumbnail(detail)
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
  if (!form.title.trim()) {
    ElMessage.warning('请填写标题')
    return
  }
  if (form.clipAssetIds.length === 0) {
    ElMessage.warning('请选择至少 1 段视频素材')
    return
  }
  submitting.value = true
  try {
    const created = await createVideoMixTask({
      projectId: currentProject.value.id,
      title: form.title.trim(),
      script: form.script.trim() || undefined,
      subtitleEnabled: form.subtitleEnabled,
      durationSeconds: form.durationSeconds,
      spec: form.spec,
      clipAssetIds: form.clipAssetIds,
      groupId: form.groupId || undefined,
    })
    ElMessage.success('已提交，Worker 启动后开始合成')
    selected.value = created
    await loadTasks(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}

async function retry(task: VideoMixTask) {
  retrying.value = true
  try {
    await retryVideoMixTask(task.id)
    ElMessage.success('已重新排队')
    await loadTasks(true)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    retrying.value = false
  }
}

async function play(task: VideoMixTask) {
  if (!task.outputAssetId) return
  try {
    const link = await request<{ url: string }>(`/media-assets/${task.outputAssetId}/download?kind=ORIGINAL`, {
      token: session.token,
    })
    window.open(link.url, '_blank', 'noopener')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function selectRecord(task: VideoMixTask) {
  selected.value = task
  void loadThumbnail(task)
}

watch(() => currentProject.value?.id, () => {
  selected.value = undefined
  form.clipAssetIds = []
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
      <h1>快速成片</h1>
      <p class="page-hint">
        标题 + 多镜头直拼 + 可选字幕的最小集：选 1～10 段视频素材，按目标规格与时长合成一条 MP4。
        合成走可替换端口，当前为本地编码替身；按次计费，成功才结算，失败可补跑。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" :disabled="!currentProject" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="成片按客户项目隔离，请先在「客户项目」中切换项目。" />

  <div v-else class="mix-layout">
    <section class="data-panel mix-form-panel">
      <div class="panel-caption">合成设置</div>
      <el-form label-position="top" class="mix-form">
        <el-form-item label="标题" required>
          <el-input v-model="form.title" maxlength="120" placeholder="例如 老房改造开荒保洁现场" />
        </el-form-item>
        <el-form-item label="字幕 / 口播文本">
          <el-input v-model="form.script" type="textarea" :rows="3" maxlength="2000" show-word-limit
            placeholder="可选；开启字幕后烧进画面底部" />
        </el-form-item>
        <div class="mix-form-row">
          <el-form-item label="时长（秒）">
            <el-input-number v-model="form.durationSeconds" :min="3" :max="60" :step="1" />
          </el-form-item>
          <el-form-item label="画面规格">
            <el-select v-model="form.spec" filterable allow-create default-first-option>
              <el-option v-for="spec in specs" :key="spec" :label="spec" :value="spec" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="烧入字幕">
          <el-switch v-model="form.subtitleEnabled" />
        </el-form-item>
        <el-form-item label="视频素材（1～10 段，按选择顺序拼接）" required>
          <el-select v-model="form.clipAssetIds" multiple filterable collapse-tags style="width: 100%"
            placeholder="从素材库选择已就绪的视频" no-data-text="素材库还没有可用视频">
            <el-option v-for="asset in videos" :key="asset.id"
              :label="`${asset.originalName}（${formatDuration(asset.durationMs)}）`" :value="asset.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="输出分组（可选）">
          <el-select v-model="form.groupId" clearable placeholder="按任务号自动归类">
            <el-option v-for="item in groups" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </el-form-item>
        <div class="mix-submit">
          <div class="quote-box">
            <span class="cell-sub">计费口径</span>
            <strong>按次计费</strong>
            <span class="cell-sub">合成失败自动退回，可补跑</span>
          </div>
          <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">
            开始合成
          </el-button>
        </div>
      </el-form>
    </section>

    <section class="data-panel mix-result-panel">
      <div class="panel-caption">
        <span>结果</span>
        <span v-if="hasRunning" class="cell-sub">合成中，每 4 秒自动刷新…</span>
      </div>
      <template v-if="selected">
        <div class="mix-result-head">
          <div>
            <div class="cell-title">{{ selected.title }}</div>
            <div class="cell-sub">
              {{ selected.spec }} · {{ selected.durationSeconds }} 秒 · {{ selected.clipAssetIds.length }} 段素材 ·
              {{ formatTime(selected.createdAt) }}
            </div>
          </div>
          <el-tag :type="statusTypes[selected.status] ?? 'info'" effect="light">
            {{ statusLabels[selected.status] ?? selected.status }}
          </el-tag>
        </div>
        <div class="mix-result-meta">
          <span>预占 {{ selected.reservedGrain }}</span>
          <span>已结算 {{ selected.settledGrain }}</span>
          <el-button v-if="selected.status === 'FAILED'" size="small" type="primary"
            :loading="retrying" @click="retry(selected)">补跑</el-button>
          <el-button v-if="selected.outputAssetId" size="small" @click="play(selected)">播放 / 下载</el-button>
        </div>
        <div class="mix-preview">
          <img v-if="selected.outputAssetId && thumbnails[selected.outputAssetId]"
            :src="thumbnails[selected.outputAssetId]" alt="成片封面" @click="play(selected)" />
          <div v-else class="mix-placeholder">
            {{ selected.status === 'SUCCEEDED' ? '封面帧生成中…' : '合成完成后显示封面' }}
          </div>
        </div>
        <p v-if="selected.script" class="mix-script">{{ selected.script }}</p>
        <p v-if="selected.lastError" class="preview-warn">{{ selected.lastError }}</p>
      </template>
      <p v-else class="cell-sub">还没有提交记录。</p>
    </section>
  </div>

  <section v-if="currentProject" class="data-panel mix-history">
    <div class="panel-caption">合成记录（最近 20 条）</div>
    <el-table :data="tasks" v-loading="loading" size="small" empty-text="还没有合成记录" @row-click="selectRecord">
      <el-table-column label="时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="标题" min-width="220">
        <template #default="{ row }">
          <div class="cell-title">{{ row.title }}</div>
          <div class="cell-sub">{{ row.spec }} · {{ row.durationSeconds }} 秒</div>
        </template>
      </el-table-column>
      <el-table-column label="素材" width="90">
        <template #default="{ row }">{{ row.clipAssetIds.length }} 段</template>
      </el-table-column>
      <el-table-column label="算粒" width="140">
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
          <el-button v-if="row.status === 'FAILED'" link type="primary" :loading="retrying"
            @click.stop="retry(row)">补跑</el-button>
          <el-button link type="primary" @click.stop="selectRecord(row)">查看</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<style scoped>
.mix-layout {
  display: grid;
  grid-template-columns: minmax(360px, 500px) 1fr;
  gap: 14px;
  align-items: start;
}
.mix-form-panel { padding: 6px 18px 18px; }
.mix-form { margin-top: 8px; }
.mix-form-row { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.mix-submit {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-top: 8px;
  border-top: 1px solid #e4eae6;
}
.mix-result-panel { padding: 6px 18px 18px; min-height: 240px; }
.mix-result-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; }
.mix-result-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin: 10px 0 14px;
  font-size: 13px;
  color: #3f544a;
}
.mix-preview { display: flex; justify-content: center; }
.mix-preview img {
  max-width: 100%;
  max-height: 360px;
  border-radius: 8px;
  border: 1px solid #dce3de;
  cursor: pointer;
  background: #f3f6f4;
}
.mix-placeholder {
  width: 100%;
  min-height: 200px;
  display: grid;
  place-items: center;
  border-radius: 8px;
  background: #f3f6f4;
  color: #8a9a92;
  font-size: 13px;
}
.mix-script {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: #33443c;
  background: #f7faf8;
  border: 1px solid #e4eae6;
  border-radius: 8px;
  padding: 10px 12px;
  max-height: 120px;
  overflow: auto;
  white-space: pre-wrap;
}
.mix-history { margin-top: 14px; padding: 6px 8px 4px; }
</style>
