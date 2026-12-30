<script setup lang="ts">
defineOptions({ name: 'AgentsView' })

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError, request } from '../api/http'
import {
  createAgent, loadAgentCategories, loadAgents, updateAgent, type AgentItem,
} from '../api/agents'
import { canEditPlans, currentProject, session } from '../stores/session'

interface KnowledgeOption {
  id: string
  name: string
  isDefault: boolean
}

const loading = ref(false)
const saving = ref(false)
const agents = ref<AgentItem[]>([])
const categories = ref<string[]>([])
const bases = ref<KnowledgeOption[]>([])
const categoryFilter = ref('')
const keyword = ref('')
const showArchived = ref(false)
const dialogVisible = ref(false)
const editing = ref<AgentItem | null>(null)

const form = reactive({
  name: '',
  category: '',
  description: '',
  systemPrompt: '',
  knowledgeBaseIds: [] as string[],
})

const canEdit = computed(() => canEditPlans.value && Boolean(currentProject.value))
const groupedAgents = computed(() => {
  const groups = new Map<string, AgentItem[]>()
  for (const agent of agents.value) {
    const list = groups.get(agent.category) ?? []
    list.push(agent)
    groups.set(agent.category, list)
  }
  return [...groups.entries()].sort((left, right) => left[0].localeCompare(right[0], 'zh-CN'))
})

function errorMessage(error: unknown): string {
  return error instanceof ApiError
    ? (error.hint ? `${error.message}（${error.hint}）` : error.message)
    : '请求失败，请稍后重试'
}

function baseName(baseId: string): string {
  return bases.value.find((item) => item.id === baseId)?.name ?? baseId.slice(0, 8)
}

async function loadBases() {
  if (!currentProject.value) {
    bases.value = []
    return
  }
  bases.value = await request<KnowledgeOption[]>(`/projects/${currentProject.value.id}/knowledge-bases`,
    { token: session.token })
}

