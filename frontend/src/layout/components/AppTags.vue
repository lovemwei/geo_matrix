<script setup lang="ts">
import { onBeforeUnmount, reactive, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Close, Refresh, CircleClose, Remove } from '@element-plus/icons-vue'
import { addTag, closeAllTags, closeOtherTags, closeTag, refreshView, tags } from '../../stores/layout'

const route = useRoute()
const router = useRouter()

const menu = reactive({ visible: false, x: 0, y: 0, path: '', title: '' })

watch(
  () => route.path,
  () => {
    const title = route.meta.title
    if (route.meta.public === true || typeof title !== 'string' || !title) return
    const name = typeof route.name === 'string' ? route.name : undefined
    addTag({ path: route.path, title, name })
  },
  { immediate: true },
)

function onClose(path: string) {
  const next = closeTag(path, route.path)
  if (next) router.push(next)
}

function openMenu(event: MouseEvent, path: string, title: string) {
  menu.visible = true
  menu.x = event.clientX
  menu.y = event.clientY
  menu.path = path
  menu.title = title
  document.addEventListener('click', hideMenu, { once: true })
}

function hideMenu() {
  menu.visible = false
}

function currentName() {
  return tags.visited.find((tag) => tag.path === menu.path)?.name
}

function doRefresh() {
  hideMenu()
  const target = tags.visited.find((tag) => tag.path === menu.path)
  if (menu.path !== route.path && target) {
    router.push(menu.path)
  }
  refreshView(target?.name)
}

function doClose() {
  hideMenu()
  onClose(menu.path)
}

function doCloseOthers() {
  hideMenu()
  closeOtherTags(menu.path)
  if (menu.path !== route.path) router.push(menu.path)
}

function doCloseAll() {
  hideMenu()
  const keep = tags.visited.find((tag) => tag.path === menu.path && tag.affix)
  closeAllTags()
  router.push(keep ? keep.path : '/workbench')
}

onBeforeUnmount(() => document.removeEventListener('click', hideMenu))
</script>

<template>
  <div class="tags-view">
    <div class="tags-scroll">
      <RouterLink
        v-for="tag in tags.visited"
        :key="tag.path"
        :to="tag.path"
        class="tag"
        :class="{ active: route.path === tag.path }"
        @contextmenu.prevent="openMenu($event, tag.path, tag.title)"
      >
        <span class="dot" aria-hidden="true"></span>
        <span>{{ tag.title }}</span>
        <el-icon v-if="!tag.affix" class="tag-close" @click.prevent.stop="onClose(tag.path)">
          <Close />
        </el-icon>
      </RouterLink>
    </div>
    <ul v-show="menu.visible" class="tag-menu" :style="{ left: `${menu.x}px`, top: `${menu.y}px` }">
      <li @click="doRefresh"><el-icon><Refresh /></el-icon>刷新页面</li>
      <li v-if="!tags.visited.find((tag) => tag.path === menu.path)?.affix" @click="doClose">
        <el-icon><Close /></el-icon>关闭当前
      </li>
      <li @click="doCloseOthers"><el-icon><Remove /></el-icon>关闭其他</li>
      <li @click="doCloseAll"><el-icon><CircleClose /></el-icon>全部关闭</li>
    </ul>
  </div>
</template>
