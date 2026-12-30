<script setup lang="ts">
defineOptions({ name: 'MediaView' })

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Upload } from '@element-plus/icons-vue'
import { ApiError, request, requestZip } from '../api/http'
import { apiBaseUrl } from '../config'
import { currentProject, session } from '../stores/session'

interface Asset {
  id: string
  projectId: string
  groupId: string | null
  source: string
  originalName: string
  contentType: string
  sizeBytes: number
  width: number | null
  height: number | null
  durationMs: number | null
  checksum: string | null
  status: string
  createdAt: string
  completedAt: string | null
}

interface MediaGroup {
  id: string
  projectId: string
  name: string
  createdAt: string
}

interface UploadTicket {
  assetId: string
  objectKey: string
  method: string
  uploadUrl: string
  headers: Record<string, string>
  expiresAt: string
}

const loading = ref(false)
const uploading = ref(false)
const assets = ref<Asset[]>([])
const groups = ref<MediaGroup[]>([])
const statusFilter = ref('')
const groupFilter = ref('')
const nameFilter = ref('')
const fileInput = ref<HTMLInputElement>()
const groupDialogVisible = ref(false)
const groupName = ref('')
const assignDialogVisible = ref(false)
const assigning = ref<Asset | null>(null)
const assignGroupId = ref('')
const pageSize = 50
const pageStarts = ref([''])
const hasNextPage = ref(false)
const selectedAssets = ref<Asset[]>([])
const regenerating = ref(false)
const downloading = ref(false)

interface VariantInfo {
  kind: string
  contentType: string | null
  width: number | null
  height: number | null
  sizeBytes: number | null
  status: string
  error: string | null
}

const previewVisible = ref(false)
const previewUrl = ref('')
const previewTitle = ref('')
const previewVariants = ref<VariantInfo[]>([])

const statusLabels: Record<string, string> = { PENDING: '待上传', READY: '可用', ARCHIVED: '已归档' }
const statusTypes: Record<string, string> = { PENDING: 'warning', READY: 'success', ARCHIVED: 'info' }

const canUpload = computed(() => Boolean(currentProject.value))

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.hint ? `${error.message}（${error.hint}）` : error.message
  }
  return '请求失败，请稍后重试'
}

