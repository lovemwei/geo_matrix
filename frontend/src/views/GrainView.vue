<script setup lang="ts">
defineOptions({ name: 'GrainView' })

import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import type { LedgerEntry, WalletView } from '../api/creation'
import { isAdmin, session } from '../stores/session'

const loading = ref(false)
const wallet = ref<WalletView>({ available: 0, frozen: 0 })
const ledger = ref<LedgerEntry[]>([])
const grantAmount = ref(100)

const actionLabels: Record<string, string> = {
  RESERVE: '预占', SETTLE: '结算', RELEASE: '退回', GRANT: '充值',
}

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  loading.value = true
  try {
    const [walletView, ledgerRows] = await Promise.all([
      request<WalletView>('/grain-wallet', { token: session.token }),
      request<LedgerEntry[]>('/grain-wallet/ledger?limit=100', { token: session.token }),
    ])
    wallet.value = walletView
    ledger.value = ledgerRows
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function grant() {
  try {
    await request<WalletView>('/grain-wallet/grant', {
      method: 'POST', token: session.token, body: { amount: grantAmount.value },
    })
    ElMessage.success('已充值')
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
      <h1>算粒明细</h1>
      <p class="page-hint">平衡口径：可用 + 冻结 = 充值 - 已结算。流水按业务键追加写，同一请求重复回调不会重复扣费。</p>
    </div>
    <div class="page-actions">
      <el-button :loading="loading" @click="refresh">刷新</el-button>
    </div>
  </div>

  <div class="grain-cards">
    <div class="grain-card">
      <span class="cell-sub">可用算粒</span>
      <strong>{{ wallet.available }}</strong>
    </div>
    <div class="grain-card">
      <span class="cell-sub">冻结算粒</span>
      <strong>{{ wallet.frozen }}</strong>
    </div>
    <div v-if="isAdmin" class="grain-card grain-grant">
      <span class="cell-sub">开发用充值（仅管理员）</span>
      <div class="grant-row">
        <el-input-number v-model="grantAmount" :min="1" :max="100000" size="small" />
        <el-button size="small" type="primary" @click="grant">充值</el-button>
      </div>
    </div>
  </div>

  <section class="data-panel">
    <el-table :data="ledger" v-loading="loading" size="small" empty-text="还没有流水">
      <el-table-column label="时间" width="170">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
      <el-table-column label="动作" width="90">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ actionLabels[row.action] ?? row.action }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="数量" width="90">
        <template #default="{ row }">{{ row.amount }}</template>
      </el-table-column>
      <el-table-column label="余额（可用/冻结）" width="170">
        <template #default="{ row }">{{ row.availableAfter }} / {{ row.frozenAfter }}</template>
      </el-table-column>
      <el-table-column label="业务键" min-width="240">
        <template #default="{ row }"><span class="cell-sub">{{ row.businessKey }}</span></template>
      </el-table-column>
    </el-table>
  </section>
</template>
