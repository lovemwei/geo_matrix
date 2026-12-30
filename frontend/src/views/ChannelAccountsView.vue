<script setup lang="ts">
defineOptions({ name: 'ChannelAccountsView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import { completeAuthorization, startAuthorization, type ChannelAccount as Account } from '../api/channel'
import { canEditPlans, currentProject, session } from '../stores/session'

interface Group {
  id: string
  projectId: string
  name: string
  version: number
  accountIds: string[]
  createdAt: string
}

interface Quota {
  dailyLimit: number
  used: number
  remaining: number
  quotaDate: string
  timezone: string
}

const channelLabels: Record<string, string> = {
  DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}
const authLabels: Record<string, string> = {
  ACTIVE: '已授权', PENDING: '待验证', EXPIRED: '已过期', REVOKED: '已撤销',
}
const authTypes: Record<string, string> = {
  ACTIVE: 'success', PENDING: 'warning', EXPIRED: 'danger', REVOKED: 'info',
}

const loading = ref(false)
const saving = ref(false)
const accounts = ref<Account[]>([])
const groups = ref<Group[]>([])
const channelFilter = ref('')
const authFilter = ref('')
const groupFilter = ref('')

const dialogVisible = ref(false)
const editing = ref<Account | null>(null)
const form = reactive({
  channel: 'DOUYIN',
  identifier: '',
  displayName: '',
  homeUrl: '',
  dailyLimit: 20,
  authStatus: 'ACTIVE',
  publishEnabled: true,
})

const quotaVisible = ref(false)
const quota = ref<Quota | null>(null)
const quotaTitle = ref('')

const groupsVisible = ref(false)
const groupName = ref('')
const membersGroup = ref<Group | null>(null)
const memberSelection = ref<string[]>([])
const authVisible = ref(false)
const authTarget = ref<Account | null>(null)
const authAuthorizationId = ref('')
const authAuthorizeUrl = ref('')
const authState = ref('')
const authStarting = ref(false)
const authCompleting = ref(false)
const authForm = reactive({ code: '' })

/** 已授权 = 状态为 ACTIVE 且确实持有官方令牌；人工登记账号没有 authProvider。 */
function isAuthorized(account: Account): boolean {
  return account.authStatus === 'ACTIVE' && Boolean(account.authProvider)
}

function formatExpiry(value: string | null): string {
  if (!value) return '无到期时间'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `到期 ${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** 授权到期提醒窗口：与监控通知接口的默认 authWarningDays 保持一致。 */
const EXPIRY_WARNING_DAYS = 7
/** 页面停留时每分钟刷新一次当前时间，剩余天数跨天不会停在旧值。 */
const now = ref(Date.now())
let clockTimer: ReturnType<typeof setInterval> | undefined

interface ExpiryAlert {
  account: Account
  level: 'revoked' | 'expired' | 'expiring'
  days: number | null
}

/**
 * 需要处理的授权：已撤销、已失效一律列入；生效中的只在到期日落入预警窗口时列入。
 * 口径与 GET /monitoring/notifications 的账号提醒一致。
 */
const expiryAlerts = computed<ExpiryAlert[]>(() => {
  const current = now.value
  const alerts: ExpiryAlert[] = []
  for (const account of accounts.value) {
    if (account.authStatus === 'REVOKED') {
      alerts.push({ account, level: 'revoked', days: null })
      continue
    }
    if (account.authStatus !== 'ACTIVE') {
      alerts.push({ account, level: 'expired', days: null })
      continue
    }
    if (!account.authExpiresAt) continue
    const expiresAt = new Date(account.authExpiresAt).getTime()
    if (Number.isNaN(expiresAt)) continue
    const days = Math.ceil((expiresAt - current) / 86_400_000)
    if (days < 0) {
      alerts.push({ account, level: 'expired', days })
    } else if (days <= EXPIRY_WARNING_DAYS) {
      alerts.push({ account, level: 'expiring', days })
    }
  }
  return alerts
})

const expirySummary = computed(() => expiryAlerts.value
  .slice(0, 4)
  .map((alert) => `${alert.account.displayName}（${alertText(alert)}）`)
  .join('、') + (expiryAlerts.value.length > 4 ? ` 等 ${expiryAlerts.value.length} 个` : ''))

function alertText(alert: ExpiryAlert): string {
  if (alert.level === 'revoked') return '已撤销'
  if (alert.level === 'expired') return '已失效'
  return alert.days === 0 ? '今天到期' : `${alert.days} 天后到期`
}

/** 表格里的剩余天数提示：只对持有官方令牌的授权账号展示。 */
function remainingHint(account: Account): string {
  if (!account.authExpiresAt) return ''
  const expiresAt = new Date(account.authExpiresAt).getTime()
  if (Number.isNaN(expiresAt)) return ''
  const days = Math.ceil((expiresAt - now.value) / 86_400_000)
  if (days < 0) return '已过期'
  if (days === 0) return '今天到期'
  return `剩 ${days} 天`
}

function remainingType(account: Account): 'danger' | 'warning' | 'info' {
  if (!account.authExpiresAt) return 'info'
  const expiresAt = new Date(account.authExpiresAt).getTime()
  if (Number.isNaN(expiresAt)) return 'info'
  const days = Math.ceil((expiresAt - now.value) / 86_400_000)
  if (days < 0) return 'danger'
  return days <= EXPIRY_WARNING_DAYS ? 'warning' : 'info'
}

const dialogTitle = computed(() => (editing.value ? `编辑账号《${editing.value.displayName}》` : '登记发布账号'))

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  if (!currentProject.value) {
    accounts.value = []
    groups.value = []
    return
  }
  loading.value = true
  try {
    const query = new URLSearchParams({ projectId: currentProject.value.id })
    if (channelFilter.value) query.set('channel', channelFilter.value)
    if (authFilter.value) query.set('authStatus', authFilter.value)
    if (groupFilter.value) query.set('groupId', groupFilter.value)
    const [accountRows, groupRows] = await Promise.all([
      request<Account[]>(`/channel-accounts?${query.toString()}`, { token: session.token }),
      request<Group[]>(`/account-groups?projectId=${currentProject.value.id}`, { token: session.token }),
    ])
    accounts.value = accountRows
    groups.value = groupRows
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch([currentProject, channelFilter, authFilter, groupFilter], refresh)

function openCreate() {
  editing.value = null
  form.channel = 'DOUYIN'
  form.identifier = ''
  form.displayName = ''
  form.homeUrl = ''
  form.dailyLimit = 20
  form.authStatus = 'ACTIVE'
  form.publishEnabled = true
  dialogVisible.value = true
}

function openEdit(account: Account) {
  editing.value = account
  form.channel = account.channel
  form.identifier = account.accountIdentifier
  form.displayName = account.displayName
  form.homeUrl = account.homeUrl ?? ''
  form.dailyLimit = account.dailyLimit
  form.authStatus = account.authStatus
  form.publishEnabled = account.publishEnabled
  dialogVisible.value = true
}

async function save() {
  if (!currentProject.value) return
  if (!form.displayName.trim() || (!editing.value && !form.identifier.trim())) {
    ElMessage.warning('账号标识与显示名不能为空')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await request(`/channel-accounts/${editing.value.id}`, {
        method: 'PATCH', token: session.token,
        body: {
          displayName: form.displayName.trim(),
          homeUrl: form.homeUrl.trim(),
          publishEnabled: form.publishEnabled,
          dailyLimit: form.dailyLimit,
          authStatus: form.authStatus,
        },
      })
      ElMessage.success('账号已更新')
    } else {
      await request('/channel-accounts/manual', {
        method: 'POST', token: session.token,
        body: {
          projectId: currentProject.value.id, channel: form.channel,
          identifier: form.identifier.trim(), displayName: form.displayName.trim(),
          homeUrl: form.homeUrl.trim() || null, dailyLimit: form.dailyLimit,
        },
      })
      ElMessage.success('账号已登记')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function togglePublish(account: Account, enabled: boolean) {
  try {
    await request(`/channel-accounts/${account.id}`, {
      method: 'PATCH', token: session.token, body: { publishEnabled: enabled },
    })
    ElMessage.success(enabled ? '已开启发布' : '已关闭发布')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function revoke(account: Account) {
  try {
    await request(`/channel-accounts/${account.id}/revoke`, {
      method: 'POST', token: session.token, body: {},
    })
    ElMessage.success('授权已撤销，发布开关已关闭')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function startAuth(account: Account) {
  if (!currentProject.value) {
    ElMessage.warning('请先在顶部选择客户项目')
    return
  }
  if (authStarting.value) return
  authTarget.value = account
  authForm.code = ''
  authAuthorizeUrl.value = ''
  authAuthorizationId.value = ''
  authState.value = ''
  authStarting.value = true
  try {
    const result = await startAuthorization(currentProject.value.id, account.id)
    authAuthorizationId.value = result.authorizationId
    authAuthorizeUrl.value = result.authorizeUrl
    authState.value = result.state
    authVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    authStarting.value = false
  }
}

async function completeAuth() {
  if (!authAuthorizationId.value || !authState.value) {
    ElMessage.warning('授权会话已失效，请重新发起授权')
    return
  }
  if (!authForm.code.trim()) {
    ElMessage.warning('请填写授权码')
    return
  }
  if (authCompleting.value) return
  authCompleting.value = true
  try {
    await completeAuthorization(authAuthorizationId.value, authForm.code.trim(), authState.value)
    ElMessage.success('授权完成，账号已激活')
    authVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    authCompleting.value = false
  }
}

async function openQuota(account: Account) {
  try {
    quota.value = await request<Quota>(`/channel-accounts/${account.id}/quota`, { token: session.token })
    quotaTitle.value = `《${account.displayName}》当日额度`
    quotaVisible.value = true
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function openGroups() {
  groupName.value = ''
  membersGroup.value = null
  memberSelection.value = []
  groupsVisible.value = true
}

async function createGroup() {
  if (!currentProject.value || !groupName.value.trim()) {
    ElMessage.warning('请输入分组名称')
    return
  }
  try {
    await request('/account-groups', {
      method: 'POST', token: session.token,
      body: { projectId: currentProject.value.id, name: groupName.value.trim() },
    })
    ElMessage.success('分组已创建')
    groupName.value = ''
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function editMembers(group: Group) {
  membersGroup.value = group
  memberSelection.value = [...group.accountIds]
}

async function saveMembers() {
  if (!membersGroup.value) return
  try {
    await request(`/account-groups/${membersGroup.value.id}/members`, {
      method: 'PUT', token: session.token,
      body: { version: membersGroup.value.version, accountIds: memberSelection.value },
    })
    ElMessage.success('成员已更新')
    membersGroup.value = null
    memberSelection.value = []
    await refresh()
  } catch (error) {
    if (error instanceof ApiError && error.code === 'ACCOUNT_GROUP_VERSION_STALE') {
      ElMessage.warning(`${error.message}，已刷新分组`)
      await refresh()
    } else {
      ElMessage.error(errorMessage(error))
    }
  }
}

function groupNameOf(accountId: string): string {
  const group = groups.value.find((item) => item.accountIds.includes(accountId))
  return group ? group.name : '未分组'
}

onMounted(() => {
  refresh()
  clockTimer = setInterval(() => {
    now.value = Date.now()
  }, 60_000)
})
onBeforeUnmount(() => {
  if (clockTimer) clearInterval(clockTimer)
})
</script>

<template>
  <div class="page-title">
    <div>
      <h1>矩阵账号</h1>
      <p class="page-hint">按客户登记发布目标：授权状态、发布开关与当日额度分别管理；人工模式只登记账号标识或主页，无需平台令牌。</p>
    </div>
    <div class="page-actions">
      <el-select v-model="channelFilter" size="small" style="width: 110px" placeholder="全部渠道">
        <el-option label="全部渠道" value="" />
        <el-option label="抖音" value="DOUYIN" />
        <el-option label="小红书" value="XIAOHONGSHU" />
        <el-option label="视频号" value="VIDEO_ACCOUNT" />
      </el-select>
      <el-select v-model="authFilter" size="small" style="width: 120px" placeholder="全部授权">
        <el-option label="全部授权" value="" />
        <el-option label="已授权" value="ACTIVE" />
        <el-option label="待验证" value="PENDING" />
        <el-option label="已过期" value="EXPIRED" />
        <el-option label="已撤销" value="REVOKED" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button @click="openGroups">分组管理</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">登记账号</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <el-alert v-if="currentProject && expiryAlerts.length" type="warning" :closable="false" show-icon
    style="margin-bottom: 12px"
    :title="`${expiryAlerts.length} 个账号的授权需要处理`" :description="expirySummary" />

  <section v-if="currentProject" class="data-panel">
    <el-table :data="accounts" v-loading="loading" stripe empty-text="该项目还没有登记账号">
      <el-table-column label="账号" min-width="240">
        <template #default="{ row }">
          <div class="cell-title">{{ row.displayName }}</div>
          <div class="cell-sub">{{ channelLabels[row.channel] ?? row.channel }} · {{ row.accountIdentifier }}</div>
        </template>
      </el-table-column>
      <el-table-column label="授权" width="150">
        <template #default="{ row }">
          <el-tag size="small" :type="authTypes[row.authStatus] ?? 'info'" effect="light">
            {{ authLabels[row.authStatus] ?? row.authStatus }}
          </el-tag>
          <div v-if="row.authProvider" class="cell-sub">
            {{ row.authProvider }} · {{ formatExpiry(row.authExpiresAt) }}
          </div>
          <el-tag v-if="row.authProvider && remainingHint(row)" size="small" effect="plain"
            style="margin-top: 4px" :type="remainingType(row)">{{ remainingHint(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="发布开关" width="110">
        <template #default="{ row }">
          <el-switch :model-value="row.publishEnabled" :disabled="!canEditPlans"
                     @change="(value: boolean) => togglePublish(row, value)" />
        </template>
      </el-table-column>
      <el-table-column label="每日上限" width="100">
        <template #default="{ row }">{{ row.dailyLimit }}</template>
      </el-table-column>
      <el-table-column label="分组" width="130">
        <template #default="{ row }">{{ groupNameOf(row.id) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="200">
        <template #default="{ row }">
          <el-button link type="primary" @click="openQuota(row)">额度</el-button>
          <el-button v-if="canEditPlans" link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button v-if="canEditPlans && !isAuthorized(row)" link type="success" :loading="authStarting"
                     @click="startAuth(row)">发起授权</el-button>
          <el-button v-if="canEditPlans && row.authStatus !== 'REVOKED'" link type="danger" @click="revoke(row)">撤销</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="dialogTitle" width="560px">
    <el-form label-width="96px">
      <el-form-item label="渠道">
        <el-select v-model="form.channel" style="width: 180px" :disabled="Boolean(editing)">
          <el-option label="抖音" value="DOUYIN" />
          <el-option label="小红书" value="XIAOHONGSHU" />
          <el-option label="视频号" value="VIDEO_ACCOUNT" />
        </el-select>
      </el-form-item>
      <el-form-item label="账号标识" required>
        <el-input v-model="form.identifier" maxlength="191" :disabled="Boolean(editing)"
                  placeholder="平台账号 ID 或主页地址" />
      </el-form-item>
      <el-form-item label="显示名" required>
        <el-input v-model="form.displayName" maxlength="128" />
      </el-form-item>
      <el-form-item label="主页地址">
        <el-input v-model="form.homeUrl" maxlength="512" placeholder="可选" />
      </el-form-item>
      <el-form-item label="每日上限">
        <el-input-number v-model="form.dailyLimit" :min="1" :max="1000" />
        <span class="range-sep">条。按租户时区每日重置，不结转。</span>
      </el-form-item>
      <template v-if="editing">
        <el-form-item label="授权状态">
          <el-select v-model="form.authStatus" style="width: 180px">
            <el-option label="已授权" value="ACTIVE" />
            <el-option label="待验证" value="PENDING" />
            <el-option label="已过期" value="EXPIRED" />
            <el-option label="已撤销" value="REVOKED" />
          </el-select>
        </el-form-item>
        <el-form-item label="发布开关">
          <el-switch v-model="form.publishEnabled" />
        </el-form-item>
      </template>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存' : '登记' }}</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="quotaVisible" :title="quotaTitle" width="420px">
    <div v-if="quota" class="quote-box">
      <span>每日上限 <strong>{{ quota.dailyLimit }}</strong> 条</span>
      <span class="cell-sub">已用 {{ quota.used }} · 剩余 {{ quota.remaining }} · 计量日 {{ quota.quotaDate }}（{{ quota.timezone }}）</span>
    </div>
  </el-dialog>

  <el-dialog v-model="authVisible" title="官方授权" width="560px">
    <div v-if="authTarget" class="cell-sub">为《{{ authTarget.displayName }}》发起官方授权，请在平台完成授权后填入授权码。</div>
    <el-form label-width="96px">
      <el-form-item label="授权地址">
        <el-input v-model="authAuthorizeUrl" readonly type="textarea" :rows="2" />
      </el-form-item>
      <el-form-item label="授权码">
        <el-input v-model="authForm.code" maxlength="256" placeholder="平台授权后返回的授权码" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="authVisible = false">取消</el-button>
      <el-button type="primary" :loading="authCompleting" @click="completeAuth">完成授权</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="groupsVisible" title="账号分组" width="620px">
    <div class="group-create">
      <el-input v-model="groupName" maxlength="64" placeholder="新分组名称，例如 主力账号" />
      <el-button type="primary" @click="createGroup">新建分组</el-button>
    </div>
    <el-table :data="groups" size="small" empty-text="还没有分组">
      <el-table-column prop="name" label="分组" min-width="140" />
      <el-table-column label="成员" width="90">
        <template #default="{ row }">{{ row.accountIds.length }}</template>
      </el-table-column>
      <el-table-column label="版本" width="80">
        <template #default="{ row }">v{{ row.version }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button link type="primary" @click="editMembers(row)">成员</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="membersGroup" class="member-editor">
      <div class="cell-sub">编辑《{{ membersGroup.name }}》成员（当前版本 v{{ membersGroup.version }}）</div>
      <el-select v-model="memberSelection" multiple collapse-tags style="width: 100%" placeholder="选择账号">
        <el-option v-for="account in accounts" :key="account.id"
                   :label="`${account.displayName}（${channelLabels[account.channel] ?? account.channel}）`"
                   :value="account.id" />
      </el-select>
      <div class="page-actions">
        <el-button size="small" @click="membersGroup = null">取消</el-button>
        <el-button size="small" type="primary" @click="saveMembers">保存成员</el-button>
      </div>
    </div>
  </el-dialog>
</template>
