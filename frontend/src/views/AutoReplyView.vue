<script setup lang="ts">
defineOptions({ name: 'AutoReplyView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../api/http'
import {
  createRule, deleteRule, loadCapabilities, loadReplyLogs, loadRules, updateRule,
  type AccountCapability, type ReplyLogItem, type RuleItem,
} from '../api/delivery'
import { canEditPlans, currentProject } from '../stores/session'

const loading = ref(false)
const saving = ref(false)
const rules = ref<RuleItem[]>([])
const logs = ref<ReplyLogItem[]>([])
const accounts = ref<AccountCapability[]>([])
const dialogVisible = ref(false)
const editing = ref<RuleItem | null>(null)

const form = reactive({
  accountId: '',
  matchType: 'KEYWORD' as 'KEYWORD' | 'DEFAULT',
  keywordText: '',
  replyText: '',
  enabled: true,
  priority: 100,
})

const logStatus: Record<string, { label: string; type: 'success' | 'danger' | 'info' | 'warning' }> = {
  SENT: { label: '已回复', type: 'success' },
  FAILED: { label: '失败', type: 'danger' },
  SKIPPED: { label: '跳过', type: 'info' },
  PROCESSING: { label: '处理中', type: 'warning' },
}

const canEdit = computed(() => canEditPlans.value && Boolean(currentProject.value))

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function formatTime(iso: string | null): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
}

function accountLabel(accountId: string | null): string {
  if (!accountId) return '全部账号'
  return accounts.value.find((item) => item.accountId === accountId)?.displayName ?? accountId
}

async function refresh() {
  if (!currentProject.value) {
    rules.value = []
    logs.value = []
    accounts.value = []
    return
  }
  loading.value = true
  try {
    const projectId = currentProject.value.id
    const [ruleRows, logRows, capabilityRows] = await Promise.all([
      loadRules(projectId),
      loadReplyLogs(projectId),
      loadCapabilities(projectId),
    ])
    rules.value = ruleRows
    logs.value = logRows
    accounts.value = capabilityRows
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.accountId = ''
  form.matchType = 'KEYWORD'
  form.keywordText = ''
  form.replyText = ''
  form.enabled = true
  form.priority = 100
  dialogVisible.value = true
}

function openEdit(rule: RuleItem) {
  editing.value = rule
  form.accountId = rule.accountId ?? ''
  form.matchType = rule.matchType
  form.keywordText = rule.keywords.join('、')
  form.replyText = rule.replyText
  form.enabled = rule.enabled
  form.priority = rule.priority
  dialogVisible.value = true
}

function parseKeywords(): string[] {
  return form.keywordText
    .split(/[,，、\s]+/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

async function save() {
  if (!currentProject.value) return
  const keywords = parseKeywords()
  if (form.matchType === 'KEYWORD' && keywords.length === 0) {
    ElMessage.warning('关键词规则至少需要 1 个关键词')
    return
  }
  if (!form.replyText.trim()) {
    ElMessage.warning('请填写回复文案')
    return
  }
  saving.value = true
  try {
    const payload = {
      accountId: form.accountId || null,
      matchType: form.matchType,
      keywords: form.matchType === 'KEYWORD' ? keywords : [],
      replyText: form.replyText.trim(),
      enabled: form.enabled,
      priority: form.priority,
    }
    if (editing.value) {
      await updateRule(editing.value.id, payload)
      ElMessage.success('规则已更新')
    } else {
      await createRule({ ...payload, projectId: currentProject.value.id })
      ElMessage.success('规则已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function toggle(rule: RuleItem) {
  try {
    await updateRule(rule.id, {
      matchType: rule.matchType,
      keywords: rule.keywords,
      replyText: rule.replyText,
      enabled: !rule.enabled,
      priority: rule.priority,
      accountId: rule.accountId,
    })
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function remove(rule: RuleItem) {
  try {
    await ElMessageBox.confirm(`删除规则《${rule.replyText.slice(0, 20)}》？已处理的日志会保留。`, '删除自动回复规则',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch {
    return
  }
  try {
    await deleteRule(rule.id)
    ElMessage.success('已删除')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

watch(() => currentProject.value?.id, () => { void refresh() })
onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>自动回复</h1>
      <p class="page-hint">
        关键词命中优先于默认回复，账号专属规则优先于项目级规则；同一层按优先级从小到大匹配。
        Worker 每轮只处理未回复过的新私信，一条消息只回一次，渠道未开放回复能力时记为跳过。
      </p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEdit" type="primary" @click="openCreate">新建规则</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="自动回复按客户项目配置，请先在「客户项目」中切换项目。" />

  <template v-else>
    <section class="data-panel">
      <div class="panel-caption">规则（{{ rules.length }} 条，停用的规则不参与匹配）</div>
      <el-table :data="rules" v-loading="loading" size="small" empty-text="还没有规则，新建一条关键词规则开始">
        <el-table-column label="匹配" width="130">
          <template #default="{ row }">
            <el-tag size="small" :type="row.matchType === 'DEFAULT' ? 'info' : 'success'" effect="plain">
              {{ row.matchType === 'DEFAULT' ? '默认回复' : '关键词' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="关键词" min-width="180">
          <template #default="{ row }">
            <span v-if="row.keywords.length">{{ row.keywords.join('、') }}</span>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="回复文案" min-width="260">
          <template #default="{ row }"><div class="rule-text">{{ row.replyText }}</div></template>
        </el-table-column>
        <el-table-column label="范围" width="140">
          <template #default="{ row }">{{ accountLabel(row.accountId) }}</template>
        </el-table-column>
        <el-table-column label="优先级" width="90">
          <template #default="{ row }">{{ row.priority }}</template>
        </el-table-column>
        <el-table-column label="启用" width="90">
          <template #default="{ row }">
            <el-switch :model-value="row.enabled" :disabled="!canEdit" @change="toggle(row)" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button v-if="canEdit" link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEdit" link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <section class="data-panel rule-logs">
      <div class="panel-caption">最近回复记录（{{ logs.length }} 条）</div>
      <el-table :data="logs" v-loading="loading" size="small" empty-text="还没有处理记录">
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="账号" width="150">
          <template #default="{ row }">{{ accountLabel(row.accountId) }}</template>
        </el-table-column>
        <el-table-column label="结果" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="logStatus[row.status]?.type ?? 'info'">
              {{ logStatus[row.status]?.label ?? row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="回复文案" min-width="260">
          <template #default="{ row }">
            <div class="rule-text">{{ row.replyText || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }"><span class="cell-sub">{{ row.error || '—' }}</span></template>
        </el-table-column>
      </el-table>
    </section>
  </template>

  <el-dialog v-model="dialogVisible" :title="editing ? '编辑自动回复规则' : '新建自动回复规则'" width="580px">
    <el-form label-width="96px">
      <el-form-item label="匹配方式">
        <el-radio-group v-model="form.matchType">
          <el-radio-button label="KEYWORD">关键词</el-radio-button>
          <el-radio-button label="DEFAULT">默认回复</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.matchType === 'KEYWORD'" label="关键词" required>
        <el-input v-model="form.keywordText" maxlength="200" placeholder="用顿号或逗号分隔，例如：价格、收费、多少钱" />
      </el-form-item>
      <el-form-item label="回复文案" required>
        <el-input v-model="form.replyText" type="textarea" :rows="4" maxlength="1000" show-word-limit />
      </el-form-item>
      <el-form-item label="账号范围">
        <el-select v-model="form.accountId" clearable placeholder="项目内全部账号">
          <el-option label="全部账号" value="" />
          <el-option v-for="item in accounts" :key="item.accountId" :label="item.displayName" :value="item.accountId" />
        </el-select>
      </el-form-item>
      <el-form-item label="优先级">
        <el-input-number v-model="form.priority" :min="0" :max="1000" />
        <span class="range-sep">数值小的先匹配</span>
      </el-form-item>
      <el-form-item label="启用">
        <el-switch v-model="form.enabled" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.rule-text {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  color: #33443c;
  font-size: 13px;
}
.rule-logs { margin-top: 14px; }
</style>