function sizeText(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${bytes} B`
}

/** 游标翻页：多取一条判断是否还有下一页，游标是上一页最后一条的 id。 */
async function refresh() {
  if (!currentProject.value) {
    assets.value = []
    groups.value = []
    hasNextPage.value = false
    return
  }
  loading.value = true
  try {
    const params = new URLSearchParams({ projectId: currentProject.value.id, limit: String(pageSize + 1) })
    if (statusFilter.value) params.set('status', statusFilter.value)
    if (groupFilter.value) params.set('groupId', groupFilter.value)
    if (nameFilter.value.trim()) params.set('name', nameFilter.value.trim())
    const cursor = pageStarts.value.at(-1)
    if (cursor) params.set('beforeId', cursor)
    const [page, groupList] = await Promise.all([
      request<Asset[]>(`/media-assets?${params.toString()}`, { token: session.token }),
      request<MediaGroup[]>(`/media-groups?projectId=${currentProject.value.id}`, { token: session.token }),
    ])
    assets.value = page.slice(0, pageSize)
    hasNextPage.value = page.length > pageSize
    selectedAssets.value = []
    groups.value = groupList
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function changePage(next: boolean) {
  if (loading.value) return
  if (next) {
    const cursor = assets.value.at(-1)?.id
    if (!cursor || !hasNextPage.value) return
    pageStarts.value.push(cursor)
  } else if (pageStarts.value.length > 1) {
    pageStarts.value.pop()
  } else {
    return
  }
  void refresh()
}

function resetAndRefresh() {
  pageStarts.value = ['']
  void refresh()
}

watch(currentProject, () => {
  pageStarts.value = ['']
  selectedAssets.value = []
  void refresh()
})
watch([statusFilter, groupFilter], resetAndRefresh)

// 文件名搜索防抖，避免每敲一个字都翻页请求
let searchTimer: ReturnType<typeof setTimeout> | undefined
watch(nameFilter, () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    pageStarts.value = ['']
    void refresh()
  }, 300)
})

function pickFile() {
  fileInput.value?.click()
}

/** 先登记取签名地址，直传失败（如桶未配跨域）时回退到经 API 中转。 */
async function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !currentProject.value) return
  uploading.value = true
  try {
    const ticket = await request<UploadTicket>('/media-assets/uploads', {
      method: 'POST',
      token: session.token,
      body: {
        projectId: currentProject.value.id,
        fileName: file.name,
        contentType: file.type,
        sizeBytes: file.size,
      },
    })
    let uploaded = false
    try {
      const put = await fetch(ticket.uploadUrl, {
        method: ticket.method || 'PUT',
        headers: { 'Content-Type': file.type },
        body: file,
      })
      uploaded = put.ok
    } catch {
      uploaded = false
    }
    if (uploaded) {
      await request<Asset>(`/media-assets/uploads/${ticket.assetId}/complete`, {
        method: 'POST', token: session.token, body: {},
      })
    } else {
      const form = new FormData()
      form.append('file', file)
      const response = await fetch(`${await baseUrl()}/media-assets/${ticket.assetId}/content`, {
        method: 'POST',
        headers: { Authorization: `Bearer ${session.token}` },
        body: form,
      })
      if (!response.ok) {
        const body = await response.json().catch(() => null)
        throw new ApiError(response.status, body?.code ?? 'UPLOAD_FAILED', body?.message ?? '上传失败')
      }
    }
    ElMessage.success('素材已入库，派生处理中（缩略图稍后可预览）')
    // 新素材按创建时间排在第一页，传完回到第一页避免看不到
    pageStarts.value = ['']
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    uploading.value = false
  }
}

async function baseUrl(): Promise<string> {
  const { apiBaseUrl } = await import('../config')
  return apiBaseUrl
}

async function createGroup() {
  if (!currentProject.value || !groupName.value.trim()) {
    ElMessage.warning('请输入分组名称')
    return
  }
  try {
    await request('/media-groups', {
      method: 'POST',
      token: session.token,
      body: { projectId: currentProject.value.id, name: groupName.value.trim() },
    })
    ElMessage.success('分组已创建')
    groupDialogVisible.value = false
    groupName.value = ''
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function formatDuration(durationMs: number | null): string {
  if (!durationMs || durationMs <= 0) return ''
  const totalSeconds = Math.round(durationMs / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return `${minutes}:${String(seconds).padStart(2, '0')}`
}

async function preview(asset: Asset) {
  if (!asset.contentType.startsWith('image/') && !asset.contentType.startsWith('video/')) {
    ElMessage.warning('该素材没有可预览的画面')
    return
  }
  try {
    const response = await fetch(`${apiBaseUrl}/media-assets/${asset.id}/thumbnail`, {
      headers: { Authorization: `Bearer ${session.token}` },
    })
    if (!response.ok) {
      ElMessage.error('缩略图加载失败')
      return
    }
    const blob = await response.blob()
    if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
    previewUrl.value = URL.createObjectURL(blob)
    previewVariants.value = await request<VariantInfo[]>(`/media-assets/${asset.id}/variants`, {
      token: session.token,
    })
    previewTitle.value = asset.contentType.startsWith('video/')
      ? `${asset.originalName}（封面帧 · ${formatDuration(asset.durationMs) || '时长未知'}）`
      : asset.originalName
    previewVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function download(asset: Asset) {
  try {
    const link = await request<{ url: string }>(`/media-assets/${asset.id}/download?kind=ORIGINAL`, {
      token: session.token,
    })
    window.open(link.url, '_blank', 'noopener')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function regenerate(asset: Asset) {
  try {
    await request<VariantInfo[]>(`/media-assets/${asset.id}/variants`, {
      method: 'POST', token: session.token, body: {},
    })
    ElMessage.success('已提交重算任务，处理完成后刷新查看')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function openAssign(asset: Asset) {
  assigning.value = asset
  assignGroupId.value = asset.groupId ?? ''
  assignDialogVisible.value = true
}

async function saveAssign() {
  if (!assigning.value) return
  try {
    await request(`/media-assets/${assigning.value.id}`, {
      method: 'PATCH',
      token: session.token,
      body: { groupId: assignGroupId.value || null, archive: false },
    })
    ElMessage.success('已更新分组')
    assignDialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function archive(asset: Asset) {
  try {
    await request(`/media-assets/${asset.id}`, {
      method: 'PATCH', token: session.token, body: { archive: true },
    })
    ElMessage.success('已归档')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function groupName_(groupId: string | null): string {
  if (!groupId) return '未分组'
  return groups.value.find((group) => group.id === groupId)?.name ?? '未分组'
}

interface BatchRegenerateResult {
  requested: number
  queued: number
  skipped: number
  failures: { assetId: string; message: string }[]
}

/** 只有已入库的图片与视频能重算派生，其余行不可勾选。 */
function isRegenerable(asset: Asset): boolean {
  const previewable = asset.contentType.startsWith('image/') || asset.contentType.startsWith('video/')
  return asset.status === 'READY' && previewable
}

function onSelectionChange(rows: Asset[]) {
  selectedAssets.value = rows
}

async function regenerateSelected() {
  if (!currentProject.value || selectedAssets.value.length === 0) return
  regenerating.value = true
  try {
    const result = await request<BatchRegenerateResult>('/media-assets/variants/regenerate', {
      method: 'POST',
      token: session.token,
      body: { projectId: currentProject.value.id, assetIds: selectedAssets.value.map((asset) => asset.id) },
    })
    const summary = `已提交 ${result.queued} 个重算任务，跳过 ${result.skipped}`
    if (result.failures.length > 0) {
      ElMessage.warning(`${summary}，失败 ${result.failures.length}（${result.failures[0].message}）`)
    } else {
      ElMessage.success(`${summary}，处理完成后刷新查看`)
    }
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    regenerating.value = false
  }
}

/** 批量下载：服务端先校验归属、状态与总量，再流式打包成 ZIP。 */
async function downloadSelected() {
  if (!currentProject.value || selectedAssets.value.length === 0) return
  downloading.value = true
  try {
    const blob = await requestZip('/media-assets/batch-download', {
      method: 'POST',
      token: session.token,
      body: { projectId: currentProject.value.id, assetIds: selectedAssets.value.map((asset) => asset.id) },
    })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    const stamp = new Date().toISOString().slice(0, 10)
    link.href = url
    link.download = `media-batch-${stamp}.zip`
    link.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已打包 ${selectedAssets.value.length} 个素材`)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    downloading.value = false
  }
}

