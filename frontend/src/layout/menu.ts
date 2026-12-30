import type { Component } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import {
  Calendar, ChatDotSquare, Coin, Document, FolderOpened, Grid, MagicStick, Message,
  Odometer, Picture, Promotion, Reading, Search, Setting, User,
} from '@element-plus/icons-vue'

/** 规划批次，对应设计文档第 1 节的分期范围。 */
export type Phase = 'P1' | 'P2' | 'P3'

export interface Roadmap {
  phase: Phase
  /** 该模块在设计与复刻方案中的实现范围 */
  bullets: string[]
  /** 前置依赖或下一步动作 */
  next?: string
}

export interface MenuLeaf {
  /** el-menu 的 index，同一页面不同入口用不同 key 区分高亮 */
  key: string
  title: string
  icon?: Component
  to: RouteLocationRaw
  /** 未实现模块：指向规划占位页 */
  roadmap?: Roadmap
  adminOnly?: boolean
}

export interface MenuGroup {
  id: string
  title: string
  icon: Component
  children: MenuLeaf[]
  adminOnly?: boolean
}

export type MenuNode = MenuLeaf | MenuGroup

export function isGroup(node: MenuNode): node is MenuGroup {
  return Array.isArray((node as MenuGroup).children)
}

/** 已实现页面的入口（与路由保持一致）。 */
const plansEntry = (contentType: 'IMAGE_POST' | 'VIDEO', mode: 'publish' | 'schedule'): RouteLocationRaw => ({
  path: '/plans',
  query: { contentType, mode },
})

const planLeaf = (contentType: 'IMAGE_POST' | 'VIDEO', mode: 'publish' | 'schedule',
                  title: string): MenuLeaf => ({
  key: `plans-${contentType}-${mode}`,
  title,
  to: plansEntry(contentType, mode),
})

const roadmapLeaf = (slug: string, title: string, roadmap: Roadmap, icon?: Component): MenuLeaf => ({
  key: `roadmap-${slug}`,
  title,
  icon,
  to: { path: `/roadmap/${slug}` },
  roadmap,
})

/**
 * 侧栏菜单：按《复刻方案》的模块清单复原原站目录，未实现的模块保留入口并标注规划批次。
 * 已实现功能挂到对应的原站入口，避免出现两套并行的信息架构。
 */
export const menuTree: MenuNode[] = [
  { key: 'workbench', title: '工作台', icon: Grid, to: { path: '/workbench' } },
  { key: 'knowledge', title: '企业知识库', icon: Reading, to: { path: '/knowledge' } },
  {
    id: 'prompts',
    title: '提示词与智能体',
    icon: ChatDotSquare,
    children: [
      { key: 'prompts', title: '提示词管理', to: { path: '/prompts' } },
      { key: 'agents', title: '智能体中心', to: { path: '/agents' } },
    ],
  },
  { key: 'ai-creation', title: 'AI 一键创作', icon: MagicStick, to: { path: '/ai-creation' } },
  {
    id: 'ai-image',
    title: 'AI 图片与制图',
    icon: Picture,
    children: [
      { key: 'ai-image', title: 'AI 图片创作', to: { path: '/ai-image' } },
      { key: 'smart-image', title: '智能制图', to: { path: '/smart-images' } },
      { key: 'template-image', title: '模板制图', to: { path: '/templates' } },
    ],
  },
  {
    id: 'seo',
    title: 'GEO/SEO 优化',
    icon: Search,
    children: [
      { key: 'text-title', title: '标题', to: { path: '/text-resources', query: { kind: 'TITLE' } } },
      { key: 'text-keyword', title: '关键词', to: { path: '/text-resources', query: { kind: 'KEYWORD' } } },
      { key: 'text-description', title: '描述', to: { path: '/text-resources', query: { kind: 'DESCRIPTION' } } },
    ],
  },
  { key: 'media', title: '素材库', icon: FolderOpened, to: { path: '/media' } },
  { key: 'content-drafts', title: '稿件与审核', icon: Document, to: { path: '/content-drafts' } },
  { key: 'channel-accounts', title: '矩阵账号', icon: User, to: { path: '/channel-accounts' } },
  {
    id: 'publish',
    title: '图文与视频发布',
    icon: Promotion,
    children: [
      planLeaf('IMAGE_POST', 'publish', '图文发布'),
      planLeaf('VIDEO', 'publish', '视频发布'),
      { key: 'executors', title: '执行终端', to: { path: '/executors' } },
    ],
  },
  {
    id: 'schedule',
    title: '智能矩阵排期',
    icon: Calendar,
    children: [
      planLeaf('IMAGE_POST', 'schedule', '图文排期'),
      planLeaf('VIDEO', 'schedule', '视频排期'),
    ],
  },
  {
    id: 'records',
    title: '发布记录',
    icon: Document,
    children: [
      { key: 'records-image', title: '图文记录', to: { path: '/publish-records', query: { contentType: 'IMAGE_POST' } } },
      { key: 'records-video', title: '视频记录', to: { path: '/publish-records', query: { contentType: 'VIDEO' } } },
    ],
  },
  {
    id: 'creation',
    title: '创作历史与算粒',
    icon: Coin,
    children: [
      { key: 'creation-history', title: '创作历史', to: { path: '/creation-history' } },
      { key: 'grain', title: '算粒明细', to: { path: '/grain' } },
    ],
  },
  {
    id: 'messages',
    title: '私信与视频混剪',
    icon: Message,
    children: [
      { key: 'messages', title: '私信聚合', to: { path: '/messages' } },
      { key: 'auto-reply', title: '自动回复', to: { path: '/auto-reply' } },
      { key: 'video-mix', title: '快速成片', to: { path: '/video-mix' } },
    ],
  },
  {
    id: 'platform',
    title: '平台管理',
    icon: Setting,
    children: [
      { key: 'projects', title: '客户项目', to: { path: '/projects' } },
      { key: 'members', title: '成员管理', to: { path: '/members' }, adminOnly: true },
      { key: 'monitoring', title: '运行监控', icon: Odometer, to: { path: '/monitoring' }, adminOnly: true },
    ],
  },
]

/** 规划占位页的数据来源：按 slug 索引。 */
export interface RoadmapEntry extends Roadmap {
  slug: string
  title: string
  module: string
}

export const roadmapEntries: RoadmapEntry[] = menuTree.flatMap((node) => {
  const module = node.title
  const leaves = isGroup(node) ? node.children : [node]
  return leaves.flatMap((leaf): RoadmapEntry[] => {
    const roadmap = leaf.roadmap
    if (!roadmap) return []
    return [{ slug: leaf.key.replace('roadmap-', ''), title: leaf.title, module, ...roadmap }]
  })
})

export function findLeaf(key: string): MenuLeaf | undefined {
  for (const node of menuTree) {
    if (!isGroup(node)) {
      if (node.key === key) return node
      continue
    }
    const leaf = node.children.find((child) => child.key === key)
    if (leaf) return leaf
  }
  return undefined
}

/** 规划的 slug 可能带模块前缀（records-image 等），统一按 key 反查。 */
export function findRoadmap(slug: string): RoadmapEntry | undefined {
  return roadmapEntries.find((entry) => entry.slug === slug)
}