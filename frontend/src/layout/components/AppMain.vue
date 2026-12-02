<script setup lang="ts">
import { useRoute } from 'vue-router'
import { tags } from '../../stores/layout'

const route = useRoute()
</script>

<template>
  <main class="app-main">
    <RouterView v-slot="{ Component }">
      <transition name="fade-transform" mode="out-in">
        <KeepAlive :include="tags.cached">
          <component :is="Component" :key="route.path" />
        </KeepAlive>
      </transition>
    </RouterView>
  </main>
</template>
