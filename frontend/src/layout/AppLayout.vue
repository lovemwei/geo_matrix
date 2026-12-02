<script setup lang="ts">
import { onMounted, onUnmounted, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppSidebar from './components/AppSidebar.vue'
import AppNavbar from './components/AppNavbar.vue'
import AppTags from './components/AppTags.vue'
import AppMain from './components/AppMain.vue'
import { layout } from '../stores/layout'

const route = useRoute()

function handleResize() {
  layout.mobile = window.innerWidth < 992
  if (!layout.mobile) {
    layout.mobileOpen = false
  }
}

watch(
  () => route.path,
  () => {
    if (layout.mobile) layout.mobileOpen = false
  },
)

onMounted(() => {
  handleResize()
  window.addEventListener('resize', handleResize)
})

onUnmounted(() => window.removeEventListener('resize', handleResize))
</script>

<template>
  <div
    class="app-wrapper"
    :class="{
      'is-collapsed': layout.collapsed && !layout.mobile,
      'is-mobile': layout.mobile,
      'is-mobile-open': layout.mobileOpen,
    }"
  >
    <div v-if="layout.mobile && layout.mobileOpen" class="drawer-mask" @click="layout.mobileOpen = false" />
    <AppSidebar />
    <div class="main-container">
      <AppNavbar />
      <AppTags />
      <AppMain />
    </div>
  </div>
</template>
