<script setup lang="ts">
defineOptions({ name: 'MembersView' })
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import type { Member, TenantRole } from '../api/types'
import { loadMembers, session } from '../stores/session'

const loading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const form = reactive({
  username: '',
  displayName: '',
  password: '',
  role: 'OPERATOR' as TenantRole,
})

const roleLabels: Record<TenantRole, string> = {
  ADMIN: '企业管理员',
  OPERATOR: '运营人员',
  REVIEWER: '审核与发布',
}

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  loading.value = true
  try {
    await loadMembers()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  form.username = ''
  form.displayName = ''
  form.password = ''
  form.role = 'OPERATOR'
  dialogVisible.value = true
}

async function create() {
  if (!form.username.trim() || !form.displayName.trim() || form.password.length < 8) {
    ElMessage.warning('用户名与显示名必填，密码至少 8 位')
    return
  }
  saving.value = true
  try {
    await request<Member>(`/tenants/${session.operator?.tenantId}/members`, {
      method: 'POST',
      token: session.token,
      body: {
        username: form.username.trim(),
        displayName: form.displayName.trim(),
        password: form.password,
        role: form.role,
      },
    })
    ElMessage.success('成员已创建')
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>成员管理</h1>
      <p class="page-hint">租户级角色决定可执行的动作：企业管理员管理成员与项目；运营人员在获授项目内维护资料与计划；审核与发布人员负责审核与对账。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button type="primary" @click="openCreate">新增成员</el-button>
    </div>
  </div>

  <section class="data-panel">
    <el-table :data="session.members" v-loading="loading" stripe empty-text="还没有成员">
      <el-table-column prop="displayName" label="显示名" min-width="140" />
      <el-table-column prop="username" label="用户名" min-width="140" />
      <el-table-column label="租户角色" width="150">
        <template #default="{ row }">
          <el-tag effect="plain" size="small">{{ roleLabels[row.role as TenantRole] ?? row.role }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
            {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" title="新增成员" width="520px">
    <el-form label-width="96px">
      <el-form-item label="用户名" required>
        <el-input v-model="form.username" placeholder="登录名，2～64 位字母、数字或 . _ @ -" />
      </el-form-item>
      <el-form-item label="显示名" required>
        <el-input v-model="form.displayName" placeholder="例如 运营甲" />
      </el-form-item>
      <el-form-item label="初始密码" required>
        <el-input v-model="form.password" type="password" show-password placeholder="至少 8 位" />
      </el-form-item>
      <el-form-item label="租户角色">
        <el-select v-model="form.role" style="width: 220px">
          <el-option label="运营人员" value="OPERATOR" />
          <el-option label="审核与发布" value="REVIEWER" />
          <el-option label="企业管理员" value="ADMIN" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="create">创建</el-button>
    </template>
  </el-dialog>
</template>
