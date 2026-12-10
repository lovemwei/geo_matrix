<script setup lang="ts">
defineOptions({ name: 'ContentDraftsView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { canEditPlans, currentProject, isAdmin, session } from '../stores/session'

interface Review {
  id: string
  revisionId: string
  revisionNo: number
  decision: string
  reason: string | null
  reviewerId: string
  createdAt: string
}

interface Revision {
  id: string
  versionNo: number
  title: string
  topics: string[]
  description: string
  mediaIds: string[]
  promotionArea: string | null
  contentHash: string
  createdAt: string
  reviews: Review[]
}

interface Draft {
  id: string
  projectId: string
  title: string
  status: string
  currentRevision: number
  approvedRevision: number | null
  createdAt: string
  updatedAt: string | null
  revisions: Revision[]
}

interface MediaAsset {
  id: string
  originalName: string
  contentType: string
  status: string
}

const statusLabels: Record<string, string> = {
  DRAFT: '草稿', IN_REVIEW: '待审核', APPROVED: '已通过', REJECTED: '已退回', ARCHIVED: '已归档',
}
const statusTypes: Record<string, string> = {
  DRAFT: 'info', IN_REVIEW: 'warning', APPROVED: 'success', REJECTED: 'danger', ARCHIVED: 'info',
}

const loading = ref(false)
const saving = ref(false)
const drafts = ref<Draft[]>([])
const media = ref<MediaAsset[]>([])
const mediaLoading = ref(false)
const statusFilter = ref('')
const editorVisible = ref(false)
const editing = ref<Draft | null>(null)
const versionsVisible = ref(false)
const versionsTitle = ref('')
const versions = ref<Revision[]>([])
const reviewVisible = ref(false)
const reviewTarget = ref<{ draft: Draft; revision: Revision } | null>(null)
const reviewForm = reactive({ decision: 'APPROVED', reason: '' })
const hintsVisible = ref(false)
const hintTarget = ref<Draft | null>(null)
const hints = ref<Hint[]>([])

interface Hint {
  code: string
  level: string
  message: string
  field: string
}

const form = reactive({
  title: '',
  topicsText: '',
  description: '',
  mediaIds: [] as string[],
  promotionArea: '',
})

const canReview = computed(() => {
  if (!session.operator) return false
  if (isAdmin.value) return true
  const project = currentProject.value
  return Boolean(project?.members.some(
    (member) => member.memberId === session.operator?.memberId && member.role === 'REVIEWER',
  ))
})

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  if (!currentProject.value) {
    drafts.value = []
    media.value = []
    return
  }
  loading.value = true
  try {
    const query = new URLSearchParams({ projectId: currentProject.value.id })
    if (statusFilter.value) query.set('status', statusFilter.value)
    drafts.value = await request<Draft[]>(`/content-drafts?${query.toString()}`, { token: session.token })
    void loadMedia()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch([currentProject, statusFilter], refresh)

/**
 * 素材选择器按文件名远程搜索：素材库可能有上千条，不能一次全量拉。
 * 结果与已加载项合并，避免已选素材的显示名丢失。
 */
async function loadMedia(keyword = '') {
  if (!currentProject.value) {
    media.value = []
    return
  }
  mediaLoading.value = true
  try {
    const params = new URLSearchParams({
      projectId: currentProject.value.id, status: 'READY', limit: '100',
    })
    if (keyword.trim()) params.set('name', keyword.trim())
    const rows = await request<MediaAsset[]>(`/media-assets?${params.toString()}`, { token: session.token })
    const merged = new Map(media.value.map((item) => [item.id, item]))
    rows.forEach((row) => merged.set(row.id, row))
    media.value = [...merged.values()]
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    mediaLoading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.title = ''
  form.topicsText = ''
  form.description = ''
  form.mediaIds = []
  form.promotionArea = ''
  editorVisible.value = true
  void loadMedia()
}

function openEdit(draft: Draft) {
  const latest = draft.revisions.find((revision) => revision.versionNo === draft.currentRevision)
  editing.value = draft
  form.title = latest?.title ?? draft.title
  form.topicsText = (latest?.topics ?? []).join('，')
  form.description = latest?.description ?? ''
  form.mediaIds = [...(latest?.mediaIds ?? [])]
  form.promotionArea = latest?.promotionArea ?? ''
  editorVisible.value = true
  void loadMedia()
}

function payload() {
  return {
    title: form.title.trim(),
    topics: form.topicsText.split(/[,，\s]+/u).map((item) => item.trim()).filter(Boolean),
    description: form.description.trim(),
    mediaIds: form.mediaIds,
    promotionArea: form.promotionArea.trim() || null,
  }
}

async function save() {
  if (!currentProject.value) return
  if (!form.title.trim() || !form.description.trim()) {
    ElMessage.warning('标题与描述不能为空')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await request(`/content-drafts/${editing.value.id}/revisions`, {
        method: 'POST', token: session.token, body: { content: payload() },
      })
      ElMessage.success('已保存为新版本')
    } else {
      await request('/content-drafts', {
        method: 'POST', token: session.token, idempotencyKey: `draft-${crypto.randomUUID()}`,
        body: { projectId: currentProject.value.id, content: payload() },
      })
      ElMessage.success('稿件已创建')
    }
    editorVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function submit(draft: Draft) {
  try {
    await request(`/content-drafts/${draft.id}/submit`, { method: 'POST', token: session.token, body: {} })
    ElMessage.success('已提交审核')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function openReview(draft: Draft) {
  const revision = draft.revisions.find((item) => item.versionNo === draft.currentRevision)
  if (!revision) return
  reviewTarget.value = { draft, revision }
  reviewForm.decision = 'APPROVED'
  reviewForm.reason = ''
  reviewVisible.value = true
}

async function submitReview() {
  if (!reviewTarget.value) return
  if (reviewForm.decision === 'REJECTED' && !reviewForm.reason.trim()) {
    ElMessage.warning('退回需要填写理由')
    return
  }
  try {
    await request(`/content-revisions/${reviewTarget.value.revision.id}/review`, {
      method: 'POST', token: session.token,
      body: { decision: reviewForm.decision, reason: reviewForm.reason.trim() || null },
    })
    ElMessage.success(reviewForm.decision === 'APPROVED' ? '已通过审核' : '已退回')
    reviewVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function archive(draft: Draft) {
  try {
    await request(`/content-drafts/${draft.id}/archive`, { method: 'POST', token: session.token, body: {} })
    ElMessage.success('已归档')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function openVersions(draft: Draft) {
  versions.value = draft.revisions
  versionsTitle.value = `《${draft.title}》版本历史`
  versionsVisible.value = true
}

function mediaName(id: string): string {
  return media.value.find((item) => item.id === id)?.originalName ?? id.slice(0, 8)
}

async function openHints(draft: Draft) {
  hintTarget.value = draft
  try {
    hints.value = await request<Hint[]>(`/content-drafts/${draft.id}/review-hints`, { token: session.token })
  } catch (error) {
    ElMessage.error(errorMessage(error))
    return
  }
  hintsVisible.value = true
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>稿件与审核</h1>
      <p class="page-hint">组稿从文本资源与素材库里选内容；每次保存生成新版本，审核绑定具体版本与内容摘要；通过后再修改会回到草稿，已确认排期仍引用旧版本。</p>
    </div>
    <div class="page-actions">
      <el-select v-model="statusFilter" size="small" style="width: 120px" placeholder="全部状态">
        <el-option label="全部状态" value="" />
        <el-option label="草稿" value="DRAFT" />
        <el-option label="待审核" value="IN_REVIEW" />
        <el-option label="已通过" value="APPROVED" />
        <el-option label="已退回" value="REJECTED" />
        <el-option label="已归档" value="ARCHIVED" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">新建稿件</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <el-table :data="drafts" v-loading="loading" stripe empty-text="还没有稿件">
      <el-table-column label="稿件" min-width="260">
        <template #default="{ row }">
          <div class="cell-title">{{ row.title }}</div>
          <div class="cell-sub">
            版本 v{{ row.currentRevision }}
            <span v-if="row.approvedRevision"> · 已通过 v{{ row.approvedRevision }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTypes[row.status] ?? 'info'">{{ statusLabels[row.status] ?? row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="图片" width="90">
        <template #default="{ row }">
          {{ row.revisions.find((item: Revision) => item.versionNo === row.currentRevision)?.mediaIds.length ?? 0 }} 张
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="170">
        <template #default="{ row }">
          {{ new Date(row.updatedAt ?? row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300">
        <template #default="{ row }">
          <el-button link type="primary" @click="openVersions(row)">版本</el-button>
          <el-button v-if="canEditPlans && row.status !== 'ARCHIVED'" link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button v-if="canEditPlans && ['DRAFT', 'REJECTED'].includes(row.status)" link type="primary"
                     @click="submit(row)">提交审核</el-button>
          <el-button link type="primary" @click="openHints(row)">审核提示</el-button>
          <el-button v-if="canReview && row.status === 'IN_REVIEW'" link type="success" @click="openReview(row)">审核</el-button>
          <el-button v-if="canEditPlans && row.status !== 'ARCHIVED'" link type="danger" @click="archive(row)">归档</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="editorVisible" :title="editing ? '编辑稿件（保存为新版本）' : '新建稿件'" width="720px" top="6vh">
    <el-form label-width="96px">
      <el-form-item label="标题" required>
        <el-input v-model="form.title" maxlength="120" show-word-limit placeholder="例如 成都开荒保洁怎么选" />
      </el-form-item>
      <el-form-item label="话题">
        <el-input v-model="form.topicsText" placeholder="用逗号分隔，例如 开荒保洁，成都家政" />
      </el-form-item>
      <el-form-item label="描述" required>
        <el-input v-model="form.description" type="textarea" :rows="8" maxlength="4000" show-word-limit />
      </el-form-item>
      <el-form-item label="图片">
        <el-select v-model="form.mediaIds" multiple filterable remote reserve-keyword collapse-tags
                   :remote-method="loadMedia" :loading="mediaLoading" style="width: 100%"
                   placeholder="从已入库的素材里选（输入文件名搜索，最多 18 张）">
          <el-option v-for="asset in media" :key="asset.id" :label="asset.originalName" :value="asset.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="推广区域">
        <el-input v-model="form.promotionArea" maxlength="64" placeholder="例如 成都武侯区" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="editorVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存为新版本' : '创建' }}</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="versionsVisible" :title="versionsTitle" width="720px">
    <div v-for="revision in versions" :key="revision.id" class="revision-card">
      <div class="revision-head">
        <strong>v{{ revision.versionNo }}</strong>
        <span class="cell-sub">{{ new Date(revision.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</span>
        <el-tag v-if="revision.reviews.length" size="small" :type="revision.reviews[0].decision === 'APPROVED' ? 'success' : 'danger'">
          {{ revision.reviews[0].decision === 'APPROVED' ? '已通过' : '已退回' }}
        </el-tag>
      </div>
      <div class="revision-title">{{ revision.title }}</div>
      <div class="cell-sub">话题：{{ revision.topics.join('、') || '无' }} · 图片 {{ revision.mediaIds.length }} 张
        <span v-if="revision.promotionArea"> · 区域 {{ revision.promotionArea }}</span>
      </div>
      <div class="cell-sub">摘要 {{ revision.contentHash.slice(0, 12) }}…</div>
      <div v-if="revision.reviews.length" class="cell-sub">
        审核意见：{{ revision.reviews[0].reason || '—' }}
      </div>
    </div>
  </el-dialog>

  <el-dialog v-model="reviewVisible" title="审核稿件" width="480px">
    <el-form label-width="80px">
      <el-form-item label="结论">
        <el-radio-group v-model="reviewForm.decision">
          <el-radio-button label="APPROVED">通过</el-radio-button>
          <el-radio-button label="REJECTED">退回</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="理由">
        <el-input v-model="reviewForm.reason" maxlength="255" type="textarea" :rows="3"
                  :placeholder="reviewForm.decision === 'REJECTED' ? '退回必须填写理由' : '可选'" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="reviewVisible = false">取消</el-button>
      <el-button type="primary" @click="submitReview">提交审核结论</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="hintsVisible" title="审核辅助提示" width="560px">
    <p class="page-hint">依据企业知识库给出提示，只做提示，不替代人工审核。</p>
    <el-empty v-if="hints.length === 0" description="未发现需要提示的项" />
    <div v-for="hint in hints" :key="hint.code" class="revision-card">
      <div class="revision-head">
        <el-tag size="small" :type="hint.level === 'warning' ? 'danger' : 'info'">{{ hint.code }}</el-tag>
        <span class="cell-sub">{{ hint.field }}</span>
      </div>
      <div class="cell-sub">{{ hint.message }}</div>
    </div>
    <template #footer>
      <el-button @click="hintsVisible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>
