<script setup lang="ts">
defineOptions({ name: 'TemplateImageView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Plus } from '@element-plus/icons-vue'
import { ApiError, request } from '../api/http'
import { apiBaseUrl } from '../config'
import { currentProject, session } from '../stores/session'

interface Slot {
  field: string
  x: number
  y: number
  width: number
  fontSize: number
  color: string
  align: string
  weight: string
  maxLines: number
  lineSpacing: number
}

interface Layout {
  background: string
  slots: Slot[]
}

interface Template {
  id: string
  projectId: string
  name: string
  width: number
  height: number
  status: string
  revision: number
  layout: Layout
  createdAt: string
  updatedAt: string
}

interface Group {
  id: string
  name: string
}

interface RenderedAsset {
  id: string
  projectId: string
  groupId: string | null
  source: string
  originalName: string
  contentType: string
  width: number | null
  height: number | null
  status: string
  createdAt: string
  previewUrl?: string
}

const templates = ref<Template[]>([])
const groups = ref<Group[]>([])
const loading = ref(false)
const saving = ref(false)
const rendering = ref(false)
const selectedId = ref('')
const dialogVisible = ref(false)
const editingId = ref('')
const results = ref<RenderedAsset[]>([])

const form = reactive({
  name: '',
  width: 800,
  height: 800,
  background: '#23694F',
  slots: [] as Slot[],
})

const renderForm = reactive({
  title: '本地疏通管道怎么选？先看这 3 个细节',
  description: '持证上岗、明码标价，先沟通需求再上门，服务流程一次讲清。',
  brand: '示例品牌',
  mode: 'single' as 'single' | 'batch',
  titles: '',
  count: 1,
  groupId: '',
})

const selected = computed(() => templates.value.find((item) => item.id === selectedId.value) ?? null)
const slotFields = [
  { label: '标题', value: 'TITLE' },
  { label: '描述', value: 'DESCRIPTION' },
  { label: '品牌名', value: 'BRAND' },
]
const alignOptions = [
  { label: '左对齐', value: 'LEFT' },
  { label: '居中', value: 'CENTER' },
  { label: '右对齐', value: 'RIGHT' },
]
const weightOptions = [
  { label: '常规', value: 'NORMAL' },
  { label: '加粗', value: 'BOLD' },
]
const statusLabels: Record<string, string> = { ACTIVE: '可用', ARCHIVED: '已归档' }

function defaultSlots(): Slot[] {
  return [
    { field: 'TITLE', x: 0.08, y: 0.12, width: 0.84, fontSize: 64, color: '#FFFFFF', align: 'LEFT', weight: 'BOLD', maxLines: 3, lineSpacing: 1.25 },
    { field: 'DESCRIPTION', x: 0.08, y: 0.52, width: 0.84, fontSize: 26, color: '#E6F2EC', align: 'LEFT', weight: 'NORMAL', maxLines: 4, lineSpacing: 1.4 },
    { field: 'BRAND', x: 0.08, y: 0.9, width: 0.84, fontSize: 22, color: '#FFFFFF', align: 'LEFT', weight: 'NORMAL', maxLines: 1, lineSpacing: 1.2 },
  ]
}

/** 幂等键：同一次提交被重发时服务端返回原结果。 */
function newIdempotencyKey(): string {
  const cryptoApi = globalThis.crypto
  if (cryptoApi?.randomUUID) return cryptoApi.randomUUID()
  return 'render-' + Date.now() + '-' + Math.random().toString(16).slice(2)
}

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.hint ? `${error.message}（${error.hint}）` : error.message
  }
  return '请求失败，请稍后重试'
}

function sizeText(width: number, height: number): string {
  return `${width}×${height}`
}

