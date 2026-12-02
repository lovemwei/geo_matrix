<script setup lang="ts">
defineOptions({ name: 'KnowledgeView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { canEditPlans, currentProject, session } from '../stores/session'

interface Snapshot {
  fullName?: string | null
  shortName?: string | null
  business?: string | null
  advantages?: string | null
  cases?: string | null
  qualifications?: string | null
  extra?: string | null
  sources?: string | null
}

interface KnowledgeBase {
  id: string
  projectId: string
  name: string
  isDefault: boolean
  currentVersion: number
  status: string
  createdAt: string
  updatedAt: string | null
  latest: Snapshot
}

interface VersionRow {
  versionNo: number
  snapshot: Snapshot
  createdBy: string
  createdAt: string
}

const loading = ref(false)
const saving = ref(false)
const bases = ref<KnowledgeBase[]>([])
const dialogVisible = ref(false)
const editing = ref<KnowledgeBase | null>(null)
const versionsVisible = ref(false)
const versions = ref<VersionRow[]>([])
const versionTitle = ref('')

const form = reactive({
  name: '',
  isDefault: false,
  fullName: '',
  shortName: '',
  business: '',
  advantages: '',
  cases: '',
  qualifications: '',
  extra: '',
  sources: '',
})

const dialogTitle = computed(() => (editing.value ? `编辑《${editing.value.name}》` : '新建知识库'))

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

function fillForm(base: KnowledgeBase | null) {
  editing.value = base
  const latest = base?.latest ?? {}
  form.name = base?.name ?? ''
  form.isDefault = base?.isDefault ?? false
  form.fullName = latest.fullName ?? ''
  form.shortName = latest.shortName ?? ''
  form.business = latest.business ?? ''
  form.advantages = latest.advantages ?? ''
  form.cases = latest.cases ?? ''
  form.qualifications = latest.qualifications ?? ''
  form.extra = latest.extra ?? ''
  form.sources = latest.sources ?? ''
}

function openCreate() {
  fillForm(null)
  dialogVisible.value = true
}

function openEdit(base: KnowledgeBase) {
  fillForm(base)
  dialogVisible.value = true
}

async function refresh() {
  if (!currentProject.value) {
    bases.value = []
    return
  }
  loading.value = true
  try {
    bases.value = await request<KnowledgeBase[]>(`/projects/${currentProject.value.id}/knowledge-bases`, {
      token: session.token,
    })
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch(currentProject, refresh)

function fields() {
  return {
    fullName: form.fullName || null,
    shortName: form.shortName || null,
    business: form.business || null,
    advantages: form.advantages || null,
    cases: form.cases || null,
    qualifications: form.qualifications || null,
    extra: form.extra || null,
    sources: form.sources || null,
  }
}

async function save() {
  if (!currentProject.value) return
  if (!form.name.trim()) {
    ElMessage.warning('知识库名称不能为空')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await request(`/knowledge-bases/${editing.value.id}/versions`, {
        method: 'POST', token: session.token,
        body: { fields: fields(), isDefault: form.isDefault },
      })
      ElMessage.success('已保存为新版本')
    } else {
      await request(`/projects/${currentProject.value.id}/knowledge-bases`, {
        method: 'POST', token: session.token, idempotencyKey: `kb-${crypto.randomUUID()}`,
        body: { name: form.name.trim(), isDefault: form.isDefault, fields: fields() },
      })
      ElMessage.success('知识库已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function setDefault(base: KnowledgeBase) {
  try {
    await request(`/knowledge-bases/${base.id}`, {
      method: 'PATCH', token: session.token, body: { isDefault: true },
    })
    ElMessage.success(`已将《${base.name}》设为默认库`)
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function openVersions(base: KnowledgeBase) {
  try {
    versions.value = await request<VersionRow[]>(`/knowledge-bases/${base.id}/versions`, { token: session.token })
    versionTitle.value = `《${base.name}》版本历史`
    versionsVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function summary(base: KnowledgeBase): string {
  const latest = base.latest ?? {}
  const parts = [latest.fullName, latest.business].filter(Boolean)
  return parts.length ? parts.join(' · ') : '尚未填写资料'
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>企业知识库</h1>
      <p class="page-hint">录入企业全称、简称、主营、优势、真实案例与资质及资料来源；保存即产生新版本，创作任务引用当时的版本。同项目至多一个默认库。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">新建知识库</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon
            title="尚未选择客户项目" description="知识库按客户项目隔离，请先切换项目。" />

  <section v-else class="data-panel">
    <el-table :data="bases" v-loading="loading" stripe empty-text="该项目还没有知识库">
      <el-table-column label="名称" min-width="220">
        <template #default="{ row }">
          <div class="cell-title">
            {{ row.name }}
            <el-tag v-if="row.isDefault" size="small" type="success" effect="light" style="margin-left: 6px">默认库</el-tag>
            <el-tag v-if="row.status === 'ARCHIVED'" size="small" type="info" effect="plain" style="margin-left: 6px">已归档</el-tag>
          </div>
          <div class="cell-sub">{{ summary(row) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="版本" width="90">
        <template #default="{ row }">v{{ row.currentVersion }}</template>
      </el-table-column>
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }">
          {{ new Date(row.updatedAt ?? row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="220">
        <template #default="{ row }">
          <el-button link type="primary" @click="openVersions(row)">版本</el-button>
          <el-button v-if="canEditPlans" link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button v-if="canEditPlans && !row.isDefault" link type="primary" @click="setDefault(row)">设为默认</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="dialogTitle" width="720px" top="6vh">
    <el-form label-width="96px">
      <el-form-item label="知识库名称" required>
        <el-input v-model="form.name" maxlength="128" :disabled="Boolean(editing)" placeholder="例如 主库" />
      </el-form-item>
      <el-form-item label="设为默认">
        <el-switch v-model="form.isDefault" />
        <span class="range-sep">项目内只能有一个默认库</span>
      </el-form-item>
      <el-form-item label="企业全称">
        <el-input v-model="form.fullName" maxlength="255" placeholder="营业执照名称" />
      </el-form-item>
      <el-form-item label="品牌简称">
        <el-input v-model="form.shortName" maxlength="128" placeholder="对外使用的品牌名" />
      </el-form-item>
      <el-form-item label="主营业务">
        <el-input v-model="form.business" maxlength="512" placeholder="例如 保洁、家电清洗" />
      </el-form-item>
      <el-form-item label="企业优势">
        <el-input v-model="form.advantages" type="textarea" :rows="3" maxlength="8000" show-word-limit />
      </el-form-item>
      <el-form-item label="真实案例">
        <el-input v-model="form.cases" type="textarea" :rows="3" maxlength="8000" show-word-limit />
      </el-form-item>
      <el-form-item label="资质证书">
        <el-input v-model="form.qualifications" type="textarea" :rows="2" maxlength="8000" show-word-limit />
      </el-form-item>
      <el-form-item label="补充资料">
        <el-input v-model="form.extra" type="textarea" :rows="2" maxlength="8000" show-word-limit />
      </el-form-item>
      <el-form-item label="资料来源">
        <el-input v-model="form.sources" type="textarea" :rows="2" maxlength="8000" show-word-limit
                  placeholder="官网、门店照片、客户提供的材料等，便于审核核对" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存为新版本' : '创建' }}</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="versionsVisible" :title="versionTitle" width="620px">
    <el-table :data="versions" empty-text="暂无版本">
      <el-table-column label="版本" width="80">
        <template #default="{ row }">v{{ row.versionNo }}</template>
      </el-table-column>
      <el-table-column label="企业全称" min-width="200">
        <template #default="{ row }">{{ row.snapshot.fullName || '—' }}</template>
      </el-table-column>
      <el-table-column label="保存时间" width="180">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>