async function refresh() {
  if (!currentProject.value) {
    agents.value = []
    categories.value = []
    return
  }
  loading.value = true
  try {
    const projectId = currentProject.value.id
    const [rows, categoryRows] = await Promise.all([
      loadAgents(projectId, {
        category: categoryFilter.value || undefined,
        keyword: keyword.value.trim() || undefined,
        status: showArchived.value ? undefined : 'ACTIVE',
      }),
      loadAgentCategories(projectId),
    ])
    agents.value = rows
    categories.value = categoryRows
    if (categoryFilter.value && !categoryRows.includes(categoryFilter.value) && !rows.length) {
      categoryFilter.value = ''
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.name = ''
  form.category = categoryFilter.value
  form.description = ''
  form.systemPrompt = ''
  form.knowledgeBaseIds = []
  dialogVisible.value = true
}

function openEdit(agent: AgentItem) {
  editing.value = agent
  form.name = agent.name
  form.category = agent.category
  form.description = agent.description ?? ''
  form.systemPrompt = agent.systemPrompt
  form.knowledgeBaseIds = [...agent.knowledgeBaseIds]
  dialogVisible.value = true
}

async function save() {
  if (!currentProject.value) return
  if (!form.name.trim() || !form.category.trim()) {
    ElMessage.warning('名称与分类不能为空')
    return
  }
  if (!form.systemPrompt.trim()) {
    ElMessage.warning('请填写系统提示词')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      category: form.category.trim(),
      description: form.description.trim(),
      systemPrompt: form.systemPrompt.trim(),
      knowledgeBaseIds: form.knowledgeBaseIds,
    }
    if (editing.value) {
      await updateAgent(editing.value.id, payload)
      ElMessage.success('已保存')
    } else {
      await createAgent({ ...payload, projectId: currentProject.value.id })
      ElMessage.success('已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function toggleArchive(agent: AgentItem) {
  const archive = agent.status === 'ACTIVE'
  if (archive) {
    try {
      await ElMessageBox.confirm(`归档智能体《${agent.name}》？归档后不再出现在默认列表里。`, '归档智能体',
        { type: 'warning', confirmButtonText: '归档', cancelButtonText: '取消' })
    } catch {
      return
    }
  }
  try {
    await updateAgent(agent.id, { archive })
    ElMessage.success(archive ? '已归档' : '已恢复')
    await refresh()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
}

let searchTimer: ReturnType<typeof setTimeout> | undefined
watch(keyword, () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => { void refresh() }, 300)
})
watch([categoryFilter, showArchived], () => { void refresh() })
watch(() => currentProject.value?.id, () => { void refresh() })

onMounted(() => {
  if (!session.operator) return
  void loadBases()
  void refresh()
})
onBeforeUnmount(() => clearTimeout(searchTimer))
</script>

<template>
  <div class="page-title">
    <div>
      <h1>智能体中心</h1>
      <p class="page-hint">
        按分类维护智能体的系统提示词与常用资料，供创作时参考口径。当前只做目录：模型权限与可用模型确认后再开放对话能力，
        不先给一个空壳对话框。
      </p>
    </div>
    <div class="page-actions">
      <el-input v-model="keyword" size="small" style="width: 180px" clearable placeholder="按名称搜索" />
      <el-select v-model="categoryFilter" size="small" style="width: 140px" clearable placeholder="全部分类">
        <el-option label="全部分类" value="" />
        <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
      </el-select>
      <el-switch v-model="showArchived" active-text="含已归档" />
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="canEdit" type="primary" @click="openCreate">新建智能体</el-button>
    </div>
  </div>

  <el-empty v-if="!currentProject" description="智能体按客户项目隔离，请先在「客户项目」中切换项目。" />
  <el-empty v-else-if="!loading && !agents.length" description="还没有智能体，新建一个开始" />

  <div v-else class="agent-groups" v-loading="loading">
    <section v-for="[category, items] in groupedAgents" :key="category" class="agent-group">
      <div class="agent-group-title">
        <span>{{ category }}</span>
        <em>{{ items.length }}</em>
      </div>
      <div class="agent-cards">
        <article v-for="agent in items" :key="agent.id" class="agent-card"
          :class="{ archived: agent.status === 'ARCHIVED' }">
          <header class="agent-head">
            <div>
              <div class="cell-title">{{ agent.name }}</div>
              <div class="cell-sub">{{ agent.description || '未填写描述' }}</div>
            </div>
            <el-tag v-if="agent.status === 'ARCHIVED'" size="small" type="info">已归档</el-tag>
          </header>
          <p class="agent-prompt">{{ agent.systemPrompt }}</p>
          <div class="agent-bases">
            <span class="cell-sub">常用资料</span>
            <template v-if="agent.knowledgeBaseIds.length">
              <el-tag v-for="baseId in agent.knowledgeBaseIds" :key="baseId" size="small" effect="plain">
                {{ baseName(baseId) }}
              </el-tag>
            </template>
            <span v-else class="cell-sub">未关联</span>
          </div>
          <footer v-if="canEdit" class="agent-actions">
            <el-button link type="primary" @click="openEdit(agent)">编辑</el-button>
            <el-button link :type="agent.status === 'ACTIVE' ? 'danger' : 'success'" @click="toggleArchive(agent)">
              {{ agent.status === 'ACTIVE' ? '归档' : '恢复' }}
            </el-button>
          </footer>
        </article>
      </div>
    </section>
  </div>

  <el-dialog v-model="dialogVisible" :title="editing ? '编辑智能体' : '新建智能体'" width="640px">
    <el-form label-width="100px">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" maxlength="64" placeholder="例如 客服话术助手" />
      </el-form-item>
      <el-form-item label="分类" required>
        <el-select v-model="form.category" filterable allow-create default-first-option style="width: 100%"
          placeholder="选择或直接输入新分类">
          <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item label="描述">
        <el-input v-model="form.description" maxlength="500" placeholder="一句话说明适用场景" />
      </el-form-item>
      <el-form-item label="系统提示词" required>
        <el-input v-model="form.systemPrompt" type="textarea" :rows="6" maxlength="2000" show-word-limit
          placeholder="写清角色、口径与禁区，例如：你是家政公司的客服，回答价格时必须说明按面积与现场情况核算" />
      </el-form-item>
      <el-form-item label="常用资料">
        <el-select v-model="form.knowledgeBaseIds" multiple collapse-tags style="width: 100%"
          placeholder="关联知识库（最多 5 个）">
          <el-option v-for="base in bases" :key="base.id"
            :label="base.isDefault ? `${base.name}（默认）` : base.name" :value="base.id" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.agent-groups { display: grid; gap: 18px; }
.agent-group-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
  color: #202f2d;
  margin-bottom: 8px;
}
.agent-group-title em {
  font-style: normal;
  font-size: 12px;
  color: #5c6c65;
  background: #eef4f0;
  border-radius: 10px;
  padding: 1px 8px;
}
.agent-cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 12px; }
.agent-card {
  background: #fff;
  border: 1px solid #dce3de;
  border-radius: 10px;
  padding: 14px 16px;
  display: grid;
  gap: 10px;
}
.agent-card.archived { background: #fafbfa; border-style: dashed; }
.agent-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
.agent-prompt {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #33443c;
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
  white-space: pre-wrap;
}
.agent-bases { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.agent-actions { display: flex; justify-content: flex-end; gap: 4px; }
</style>