async function refresh() {
  if (!currentProject.value) {
    templates.value = []
    groups.value = []
    return
  }
  loading.value = true
  try {
    const [list, groupList] = await Promise.all([
      request<Template[]>(`/image-templates?projectId=${currentProject.value.id}`, { token: session.token }),
      request<Group[]>(`/media-groups?projectId=${currentProject.value.id}`, { token: session.token }),
    ])
    templates.value = list
    groups.value = groupList
    if (!list.some((item) => item.id === selectedId.value)) {
      selectedId.value = list[0]?.id ?? ''
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = ''
  form.name = ''
  form.width = 800
  form.height = 800
  form.background = '#23694F'
  form.slots = defaultSlots()
  dialogVisible.value = true
}

function openEdit(template: Template) {
  editingId.value = template.id
  form.name = template.name
  form.width = template.width
  form.height = template.height
  form.background = template.layout.background
  form.slots = template.layout.slots.map((slot) => ({ ...slot }))
  dialogVisible.value = true
}

function addSlot() {
  if (form.slots.length >= 6) {
    ElMessage.warning('最多 6 个文本槽位')
    return
  }
  const used = new Set(form.slots.map((slot) => slot.field))
  const next = slotFields.find((item) => !used.has(item.value))
  if (!next) {
    ElMessage.warning('标题、描述、品牌名各只能配置一个槽位')
    return
  }
  form.slots.push({
    field: next.value, x: 0.08, y: 0.1 + form.slots.length * 0.15, width: 0.84, fontSize: 28,
    color: '#FFFFFF', align: 'LEFT', weight: 'NORMAL', maxLines: 2, lineSpacing: 1.3,
  })
}

function removeSlot(index: number) {
  form.slots.splice(index, 1)
}

async function save() {
  if (!currentProject.value) return
  if (!form.name.trim()) {
    ElMessage.warning('请填写模板名称')
    return
  }
  if (form.slots.length === 0) {
    ElMessage.warning('至少配置一个文本槽位')
    return
  }
  const fields = form.slots.map((slot) => slot.field)
  if (new Set(fields).size !== fields.length) {
    ElMessage.warning('同一字段只能配置一个槽位')
    return
  }
  const layout = {
    background: form.background || '#23694F',
    slots: form.slots.map((slot) => ({
      field: slot.field, x: slot.x, y: slot.y, width: slot.width, fontSize: slot.fontSize,
      color: slot.color || '#FFFFFF', align: slot.align, weight: slot.weight,
      maxLines: slot.maxLines, lineSpacing: slot.lineSpacing,
    })),
  }
  saving.value = true
  try {
    if (editingId.value) {
      await request(`/image-templates/${editingId.value}`, {
        method: 'PATCH', token: session.token, body: { name: form.name.trim(), layout },
      })
      ElMessage.success('模板已更新，布局版本已追加')
    } else {
      const created = await request<Template>('/image-templates', {
        method: 'POST', token: session.token,
        body: { projectId: currentProject.value.id, name: form.name.trim(), width: form.width, height: form.height, layout },
      })
      selectedId.value = created.id
      ElMessage.success('模板已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function archive(template: Template) {
  try {
    await request(`/image-templates/${template.id}`, {
      method: 'PATCH', token: session.token, body: { archive: true },
    })
    ElMessage.success('模板已归档')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function restore(template: Template) {
  try {
    await request(`/image-templates/${template.id}`, {
      method: 'PATCH', token: session.token, body: { archive: false },
    })
    ElMessage.success('模板已恢复')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function releaseResults() {
  results.value.forEach((item) => {
    if (item.previewUrl) URL.revokeObjectURL(item.previewUrl)
  })
  results.value = []
}

async function loadPreviews(assets: RenderedAsset[]) {
  const urls = await Promise.all(assets.map(async (asset) => {
    try {
      const response = await fetch(`${apiBaseUrl}/media-assets/${asset.id}/thumbnail`, {
        headers: { Authorization: `Bearer ${session.token}` },
      })
      return response.ok ? URL.createObjectURL(await response.blob()) : undefined
    } catch {
      // 预览失败不影响入库结果
      return undefined
    }
  }))
  // 通过响应式数组回写，避免直接改原始对象导致视图不刷新
  results.value = results.value.map((asset, index) => ({ ...asset, previewUrl: urls[index] }))
}

async function renderTemplate() {
  if (!selected.value) {
    ElMessage.warning('请先选择模板')
    return
  }
  if (selected.value.status === 'ARCHIVED') {
    ElMessage.warning('模板已归档，无法渲染')
    return
  }
  rendering.value = true
  releaseResults()
  try {
    const titles = renderForm.mode === 'batch'
      ? renderForm.titles.split('\n').map((line) => line.trim()).filter(Boolean)
      : undefined
    if (renderForm.mode === 'batch' && (!titles || titles.length === 0)) {
      ElMessage.warning('请填写至少一个标题')
      return
    }
    const assets = await request<RenderedAsset[]>(`/image-templates/${selected.value.id}/render`, {
      method: 'POST',
      token: session.token,
      // 渲染可能超过默认 20 秒；带幂等键，网络层重发不会重复入素材库
      idempotencyKey: newIdempotencyKey(),
      signal: AbortSignal.timeout(180000),
      body: {
        title: renderForm.mode === 'single' ? renderForm.title : undefined,
        description: renderForm.description,
        brand: renderForm.brand,
        titles,
        count: renderForm.mode === 'single' ? renderForm.count : undefined,
        groupId: renderForm.groupId || undefined,
      },
    })
    results.value = assets
    await loadPreviews(assets)
    ElMessage.success(`已生成 ${assets.length} 张图并进入素材库`)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    rendering.value = false
  }
}

watch(currentProject, () => {
  selectedId.value = ''
  releaseResults()
  void refresh()
})
// 切换模板时清掉上一次的渲染结果，避免图和模板对不上
watch(selectedId, () => releaseResults())
onMounted(refresh)
onBeforeUnmount(releaseResults)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>模板制图</h1>
      <p class="page-hint">固定字体与画布、版本化布局：预览与成品使用同一组渲染参数，生成的图片直接进入素材库并自动派生缩略图。单次最多 20 张且总像素不超过 2400 万；当前使用 JDK 逻辑字体，不内嵌商用字体。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button type="primary" @click="openCreate">新建模板</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon
            title="尚未选择客户项目" description="模板按客户项目隔离，请先切换项目。" />

  <div v-else class="template-layout">
    <section class="data-panel">
      <div class="panel-caption">项目模板</div>
      <el-table :data="templates" v-loading="loading" highlight-current-row empty-text="还没有模板"
                @current-change="(row: Template | null) => (selectedId = row?.id ?? '')">
        <el-table-column label="模板" min-width="180">
          <template #default="{ row }">
            <div class="cell-title">{{ row.name }}</div>
            <div class="cell-sub">{{ sizeText(row.width, row.height) }} · 第 {{ row.revision }} 版</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light">
              {{ statusLabels[row.status] ?? row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.status === 'ARCHIVED'" link type="success" @click="restore(row)">恢复</el-button>
            <el-button v-else link type="danger" @click="archive(row)">归档</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <section class="data-panel">
      <div class="panel-caption">
        渲染到素材库
        <span v-if="selected" class="cell-sub" style="margin-left: 8px">
          {{ selected.name }} · {{ sizeText(selected.width, selected.height) }} · 第 {{ selected.revision }} 版
        </span>
      </div>
      <el-form label-width="88px" class="render-form">
        <el-form-item label="标题">
          <el-input v-model="renderForm.title" maxlength="120" :disabled="renderForm.mode === 'batch'"
                    placeholder="一张图对应一个标题" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="renderForm.description" type="textarea" :rows="2" maxlength="600" />
        </el-form-item>
        <el-form-item label="品牌名">
          <el-input v-model="renderForm.brand" maxlength="60" />
        </el-form-item>
        <el-form-item label="生成方式">
          <el-radio-group v-model="renderForm.mode">
            <el-radio-button value="single">同一文案多张</el-radio-button>
            <el-radio-button value="batch">按标题批量</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="renderForm.mode === 'single'" label="数量">
          <el-input-number v-model="renderForm.count" :min="1" :max="10" />
        </el-form-item>
        <el-form-item v-else label="标题清单">
          <el-input v-model="renderForm.titles" type="textarea" :rows="4"
                    placeholder="每行一个标题，最多 20 行" />
        </el-form-item>
        <el-form-item label="输出分组">
          <el-select v-model="renderForm.groupId" clearable placeholder="不分组" style="width: 220px">
            <el-option v-for="group in groups" :key="group.id" :label="group.name" :value="group.id" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="rendering" :disabled="!selected" @click="renderTemplate">
            渲染到素材库
          </el-button>
        </el-form-item>
      </el-form>

      <div v-if="results.length" class="render-results">
        <div v-for="asset in results" :key="asset.id" class="render-card">
          <img v-if="asset.previewUrl" :src="asset.previewUrl" :alt="asset.originalName" />
          <div class="cell-sub">{{ asset.width }}×{{ asset.height }} · {{ asset.originalName }}</div>
        </div>
      </div>
    </section>
  </div>

  <el-dialog v-model="dialogVisible" :title="editingId ? '编辑模板布局' : '新建模板'" width="760px">
    <el-form label-width="86px">
      <el-form-item label="模板名称">
        <el-input v-model="form.name" maxlength="64" placeholder="例如 朋友圈方图" />
      </el-form-item>
      <el-form-item label="画布尺寸">
        <el-input-number v-model="form.width" :min="200" :max="2048" :step="100" :disabled="Boolean(editingId)" />
        <span style="margin: 0 8px">×</span>
        <el-input-number v-model="form.height" :min="200" :max="2048" :step="100" :disabled="Boolean(editingId)" />
        <span v-if="editingId" class="cell-sub" style="margin-left: 8px">尺寸创建后不可修改</span>
      </el-form-item>
      <el-form-item label="背景色">
        <el-color-picker v-model="form.background" />
        <span class="cell-sub" style="margin-left: 8px">{{ form.background }}</span>
      </el-form-item>
      <el-form-item label="文本槽位">
        <div class="slot-list">
          <div v-for="(slot, index) in form.slots" :key="index" class="slot-row">
            <el-select v-model="slot.field" style="width: 110px">
              <el-option v-for="item in slotFields" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <el-input-number v-model="slot.x" :min="0" :max="0.95" :step="0.02" :precision="2" controls-position="right" style="width: 104px" />
            <el-input-number v-model="slot.y" :min="0" :max="0.98" :step="0.02" :precision="2" controls-position="right" style="width: 104px" />
            <el-input-number v-model="slot.width" :min="0.05" :max="1" :step="0.02" :precision="2" controls-position="right" style="width: 104px" />
            <el-input-number v-model="slot.fontSize" :min="8" :max="160" controls-position="right" style="width: 104px" />
            <el-color-picker v-model="slot.color" size="small" />
            <el-select v-model="slot.align" style="width: 100px">
              <el-option v-for="item in alignOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <el-select v-model="slot.weight" style="width: 88px">
              <el-option v-for="item in weightOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <el-input-number v-model="slot.maxLines" :min="1" :max="8" controls-position="right" style="width: 88px" />
            <el-input-number v-model="slot.lineSpacing" :min="1" :max="2.5" :step="0.05" :precision="2" controls-position="right" style="width: 96px" />
            <el-button link type="danger" :icon="Delete" @click="removeSlot(index)" />
          </div>
          <div class="slot-hint">
            x / y / 宽度为相对画布比例（0～1），字号为像素；顺序即绘制顺序。
          </div>
          <el-button :icon="Plus" size="small" @click="addSlot">添加槽位</el-button>
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.template-layout {
  display: grid;
  grid-template-columns: minmax(360px, 1fr) minmax(420px, 1.1fr);
  gap: 12px;
  align-items: start;
}
@media (max-width: 1100px) {
  .template-layout {
    grid-template-columns: 1fr;
  }
}
.render-form {
  padding: 8px 4px 0;
}
.render-results {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 4px 12px;
}
.render-card {
  width: 150px;
  border: 1px solid #dce3de;
  border-radius: 8px;
  padding: 6px;
  background: #fafcfb;
}
.render-card img {
  width: 100%;
  border-radius: 6px;
  display: block;
}
.slot-list {
  width: 100%;
}
.slot-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  flex-wrap: wrap;
}
.slot-hint {
  color: #5c6c65;
  font-size: 12px;
  margin: 4px 0 8px;
}
</style>
