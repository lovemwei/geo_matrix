<script setup lang="ts">
defineOptions({ name: 'PromptsView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { canEditPlans, currentProject, session } from '../stores/session'

interface Template {
  id: string
  scope: 'SYSTEM' | 'PROJECT'
  projectId: string | null
  name: string
  type: string
  channel: string
  description: string | null
  currentVersion: number
  status: string
  createdAt: string
  updatedAt: string | null
  body: string
  variables: string[]
}

interface VersionRow {
  versionNo: number
  body: string
  variables: string[]
  createdBy: string
  createdAt: string
}

const typeOptions = [
  { value: '', label: '全部类型' },
  { value: 'TITLE', label: '标题' },
  { value: 'TOPIC', label: '话题' },
  { value: 'DESCRIPTION', label: '描述' },
  { value: 'IMAGE', label: '图片' },
  { value: 'CONTEXT', label: '上下文' },
]
const typeLabels: Record<string, string> = {
  TITLE: '标题', TOPIC: '话题', DESCRIPTION: '描述', IMAGE: '图片', CONTEXT: '上下文',
}
const channelLabels: Record<string, string> = {
  ALL: '全渠道', DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}

const loading = ref(false)
const saving = ref(false)
const templates = ref<Template[]>([])
const typeFilter = ref('')
const dialogVisible = ref(false)
const editing = ref<Template | null>(null)
const drawerVisible = ref(false)
const current = ref<Template | null>(null)
const versions = ref<VersionRow[]>([])

const form = reactive({
  name: '',
  type: 'TITLE',
  channel: 'ALL',
  description: '',
  body: '',
  variablesText: '',
})

const dialogTitle = computed(() => (editing.value ? `《${editing.value.name}》新建版本` : '新建提示词模板'))

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  loading.value = true
  try {
    const params = new URLSearchParams()
    if (currentProject.value) params.set('projectId', currentProject.value.id)
    if (typeFilter.value) params.set('type', typeFilter.value)
    templates.value = await request<Template[]>(`/prompt-templates?${params.toString()}`, { token: session.token })
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch(currentProject, refresh)
watch(typeFilter, refresh)

function openCreate() {
  editing.value = null
  form.name = ''
  form.type = 'TITLE'
  form.channel = 'ALL'
  form.description = ''
  form.body = ''
  form.variablesText = 'brand,business,city'
  dialogVisible.value = true
}

function openVersion(template: Template) {
  editing.value = template
  form.name = template.name
  form.type = template.type
  form.channel = template.channel
  form.description = template.description ?? ''
  form.body = template.body
  form.variablesText = (template.variables ?? []).join(',')
  dialogVisible.value = true
}

function variables(): string[] {
  return form.variablesText.split(/[,，\s]+/u).map((item) => item.trim()).filter(Boolean)
}

async function save() {
  if (!form.body.trim()) {
    ElMessage.warning('模板正文不能为空')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await request(`/prompt-templates/${editing.value.id}/versions`, {
        method: 'POST', token: session.token,
        body: { body: form.body, variables: variables(), name: form.name, description: form.description || null },
      })
      ElMessage.success('已保存为新版本')
    } else {
      if (!currentProject.value) {
        ElMessage.warning('请先选择客户项目')
        return
      }
      await request('/prompt-templates', {
        method: 'POST', token: session.token,
        body: {
          projectId: currentProject.value.id, name: form.name.trim(), type: form.type,
          channel: form.channel, description: form.description || null,
          body: form.body, variables: variables(),
        },
      })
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

async function copyToProject(template: Template) {
  if (!currentProject.value) return
  try {
    await request(`/prompt-templates/${template.id}/copy`, {
      method: 'POST', token: session.token,
      body: { projectId: currentProject.value.id },
    })
    ElMessage.success('已复制为项目模板')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function openDetail(template: Template) {
  current.value = template
  drawerVisible.value = true
  try {
    versions.value = await request<VersionRow[]>(`/prompt-templates/${template.id}/versions`, { token: session.token })
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function archive(template: Template) {
  try {
    await request(`/prompt-templates/${template.id}`, {
      method: 'PATCH', token: session.token, body: { status: 'ARCHIVED' },
    })
    ElMessage.success('模板已归档')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>提示词管理</h1>
      <p class="page-hint">标题、话题、描述、图片、上下文五类模板。系统模板只读，可复制为项目模板后自行维护；每次修改产生新版本，引用保持旧版本可查。</p>
    </div>
    <div class="page-actions">
      <el-select v-model="typeFilter" size="small" style="width: 130px" placeholder="全部类型">
        <el-option v-for="option in typeOptions" :key="option.value" :label="option.label" :value="option.value" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">新建模板</el-button>
    </div>
  </div>

  <section class="data-panel">
    <div class="panel-caption">
      项目：{{ currentProject ? (currentProject.displayName || currentProject.name) : '未选择（只显示系统模板）' }}
    </div>
    <el-table :data="templates" v-loading="loading" stripe empty-text="没有匹配的模板">
      <el-table-column label="名称" min-width="240">
        <template #default="{ row }">
          <div class="cell-title">
            {{ row.name }}
            <el-tag size="small" :type="row.scope === 'SYSTEM' ? 'info' : 'success'" effect="plain"
                    style="margin-left: 6px">{{ row.scope === 'SYSTEM' ? '系统' : '项目' }}</el-tag>
          </div>
          <div class="cell-sub">{{ row.description || '—' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ typeLabels[row.type] ?? row.type }}</template>
      </el-table-column>
      <el-table-column label="渠道" width="100">
        <template #default="{ row }">{{ channelLabels[row.channel] ?? row.channel }}</template>
      </el-table-column>
      <el-table-column label="版本" width="80">
        <template #default="{ row }">v{{ row.currentVersion }}</template>
      </el-table-column>
      <el-table-column label="操作" width="250">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">查看</el-button>
          <template v-if="canEditPlans">
            <el-button v-if="row.scope === 'SYSTEM'" link type="primary" @click="copyToProject(row)">复制到项目</el-button>
            <el-button v-else link type="primary" @click="openVersion(row)">新版本</el-button>
            <el-button v-if="row.scope === 'PROJECT'" link type="danger" @click="archive(row)">归档</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="dialogTitle" width="720px" top="6vh">
    <el-form label-width="96px">
      <el-form-item label="模板名称" required>
        <el-input v-model="form.name" maxlength="128" />
      </el-form-item>
      <el-form-item label="类型">
        <el-select v-model="form.type" style="width: 180px" :disabled="Boolean(editing)">
          <el-option v-for="option in typeOptions.filter((item) => item.value)" :key="option.value"
                     :label="option.label" :value="option.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="适用渠道">
        <el-select v-model="form.channel" style="width: 180px">
          <el-option label="全渠道" value="ALL" />
          <el-option label="抖音" value="DOUYIN" />
          <el-option label="小红书" value="XIAOHONGSHU" />
          <el-option label="视频号" value="VIDEO_ACCOUNT" />
        </el-select>
      </el-form-item>
      <el-form-item label="说明">
        <el-input v-model="form.description" maxlength="255" placeholder="这条模板用于什么场景" />
      </el-form-item>
      <el-form-item label="变量">
        <el-input v-model="form.variablesText" placeholder="brand,business,city,count" />
      </el-form-item>
      <el-form-item label="正文" required>
        <el-input v-model="form.body" type="textarea" :rows="10" maxlength="8000" show-word-limit />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存为新版本' : '创建' }}</el-button>
    </template>
  </el-dialog>

  <el-drawer v-model="drawerVisible" :title="current?.name ?? '模板详情'" size="46%">
    <div class="prompt-detail">
      <div class="cell-sub">
        {{ current?.scope === 'SYSTEM' ? '系统模板（只读）' : '项目模板' }} ·
        {{ typeLabels[current?.type ?? ''] }} · {{ channelLabels[current?.channel ?? ''] }} ·
        v{{ current?.currentVersion }}
      </div>
      <pre class="prompt-body">{{ current?.body }}</pre>
      <div class="cell-sub">变量：{{ (current?.variables ?? []).join('、') || '无' }}</div>
      <h3 style="margin: 18px 0 8px; font-size: 15px">版本历史</h3>
      <el-table :data="versions" size="small">
        <el-table-column label="版本" width="70">
          <template #default="{ row }">v{{ row.versionNo }}</template>
        </el-table-column>
        <el-table-column label="保存时间">
          <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
        </el-table-column>
      </el-table>
    </div>
  </el-drawer>
</template>
