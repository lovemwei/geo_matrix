<script setup lang="ts">
defineOptions({ name: 'RoadmapView' })

import { computed } from 'vue'
import { useRoute } from 'vue-router'
import type { RoadmapEntry } from '../layout/menu'

const route = useRoute()
const entry = computed(() => route.meta.roadmap as RoadmapEntry | undefined)
const phaseLabels: Record<string, string> = { P1: 'P1 首版闭环', P2: 'P2 矩阵扩展', P3: 'P3 增强' }
</script>

<template>
  <div class="page-title">
    <div>
      <h1>{{ entry?.title ?? '模块规划' }}</h1>
      <p class="page-hint">
        所属模块：{{ entry?.module }}。该入口按原站目录保留，功能尚未实现。
      </p>
    </div>
    <div class="page-actions">
      <el-tag v-if="entry" size="large" effect="light">{{ phaseLabels[entry.phase] ?? entry.phase }}</el-tag>
    </div>
  </div>

  <section class="data-panel roadmap-panel">
    <div class="panel-caption">实现范围（摘自《开发设计文档》与《复刻方案》）</div>
    <ul class="roadmap-list">
      <li v-for="(item, index) in entry?.bullets ?? []" :key="index">{{ item }}</li>
    </ul>
    <div v-if="entry?.next" class="roadmap-next">
      <strong>下一步</strong>
      <span>{{ entry.next }}</span>
    </div>
  </section>
</template>
