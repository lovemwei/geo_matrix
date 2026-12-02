<script setup lang="ts">
defineOptions({ name: 'CreationHistoryView' })

import { onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import {
  jobTypeLabels, listRequests, requestStatusLabels, retryJob, type CreationRequest,
} from '../api/creation'
import { currentProject } from '../stores/session'

const loading = ref(false)
const statusFilter = ref('')
const requests = ref<CreationRequest[]>([])
const detail = ref<CreationRequest | null>(null)
const drawerVisible = ref(false)

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? error.message : '请求失败，请稍后重试'
}

async function refresh() {
  if (!currentProject.value) {
    requests.value = []
    return
  }
  loading.value = true
  try {
    requests.value = await listRequests(currentProject.value.id, statusFilter.value || undefined)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch(currentProject, refresh)
watch(statusFilter, refresh)

function openDetail(request: CreationRequest) {
  detail.value = request
  drawerVisible.value = true
}

async function retry(jobId: string) {
  try {
    await retryJob(jobId)
    ElMessage.success('已重新排队')
    await refresh()
    drawerVisible.value = false
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function statusType(status: string): string {
  return status === 'SUCCEEDED' ? 'success' : status === 'PARTIAL' ? 'warning'
    : status === 'FAILED' ? 'danger' : 'info'
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>创作历史</h1>
      <p class="page-hint">按类型查看子任务进度、预计与实际扣除；失败的子任务可单独补跑，已入库的序号不会重复生成或重复扣费。</p>
    </div>
    <div class="page-actions">
      <el-select v-model="statusFilter" size="small" style="width: 140px" placeholder="全部状态">
        <el-option label="全部状态" value="" />
        <el-option label="待处理" value="PENDING" />
        <el-option label="生成中" value="RUNNING" />
        <el-option label="全部成功" value="SUCCEEDED" />
        <el-option label="部分成功" value="PARTIAL" />
        <el-option label="失败" value="FAILED" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <el-table :data="requests" v-loading="loading" stripe empty-text="还没有创作记录">
      <el-table-column label="请求" min-width="240">
        <template #default="{ row }">
          <div class="cell-title">{{ row.businessWords }} · {{ row.brandName }}</div>
          <div class="cell-sub">
            {{ row.regionMode === 'LOCAL' ? (row.city || '同城') : '全国' }} · 知识库 v{{ row.knowledgeVersion }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="类型数量" width="200">
        <template #default="{ row }">
          <span class="cell-sub">
            标题 {{ row.counts.titles }} / 话题 {{ row.counts.topics }} / 描述 {{ row.counts.descriptions }} / 图片 {{ row.counts.images }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ requestStatusLabels[row.status] ?? row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="算粒" width="140">
        <template #default="{ row }">
          <div>{{ row.settledGrain }} / {{ row.estimatedGrain }}</div>
          <div class="cell-sub">已结算 / 预估</div>
        </template>
      </el-table-column>
      <el-table-column label="提交时间" width="170">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">详情</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-drawer v-model="drawerVisible" title="创作请求详情" size="44%">
    <div v-if="detail" class="prompt-detail">
      <div class="cell-sub">
        {{ detail.businessWords }} · {{ detail.brandName }} ·
        {{ detail.regionMode === 'LOCAL' ? (detail.city || '同城') : '全国' }}
      </div>
      <div v-if="Object.keys(detail.promptVersions ?? {}).length" class="preview-chips">
        <el-tag size="small" effect="plain">知识库 v{{ detail.knowledgeVersion }}</el-tag>
        <el-tag v-for="(prompt, kind) in detail.promptVersions" :key="kind" size="small" effect="plain"
                :title="prompt.templateId">
          {{ jobTypeLabels[kind] ?? '上下文' }} v{{ prompt.version }}
        </el-tag>
      </div>
      <el-table :data="detail.jobs" size="small">
        <el-table-column label="类型" width="80">
          <template #default="{ row }">{{ jobTypeLabels[row.type] ?? row.type }}</template>
        </el-table-column>
        <el-table-column label="进度" width="90">
          <template #default="{ row }">{{ row.succeededCount }}/{{ row.requestedCount }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.status)" effect="plain">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="次数" width="70">
          <template #default="{ row }">{{ row.attempts }}</template>
        </el-table-column>
        <el-table-column label="算粒" width="110">
          <template #default="{ row }">{{ row.settledGrain }}/{{ row.estimatedGrain }}</template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button v-if="row.status === 'FAILED'" link type="primary" @click="retry(row.id)">补跑</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="detail.jobs.some((job) => job.lastError)" class="cell-sub">
        失败原因：{{ detail.jobs.filter((job) => job.lastError).map((job) => `${jobTypeLabels[job.type]}:${job.lastError}`).join('；') }}
      </div>
    </div>
  </el-drawer>
</template>
