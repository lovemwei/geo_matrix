<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { findLeaf, isGroup, menuTree, type MenuLeaf, type MenuNode } from '../menu'
import { isAdmin, session } from '../../stores/session'
import { layout } from '../../stores/layout'

const route = useRoute()
const router = useRouter()
const menuRef = ref()

const collapsed = computed(() => layout.collapsed && !layout.mobile)

/** 按角色过滤：成员管理等入口只对管理员显示。 */
const nodes = computed<MenuNode[]>(() => menuTree
  .map((node) => {
    if (!isGroup(node)) {
      return node.adminOnly && !isAdmin.value ? null : node
    }
    const children = node.children.filter((leaf) => !leaf.adminOnly || isAdmin.value)
    return children.length ? { ...node, children } : null
  })
  .filter((node): node is MenuNode => node !== null))

function leavesOf(node: MenuNode): MenuLeaf[] {
  return isGroup(node) ? node.children : [node]
}

const activeKey = computed(() => {
  for (const node of nodes.value) {
    for (const leaf of leavesOf(node)) {
      if (router.resolve(leaf.to).fullPath === route.fullPath) {
        return leaf.key
      }
    }
  }
  // 从标签页或直接访问 /plans 时没有查询串，回落到图文发布
  if (route.path === '/plans') return 'plans-IMAGE_POST-publish'
  return ''
})

const activeGroupId = computed(() => {
  for (const node of nodes.value) {
    if (isGroup(node) && node.children.some((leaf) => leaf.key === activeKey.value)) {
      return `group-${node.id}`
    }
  }
  return ''
})

const initialOpened = computed(() => (activeGroupId.value ? [activeGroupId.value] : []))

watch([activeKey, collapsed], () => {
  if (!collapsed.value && activeGroupId.value) {
    menuRef.value?.open?.(activeGroupId.value)
  }
})

function onSelect(index: string) {
  const leaf = findLeaf(index)
  if (leaf) {
    router.push(leaf.to)
  }
}
</script>

<template>
  <aside class="sidebar-container">
    <RouterLink to="/workbench" class="sidebar-logo" :class="{ collapse: collapsed }">
      <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i><i></i></span>
      <span v-show="!collapsed" class="sidebar-title">GEO 智推矩阵</span>
    </RouterLink>
    <div class="sidebar-menu-wrap">
      <el-menu
        ref="menuRef"
        :default-active="activeKey"
        :default-openeds="initialOpened"
        :collapse="collapsed"
        :collapse-transition="false"
        :unique-opened="false"
        mode="vertical"
        class="sidebar-menu"
        @select="onSelect"
      >
        <template v-for="node in nodes" :key="isGroup(node) ? `group-${node.id}` : node.key">
          <el-sub-menu v-if="isGroup(node)" :index="`group-${node.id}`">
            <template #title>
              <el-icon><component :is="node.icon" /></el-icon>
              <span>{{ node.title }}</span>
            </template>
            <el-menu-item
              v-for="leaf in node.children"
              :key="leaf.key"
              :index="leaf.key"
              :class="{ 'is-current': leaf.key === activeKey }"
            >
              <span class="menu-leaf-title">{{ leaf.title }}</span>
              <em v-if="leaf.roadmap" class="menu-badge" :class="leaf.roadmap.phase.toLowerCase()">
                {{ leaf.roadmap.phase }}
              </em>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item
            v-else
            :index="node.key"
            :class="{ 'is-current': node.key === activeKey }"
          >
            <el-icon><component :is="node.icon" /></el-icon>
            <template #title>
              <span class="menu-leaf-title">{{ node.title }}</span>
              <em v-if="node.roadmap" class="menu-badge" :class="node.roadmap.phase.toLowerCase()">
                {{ node.roadmap.phase }}
              </em>
            </template>
          </el-menu-item>
        </template>
      </el-menu>
    </div>
    <div v-if="!collapsed" class="sidebar-footer">
      {{ session.operator?.displayName ?? '未登录' }}
      <span class="sidebar-footer-role">{{ session.operator?.tenantRole }}</span>
    </div>
  </aside>
</template>