onMounted(refresh)
onBeforeUnmount(() => clearTimeout(searchTimer))
</script>

<template>
  <div class="page-title">
    <div>
      <h1>素材库</h1>
      <p class="page-hint">上传即登记对象与规格，校验通过才可用（待上传的素材不会出现在稿件选择里）。可直传对象存储；本地存储未配跨域时自动改走 API 中转。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button :disabled="!currentProject" @click="groupDialogVisible = true">新建分组</el-button>
      <el-button :loading="downloading" :disabled="selectedAssets.length === 0" @click="downloadSelected">
        批量下载{{ selectedAssets.length ? `（${selectedAssets.length}）` : '' }}
      </el-button>
      <el-button :loading="regenerating" :disabled="selectedAssets.length === 0" @click="regenerateSelected">
        批量重算派生{{ selectedAssets.length ? `（${selectedAssets.length}）` : '' }}
      </el-button>
      <el-button type="primary" :icon="Upload" :loading="uploading" :disabled="!canUpload" @click="pickFile">
        上传素材
      </el-button>
      <input ref="fileInput" type="file" class="hidden-input" accept="image/png,image/jpeg,image/webp,video/mp4,video/quicktime"
             @change="onFileChange" />
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon
            title="尚未选择客户项目" description="素材按客户项目隔离，请先切换项目。" />

  <section v-else class="data-panel">
    <div class="panel-caption filter-bar">
      <span>项目：{{ currentProject.displayName || currentProject.name }}</span>
      <el-select v-model="statusFilter" size="small" style="width: 130px" placeholder="全部状态">
        <el-option label="全部状态" value="" />
        <el-option label="待上传" value="PENDING" />
        <el-option label="可用" value="READY" />
        <el-option label="已归档" value="ARCHIVED" />
      </el-select>
      <el-select v-model="groupFilter" size="small" style="width: 150px" placeholder="全部分组">
        <el-option label="全部分组" value="" />
        <el-option v-for="group in groups" :key="group.id" :label="group.name" :value="group.id" />
      </el-select>
      <el-input v-model="nameFilter" size="small" style="width: 180px" placeholder="按文件名搜索" clearable />
    </div>
    <el-table :data="assets" v-loading="loading" stripe empty-text="还没有素材" @selection-change="onSelectionChange">
      <el-table-column type="selection" width="46" :selectable="isRegenerable" />
      <el-table-column label="素材" min-width="240">
        <template #default="{ row }">
          <div class="cell-title">{{ row.originalName }}</div>
          <div v-if="row.durationMs" class="cell-sub">{{ formatDuration(row.durationMs) }}</div>
          <div class="cell-sub">{{ row.contentType }} · {{ sizeText(row.sizeBytes) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="分组" width="140">
        <template #default="{ row }">{{ groupName_(row.groupId) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="statusTypes[row.status] ?? 'info'" size="small" effect="light">
            {{ statusLabels[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="上传时间" width="170">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="290">
        <template #default="{ row }">
          <el-button v-if="row.contentType.startsWith('image/') || row.contentType.startsWith('video/')"
                     link type="primary" :disabled="row.status !== 'READY'" @click="preview(row)">预览</el-button>
          <el-button link type="primary" :disabled="row.status !== 'READY'" @click="download(row)">下载</el-button>
          <el-button v-if="row.contentType.startsWith('image/')" link type="primary"
                     :disabled="row.status !== 'READY'" @click="regenerate(row)">重算派生</el-button>
          <el-button link type="primary" :disabled="row.status === 'ARCHIVED'" @click="openAssign(row)">归组</el-button>
          <el-button link type="danger" :disabled="row.status === 'ARCHIVED'" @click="archive(row)">归档</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="hasNextPage || pageStarts.length > 1" class="media-pagination">
      <el-button size="small" :disabled="loading || pageStarts.length === 1" @click="changePage(false)">上一页</el-button>
      <span>第 {{ pageStarts.length }} 页</span>
      <el-button size="small" :disabled="loading || !hasNextPage" @click="changePage(true)">下一页</el-button>
    </div>
  </section>

  <el-dialog v-model="groupDialogVisible" title="新建素材分组" width="420px">
    <el-input v-model="groupName" maxlength="64" placeholder="例如 首图 / 场景图 / 案例图" />
    <template #footer>
      <el-button @click="groupDialogVisible = false">取消</el-button>
      <el-button type="primary" @click="createGroup">创建</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="assignDialogVisible" title="调整素材分组" width="420px">
    <el-select v-model="assignGroupId" style="width: 100%" placeholder="未分组">
      <el-option label="未分组" value="" />
      <el-option v-for="group in groups" :key="group.id" :label="group.name" :value="group.id" />
    </el-select>
    <template #footer>
      <el-button @click="assignDialogVisible = false">取消</el-button>
      <el-button type="primary" @click="saveAssign">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="previewVisible" :title="`预览：${previewTitle}`" width="640px">
    <div class="media-preview">
      <img v-if="previewUrl" :src="previewUrl" alt="素材缩略图" />
    </div>
    <div class="media-variants">
      <div v-for="variant in previewVariants" :key="variant.kind" class="media-variant-row">
        <span>{{ variant.kind === 'THUMBNAIL' ? '缩略图' : '压缩版' }}</span>
        <span class="cell-sub" v-if="variant.status === 'READY'">
          {{ variant.width }}×{{ variant.height }} · {{ Math.round((variant.sizeBytes ?? 0) / 1024) }} KB
        </span>
        <span class="cell-sub" v-else-if="variant.status === 'PENDING'">生成中…</span>
        <span class="cell-sub" v-else>生成失败：{{ variant.error || '未知原因' }}</span>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.media-pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 8px 4px 6px;
  font-size: 13px;
  color: #5c6c65;
}
</style>