<script setup lang="ts">
defineOptions({ name: 'MessagesView' })

import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import {
  loadCapabilities, loadMessages, markMessageRead, replyMessage, syncMessages,
  type AccountCapability, type MessageItem,
} from '../api/delivery'
import { canEditPlans, currentProject, session } from '../stores/session'

const channelLabels: Record<string, string> = {
  DOUYIN: '抖音', XIAOHONGSHU: '小红书', VIDEO_ACCOUNT: '视频号',
}

const loading = ref(false)
const syncing = ref(false)
const replying = ref(false)
const capabilities = ref<AccountCapability[]>([])
const messages = ref<MessageItem[]>([])
const accountFilter = ref('')
const unreadOnly = ref(false)
const replyDrafts = ref<Record<string, string>>({})

const readAccounts = computed(() => capabilities.value.filter((item) => item.readEnabled))
const selectedAccount = computed(() => capabilities.value.find((item) => item.accountId === accountFilter.value))
const canSync = computed(() => Boolean(currentProject.value && selectedAccount.value?.readEnabled))
const unreadTotal = computed(() => capabilities.value.reduce((sum, item) => sum + item.unread, 0))

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function formatTime(iso: string | null): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
}

async function loadAll() {
  if (!currentProject.value) {
    capabilities.value = []
    messages.value = []
    return
  }
  loading.value = true
  try {
    const projectId = currentProject.value.id
    capabilities.value = await loadCapabilities(projectId)
    if (accountFilter.value && !capabilities.value.some((item) => item.accountId === accountFilter.value)) {
      accountFilter.value = ''
    }
    messages.value = await loadMessages(projectId, accountFilter.value, unreadOnly.value)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function sync() {
  if (!currentProject.value || !selectedAccount.value) return
  syncing.value = true
  try {
    const result = await syncMessages(currentProject.value.id, selectedAccount.value.accountId)
    ElMessage.success(`同步完成：拉取 ${result.fetched} 条，新增 ${result.stored} 条`)
    await loadAll()
  } catch (error) {
    ElMessage.error(errorMessage(error))
    await loadAll()
  } finally {
    syncing.value = false
  }
}

async function read(message: MessageItem) {
  if (message.readAt) return
  try {
    await markMessageRead(message.id)
    message.readAt = new Date().toISOString()
    await loadAll()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

async function reply(message: MessageItem) {
  const content = (replyDrafts.value[message.id] ?? '').trim()
  if (!content) {
    ElMessage.warning('请先填写回复内容')
    return
  }
  replying.value = true
  try {
    await replyMessage(message.id, content)
    ElMessage.success('已回复')
    replyDrafts.value[message.id] = ''
    await loadAll()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    replying.value = false
  }
}

/** 未读行加底色，方便一眼扫到待处理。 */
function rowClass({ row }: { row: MessageItem }): string {
  return row.readAt ? '' : 'unread-row'
}

function replyEnabledFor(message: MessageItem): boolean {
  return Boolean(capabilities.value.find((item) => item.accountId === message.accountId)?.replyEnabled)
}

watch([accountFilter, unreadOnly], () => { void loadAll() })
watch(() => currentProject.value?.id, () => { void loadAll() })

onMounted(() => {
  if (!session.operator) return
  void loadAll()
})
</script>

<template>
  <div class="page-title">
    <div>
      <h1>私信聚合</h1>
      <p class="page-hint">
        按账号读取私信并按会话展示；读取与回复是两项独立能力，渠道未开放的能力不会出现在界面上。
        同步只新增，重复拉取同一消息不会重复入库。
      </p>
    </div>
    <div class="page-actions">
      <el-select v-model="accountFilter" size="small" style="width: 180px" placeholder="全部账号" clearable>
        <el-option label="全部账号" value="" />
        <el-option v-for="item in capabilities" :key="item.accountId"
          :label="`${item.displayName}（${channelLabels[item.channel] ?? item.channel}）`" :value="item.accountId" />
      </el-select>
      <el-switch v-model="unreadOnly" active-text="只看未读" />
      <el-button :loading="loading" @click="loadAll">刷新</el-button>
      <el-button v-if="canSync" type="primary" :loading="syncing" @click="sync">
        同步{{ selectedAccount ? `（${selectedAccount.displayName}）` : '' }}
      </el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="私信按客户项目隔离，请先在「客户项目」中切换项目。" />

  <template v-else>
    <el-alert v-if="!readAccounts.length" type="info" :closable="false" show-icon
      title="当前渠道还没有开放私信读取"
      description="在「矩阵账号」完成官方授权、且渠道适配支持私信能力后，这里才会出现同步入口。" />

    <div v-else class="grain-cards">
      <div v-for="item in capabilities" :key="item.accountId" class="grain-card">
        <span class="cell-sub">{{ channelLabels[item.channel] ?? item.channel }} · {{ item.displayName }}</span>
        <strong>{{ item.unread }} 条未读</strong>
        <span class="cell-sub">
          读取 {{ item.readEnabled ? '可用' : '未开放' }} · 回复 {{ item.replyEnabled ? '可用' : '未开放' }}
        </span>
        <span class="cell-sub">最近同步 {{ formatTime(item.lastSyncedAt) }}</span>
        <span v-if="item.lastError" class="preview-warn">{{ item.lastError }}</span>
      </div>
    </div>

    <section class="data-panel">
      <div class="panel-caption">消息（{{ messages.length }} 条，未读合计 {{ unreadTotal }}）</div>
      <el-table :data="messages" v-loading="loading" size="small" empty-text="还没有同步到私信"
        :row-class-name="rowClass">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="message-detail">
              <p class="message-content">{{ row.content }}</p>
              <div class="message-meta">
                <span>会话 {{ row.conversationId }}</span>
                <span>{{ row.direction === 'IN' ? '用户发来' : '本店发出' }}</span>
                <span>已读 {{ formatTime(row.readAt) }}</span>
                <span>已回复 {{ formatTime(row.repliedAt) }}</span>
              </div>
              <div v-if="replyEnabledFor(row) && row.direction === 'IN'" class="message-reply">
                <el-input v-model="replyDrafts[row.id]" type="textarea" :rows="2" maxlength="1000"
                  placeholder="在本页直接回复" />
                <el-button type="primary" size="small" :loading="replying" @click="reply(row)">发送回复</el-button>
              </div>
              <p v-else-if="row.direction === 'IN'" class="cell-sub">
                该渠道未开放私信回复，请到平台官方客户端处理。
              </p>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatTime(row.sentAt) }}</template>
        </el-table-column>
        <el-table-column label="账号" width="160">
          <template #default="{ row }">
            <div class="cell-title">{{ row.accountName }}</div>
            <div class="cell-sub">{{ channelLabels[row.channel] ?? row.channel }}</div>
          </template>
        </el-table-column>
        <el-table-column label="方向" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.direction === 'IN' ? 'warning' : 'success'" effect="plain">
              {{ row.direction === 'IN' ? '收到' : '发出' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="发送人" width="130">
          <template #default="{ row }">{{ row.senderName || '—' }}</template>
        </el-table-column>
        <el-table-column label="内容" min-width="320">
          <template #default="{ row }"><div class="message-preview">{{ row.content }}</div></template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag v-if="!row.readAt" size="small" type="danger" effect="light">未读</el-tag>
            <span v-else class="cell-sub">已读</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button v-if="!row.readAt" link type="primary" @click="read(row)">标记已读</el-button>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </template>
</template>

<style scoped>
.message-detail { display: grid; gap: 10px; padding: 6px 12px 12px; }
.message-content { white-space: pre-wrap; overflow-wrap: anywhere; margin: 0; color: #202f2d; line-height: 1.7; }
.message-meta { display: flex; flex-wrap: wrap; gap: 14px; font-size: 12px; color: #8a9a92; }
.message-reply { display: flex; align-items: flex-end; gap: 10px; }
.message-reply :deep(.el-textarea) { flex: 1; }
.message-preview {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  color: #33443c;
  font-size: 13px;
}
:deep(.unread-row) { background: #fdf7ec; }
</style>
