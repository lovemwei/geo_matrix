<script setup lang="ts">
defineOptions({ name: 'ExecutorsView' })

import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError, request } from '../api/http'
import {
  issuePairCode, listExecutors, revokeExecutor, updateExecutorGrants, type ExecutorDevice,
} from '../api/executors'
import { canEditPlans, currentProject, session } from '../stores/session'

interface Account {
  id: string
  displayName: string
  channel: string
  accountIdentifier: string
}

const channelLabels: Record<string, string> = {
  DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}

const loading = ref(false)
const devices = ref<ExecutorDevice[]>([])
const accounts = ref<Account[]>([])

const pairVisible = ref(false)
const pairSaving = ref(false)
const pairAccountIds = ref<string[]>([])
const pairResult = ref<{ code: string; expiresAt: string; accountIds: string[] } | null>(null)

const grantsVisible = ref(false)
const grantsSaving = ref(false)
const grantsTarget = ref<ExecutorDevice | null>(null)
const grantsAccountIds = ref<string[]>([])

const onlineCount = computed(() => devices.value.filter((device) => device.online && device.status === 'ACTIVE').length)

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function formatTime(value: string | null): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

function accountLabel(account: Account): string {
  return `${account.displayName}（${channelLabels[account.channel] ?? account.channel}）`
}

async function refresh() {
  if (!currentProject.value) {
    devices.value = []
    accounts.value = []
    return
  }
  const projectId = currentProject.value.id
  loading.value = true
  try {
    const [deviceRows, accountRows] = await Promise.all([
      listExecutors(projectId),
      request<Account[]>(`/channel-accounts?projectId=${projectId}&status=ACTIVE`, { token: session.token }),
    ])
    if (currentProject.value?.id !== projectId) return
    devices.value = deviceRows
    accounts.value = accountRows
  } catch (error) {
    if (currentProject.value?.id === projectId) ElMessage.error(errorMessage(error))
  } finally {
    if (currentProject.value?.id === projectId) loading.value = false
  }
}

watch(() => currentProject.value?.id, refresh)

function openPair() {
  pairAccountIds.value = accounts.value.map((account) => account.id)
  pairResult.value = null
  pairVisible.value = true
}

async function submitPair() {
  if (!currentProject.value) return
  if (pairAccountIds.value.length === 0) {
    ElMessage.warning('至少选择一个账号')
    return
  }
  pairSaving.value = true
  try {
    pairResult.value = await issuePairCode(currentProject.value.id, pairAccountIds.value)
    ElMessage.success('配对码已签发，15 分钟内有效')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    pairSaving.value = false
  }
}

async function copyPairCode() {
  if (!pairResult.value) return
  try {
    await navigator.clipboard.writeText(pairResult.value.code)
    ElMessage.success('配对码已复制')
  } catch {
    ElMessage.warning('浏览器未授权剪贴板，请手动抄录')
  }
}

function openGrants(device: ExecutorDevice) {
  grantsTarget.value = device
  grantsAccountIds.value = device.grants.filter((grant) => grant.status === 'ACTIVE').map((grant) => grant.accountId)
  grantsVisible.value = true
}

async function submitGrants() {
  if (!grantsTarget.value) return
  grantsSaving.value = true
  try {
    await updateExecutorGrants(grantsTarget.value.id, grantsAccountIds.value)
    ElMessage.success('账号授权范围已更新')
    grantsVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    grantsSaving.value = false
  }
}

