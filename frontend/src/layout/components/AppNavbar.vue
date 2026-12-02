<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowDown, Expand, Fold, SwitchButton } from '@element-plus/icons-vue'
import { currentProject, logout, session, switchProject } from '../../stores/session'
import { layout, resetTags, toggleSidebar } from '../../stores/layout'

const route = useRoute()
const router = useRouter()

const title = computed(() => String(route.meta.title ?? ''))
const collapsed = computed(() => layout.collapsed && !layout.mobile)
const avatarText = computed(() => (session.operator?.displayName ?? '?').slice(0, 1))

function onProjectChange(projectId: string) {
  switchProject(projectId)
}

function onCommand(command: string) {
  if (command === 'logout') {
    resetTags()
    logout()
    router.replace('/login')
  }
}
</script>

<template>
  <header class="navbar">
    <button type="button" class="hamburger" aria-label="折叠或展开菜单" @click="toggleSidebar">
      <el-icon><Expand v-if="collapsed" /><Fold v-else /></el-icon>
    </button>
    <el-breadcrumb separator="/" class="breadcrumb">
      <el-breadcrumb-item :to="{ path: '/workbench' }">首页</el-breadcrumb-item>
      <el-breadcrumb-item v-if="title && route.path !== '/workbench'">{{ title }}</el-breadcrumb-item>
    </el-breadcrumb>
    <div class="navbar-right">
      <el-select
        v-if="session.projects.length"
        :model-value="session.currentProjectId"
        class="project-switch"
        size="small"
        placeholder="切换项目"
        @change="onProjectChange"
      >
        <el-option v-for="project in session.projects" :key="project.id"
                   :label="project.displayName || project.name" :value="project.id" />
      </el-select>
      <span v-else class="navbar-hint">未选择项目</span>
      <el-dropdown v-if="session.operator" trigger="click" @command="onCommand">
        <span class="user-chip">
          <span class="avatar">{{ avatarText }}</span>
          <span class="user-name">{{ session.operator.displayName }}</span>
          <el-icon class="caret"><ArrowDown /></el-icon>
        </span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item disabled>
              {{ session.operator.username }} · {{ session.operator.tenantRole }}
            </el-dropdown-item>
            <el-dropdown-item disabled>
              当前项目：{{ currentProject ? (currentProject.displayName || currentProject.name) : '未选择' }}
            </el-dropdown-item>
            <el-dropdown-item divided command="logout">
              <el-icon><SwitchButton /></el-icon>退出登录
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </header>
</template>
