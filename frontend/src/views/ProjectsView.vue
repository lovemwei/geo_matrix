<script setup lang="ts">
defineOptions({ name: 'ProjectsView' })
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import type { Project, ProjectRole } from '../api/types'
import { request } from '../api/http'
import { isAdmin, loadMembers, loadProjects, session, switchProject } from '../stores/session'

const loading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const editing = ref<Project | null>(null)

const form = reactive({
  name: '',
  displayName: '',
  status: 'ACTIVE',
  roles: {} as Record<string, ProjectRole | undefined>,
})

const title = computed(() => (editing.value ? '编辑客户项目' : '新建客户项目'))
const projects = computed(() => session.projects)

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? error.message : '请求失败，请稍后重试'
}

async function refresh() {
  loading.value = true
  try {
    await loadProjects()
    if (isAdmin.value) await loadMembers()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.name = ''
  form.displayName = ''
  form.status = 'ACTIVE'
  form.roles = {}
  dialogVisible.value = true
}

function openEdit(project: Project) {
  editing.value = project
  form.name = project.name
  form.displayName = project.displayName ?? ''
  form.status = project.status
  form.roles = {}
  for (const member of project.members) {
    form.roles[member.memberId] = member.role
  }
  dialogVisible.value = true
}

function toggleMember(memberId: string, checked: boolean) {
  if (checked) {
    form.roles[memberId] = form.roles[memberId] ?? 'OPERATOR'
  } else {
    delete form.roles[memberId]
  }
}

function memberPayload() {
  return Object.entries(form.roles)
    .filter(([, role]) => Boolean(role))
    .map(([memberId, role]) => ({ memberId, role }))
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('客户名称不能为空')
    return
  }
  saving.value = true
  try {
    const body = {
      name: form.name.trim(),
      displayName: form.displayName.trim() || null,
      members: memberPayload(),
    }
    if (editing.value) {
      await request<Project>(`/projects/${editing.value.id}`, { method: 'PATCH', token: session.token, body })
      // 成员变更走独立接口：服务端校验成员同租户归属
      await request<Project>(`/projects/${editing.value.id}/members`, {
        method: 'PUT', token: session.token, body: { members: memberPayload() },
      })
      ElMessage.success('项目已更新')
    } else {
      await request<Project>('/projects', { method: 'POST', token: session.token, body })
      ElMessage.success('项目已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

function activate(project: Project) {
  switchProject(project.id)
  ElMessage.success(`已切换到「${project.displayName || project.name}」`)
}

function memberSummary(project: Project) {
  if (!project.members.length) return '未分配成员'
  return project.members
    .map((member) => `${member.displayName}（${member.role === 'OPERATOR' ? '运营' : '审核'}）`)
    .join('、')
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>客户项目</h1>
      <p class="page-hint">项目是运营边界：账号、素材、稿件与计划都归属某个客户项目。切换项目后各页面只显示该项目数据。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="isAdmin" type="primary" @click="openCreate">新建客户项目</el-button>
    </div>
  </div>

  <section class="data-panel">
    <el-table :data="projects" v-loading="loading" empty-text="还没有可访问的客户项目" stripe>
      <el-table-column label="客户" min-width="180">
        <template #default="{ row }">
          <div class="cell-title">{{ row.displayName || row.name }}</div>
          <div class="cell-sub">{{ row.name }}</div>
        </template>
      </el-table-column>
      <el-table-column label="成员分工" min-width="260">
        <template #default="{ row }">
          <span class="cell-sub">{{ memberSummary(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light" size="small">
            {{ row.status === 'ACTIVE' ? '进行中' : '已归档' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="当前" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.id === session.currentProjectId" type="primary" size="small">当前</el-tag>
          <el-button v-else link type="primary" @click="activate(row)">切换</el-button>
        </template>
      </el-table-column>
      <el-table-column v-if="isAdmin" label="操作" width="120">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="title" width="620px">
    <el-form label-width="96px">
      <el-form-item label="客户名称" required>
        <el-input v-model="form.name" maxlength="128" placeholder="同租户内不可重名，例如 客户甲" />
      </el-form-item>
      <el-form-item label="显示简称">
        <el-input v-model="form.displayName" maxlength="128" placeholder="用于列表与排期任务名" />
      </el-form-item>
      <el-form-item v-if="editing" label="项目状态">
        <el-select v-model="form.status" style="width: 200px">
          <el-option label="进行中" value="ACTIVE" />
          <el-option label="已归档" value="ARCHIVED" />
        </el-select>
      </el-form-item>
      <el-form-item label="项目成员">
        <div class="member-picker">
          <div v-for="member in session.members" :key="member.id" class="member-row">
            <el-checkbox
              :model-value="Boolean(form.roles[member.id])"
              @change="(checked: boolean) => toggleMember(member.id, checked)"
            >
              {{ member.displayName }} <span class="cell-sub">{{ member.username }}</span>
            </el-checkbox>
            <el-select
              v-if="form.roles[member.id]"
              v-model="form.roles[member.id]"
              size="small"
              style="width: 116px"
            >
              <el-option label="运营" value="OPERATOR" />
              <el-option label="审核与发布" value="REVIEWER" />
            </el-select>
          </div>
          <p v-if="!session.members.length" class="cell-sub">请先在「成员管理」创建租户成员。</p>
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>