async function revoke(device: ExecutorDevice) {
  try {
    await ElMessageBox.confirm(
      `撤销后「${device.name}」立即停止认领与发送许可，需要重新配对才能继续执行。`,
      '撤销执行终端', { type: 'warning', confirmButtonText: '撤销', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await revokeExecutor(device.id)
    ElMessage.success('设备已撤销')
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
      <h1>执行终端</h1>
      <p class="page-hint">
        终端只使用设备凭据认领本项目已授权账号的发布项；配对码 15 分钟内有效、只能使用一次，设备凭据只在配对时返回。
        在线 {{ onlineCount }} / {{ devices.length }} 台。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" :disabled="accounts.length === 0"
                 @click="openPair">签发配对码</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <el-table :data="devices" v-loading="loading" stripe empty-text="该项目还没有配对执行终端">
      <el-table-column label="设备" min-width="220">
        <template #default="{ row }">
          <div class="cell-title">{{ row.name }}</div>
          <div class="cell-sub">{{ row.platform }} · 版本 {{ row.version || '未上报' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <el-tag v-if="row.status === 'REVOKED'" size="small" type="info" effect="light">已撤销</el-tag>
          <el-tag v-else-if="row.online" size="small" type="success" effect="light">在线</el-tag>
          <el-tag v-else size="small" type="warning" effect="light">离线</el-tag>
          <div class="cell-sub">心跳 {{ formatTime(row.lastHeartbeatAt) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="授权账号" min-width="240">
        <template #default="{ row }">
          <template v-if="row.grants.filter((grant: { status: string }) => grant.status === 'ACTIVE').length">
            <el-tag v-for="grant in row.grants.filter((item: { status: string }) => item.status === 'ACTIVE')"
                    :key="grant.accountId" size="small" effect="plain" style="margin: 0 4px 4px 0">
              {{ grant.accountName }}
            </el-tag>
          </template>
          <span v-else class="cell-sub">未授权任何账号</span>
        </template>
      </el-table-column>
      <el-table-column label="最近错误" min-width="200">
        <template #default="{ row }">
          <span class="cell-sub">{{ row.lastError || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="180">
        <template #default="{ row }">
          <el-button v-if="canEditPlans && row.status === 'ACTIVE'" link type="primary"
                     @click="openGrants(row)">授权范围</el-button>
          <el-button v-if="canEditPlans && row.status === 'ACTIVE'" link type="danger"
                     @click="revoke(row)">撤销</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="pairVisible" title="签发配对码" width="560px">
    <el-form label-width="96px">
      <el-form-item label="账号范围" required>
        <el-select v-model="pairAccountIds" multiple collapse-tags collapse-tags-tooltip
                   style="width: 100%" placeholder="设备可认领哪些账号的发布项">
          <el-option v-for="account in accounts" :key="account.id" :label="accountLabel(account)" :value="account.id" />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert type="info" :closable="false" show-icon
              title="配对码只显示一次，15 分钟内有效；设备在终端里用它换取设备凭据。" />
    <div v-if="pairResult" class="pair-result">
      <div class="pair-code">{{ pairResult.code }}</div>
      <div class="cell-sub">有效期至 {{ formatTime(pairResult.expiresAt) }}</div>
      <el-button size="small" @click="copyPairCode">复制配对码</el-button>
    </div>
    <template #footer>
      <el-button @click="pairVisible = false">关闭</el-button>
      <el-button type="primary" :loading="pairSaving" @click="submitPair">
        {{ pairResult ? '重新签发' : '签发' }}
      </el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="grantsVisible" :title="`授权范围 · ${grantsTarget?.name ?? ''}`" width="560px">
    <el-form label-width="96px">
      <el-form-item label="账号范围">
        <el-select v-model="grantsAccountIds" multiple collapse-tags collapse-tags-tooltip
                   style="width: 100%" placeholder="未选择表示不授权任何账号">
          <el-option v-for="account in accounts" :key="account.id" :label="accountLabel(account)" :value="account.id" />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert type="info" :closable="false" show-icon
              title="缩小范围立即生效；已认领的任务不受影响，回传仍会写入记录。" />
    <template #footer>
      <el-button @click="grantsVisible = false">取消</el-button>
      <el-button type="primary" :loading="grantsSaving" @click="submitGrants">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pair-result {
  margin-top: 16px;
  padding: 12px 16px;
  border-radius: 8px;
  background: var(--el-fill-color-light);
  display: grid;
  gap: 8px;
  justify-items: start;
}

.pair-code {
  font-family: 'JetBrains Mono', 'Cascadia Code', monospace;
  font-size: 26px;
  letter-spacing: 4px;
}
</style>
