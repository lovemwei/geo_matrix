<script setup lang="ts">
defineOptions({ name: 'TextResourcesView' })

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError, request } from '../api/http'
import type { ResourceGroupItem, TextResourceItem } from '../api/creation'
import { canEditPlans, currentProject, session } from '../stores/session'

const route = useRoute()
const loading = ref(false)
const saving = ref(false)
const rows = ref<TextResourceItem[]>([])
const groups = ref<ResourceGroupItem[]>([])
const categories = ref<string[]>([])
const dialogVisible = ref(false)
const form = reactive({ content: '', groupId: '', category: '' })

const kindLabels: Record<string, string> = {
  TITLE: '标题', TOPIC: '话题', KEYWORD: '关键词', DESCRIPTION: '描述',
}
const kind = computed(() => {
  const value = String(route.query.kind ?? 'TITLE').toUpperCase()
  return ['TITLE', 'TOPIC', 'KEYWORD', 'DESCRIPTION'].includes(value) ? value : 'TITLE'
})
const pageTitle = computed(() => kindLabels[kind.value])
const sourceFilter = ref('')
const categoryFilter = ref('')

const categorizing = ref<TextResourceItem | null>(null)
const categoryDialogVisible = ref(false)
const categoryDraft = ref('')

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? (error.hint ? `${error.message}（${error.hint}）` : error.message) : '请求失败，请稍后重试'
}

async function refresh() {
  if (!currentProject.value) {
    rows.value = []
    groups.value = []
    categories.value = []
    return
  }
  loading.value = true
  try {
    const query = new URLSearchParams({ projectId: currentProject.value.id, kind: kind.value })
    if (sourceFilter.value) query.set('source', sourceFilter.value)
    if (categoryFilter.value) query.set('category', categoryFilter.value)
    const [items, groupItems, categoryItems] = await Promise.all([
      request<TextResourceItem[]>(`/text-resources?${query.toString()}`, { token: session.token }),
      request<ResourceGroupItem[]>(`/resource-groups?projectId=${currentProject.value.id}&kind=${kind.value}`,
        { token: session.token }),
      request<string[]>(`/text-resources/categories?projectId=${currentProject.value.id}&kind=${kind.value}`,
        { token: session.token }),
    ])
    rows.value = items
    groups.value = groupItems
    categories.value = categoryItems
    // 分类被清空后筛选值可能已不存在，避免停在空结果上
    if (categoryFilter.value && !categoryItems.includes(categoryFilter.value)) {
      categoryFilter.value = ''
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

watch([currentProject, kind, sourceFilter, categoryFilter], refresh)

function openCreate() {
  form.content = ''
  form.groupId = ''
  form.category = categoryFilter.value
  dialogVisible.value = true
}

async function save() {
  if (!currentProject.value || !form.content.trim()) {
    ElMessage.warning('内容不能为空')
    return
  }
  saving.value = true
  try {
    await request('/text-resources', {
      method: 'POST', token: session.token,
      body: {
        projectId: currentProject.value.id, kind: kind.value,
        content: form.content.trim(), groupId: form.groupId || null,
        category: form.category.trim() || null,
      },
    })
    ElMessage.success('已保存')
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function archive(item: TextResourceItem) {
  try {
    await request(`/text-resources/${item.id}`, { method: 'PATCH', token: session.token, body: {} })
    ElMessage.success('已归档')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

function openCategorize(item: TextResourceItem) {
  categorizing.value = item
  categoryDraft.value = item.category ?? ''
  categoryDialogVisible.value = true
}

async function saveCategory() {
  if (!categorizing.value) return
  saving.value = true
  try {
    await request(`/text-resources/${categorizing.value.id}/category`, {
      method: 'PATCH', token: session.token,
      body: { category: categoryDraft.value.trim() || null },
    })
    ElMessage.success(categoryDraft.value.trim() ? '已归类' : '已清除分类')
    categoryDialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

function groupName(id: string | null): string {
  if (!id) return '未分组'
  return groups.value.find((group) => group.id === id)?.name ?? '未分组'
}

onMounted(refresh)
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ pageTitle }}</h1>
      <p class="page-hint">
        按客户项目维护的文本资源池：AI 产物自动入池，也可手工录入；组稿时从这里选择。分类用于按品牌词、长尾词、同城等口径分桶，
        智能制图后续按分类派生标题与短文。归档后不再出现在新稿件里，历史引用仍可读。
      </p>
    </div>
    <div class="page-actions">
      <el-select v-model="categoryFilter" size="small" style="width: 140px" placeholder="全部分类" clearable>
        <el-option label="全部分类" value="" />
        <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
      </el-select>
      <el-select v-model="sourceFilter" size="small" style="width: 120px" placeholder="全部来源">
        <el-option label="全部来源" value="" />
        <el-option label="AI 生成" value="AI" />
        <el-option label="手工录入" value="MANUAL" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEditPlans && currentProject" type="primary" @click="openCreate">手工录入</el-button>
    </div>
  </div>

  <el-alert v-if="!currentProject" type="warning" :closable="false" show-icon title="尚未选择客户项目" />

  <section v-else class="data-panel">
    <el-table :data="rows" v-loading="loading" stripe empty-text="这类资源还没有内容">
      <el-table-column :label="pageTitle" min-width="340">
        <template #default="{ row }">
          <div :class="kind === 'DESCRIPTION' ? 'resource-desc' : 'cell-title'">{{ row.content }}</div>
        </template>
      </el-table-column>
      <el-table-column label="分类" width="130">
        <template #default="{ row }">
          <el-tag v-if="row.category" size="small" effect="plain">{{ row.category }}</el-tag>
          <span v-else class="cell-sub">未归类</span>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="row.source === 'AI' ? 'success' : 'info'" effect="plain">
            {{ row.source === 'AI' ? 'AI' : '手工' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="分组" width="130">
        <template #default="{ row }">{{ groupName(row.groupId) }}</template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{ row }">
          <el-button v-if="canEditPlans" link type="primary" @click="openCategorize(row)">归类</el-button>
          <el-button v-if="canEditPlans" link type="danger" @click="archive(row)">归档</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialogVisible" :title="`手工录入${pageTitle}`" width="560px">
    <el-form label-width="90px">
      <el-form-item label="内容" required>
        <el-input v-model="form.content" type="textarea" :rows="6" maxlength="4000" show-word-limit />
      </el-form-item>
      <el-form-item label="分类">
        <el-select v-model="form.category" filterable allow-create default-first-option clearable
          style="width: 100%" placeholder="留空表示未归类，可直接输入新分类">
          <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item label="分组">
        <el-select v-model="form.groupId" style="width: 100%" placeholder="不分组">
          <el-option label="不分组" value="" />
          <el-option v-for="group in groups" :key="group.id" :label="group.name" :value="group.id" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="categoryDialogVisible" title="归类" width="460px">
    <el-form label-width="80px">
      <el-form-item label="分类">
        <el-select v-model="categoryDraft" filterable allow-create default-first-option clearable
          style="width: 100%" placeholder="留空表示清除分类">
          <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
    </el-form>
    <p class="cell-sub">分类只影响维护视角：组稿与发布仍按分组取内容。</p>
    <template #footer>
      <el-button @click="categoryDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="saveCategory">保存</el-button>
    </template>
  </el-dialog>
</template>
