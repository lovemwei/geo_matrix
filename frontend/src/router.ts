import { createRouter, createWebHistory, type RouteLocationNormalized, type RouteRecordRaw } from 'vue-router'
import WorkbenchView from './views/WorkbenchView.vue'
import NotFoundView from './views/NotFoundView.vue'
import LoginView from './views/LoginView.vue'
import ProjectsView from './views/ProjectsView.vue'
import MembersView from './views/MembersView.vue'
import PlansView from './views/PlansView.vue'
import MediaView from './views/MediaView.vue'
import KnowledgeView from './views/KnowledgeView.vue'
import PromptsView from './views/PromptsView.vue'
import AiCreationView from './views/AiCreationView.vue'
import AiImageView from './views/AiImageView.vue'
import SmartImageView from './views/SmartImageView.vue'
import AgentsView from './views/AgentsView.vue'
import VideoMixView from './views/VideoMixView.vue'
import CreationHistoryView from './views/CreationHistoryView.vue'
import GrainView from './views/GrainView.vue'
import TextResourcesView from './views/TextResourcesView.vue'
import ChannelAccountsView from './views/ChannelAccountsView.vue'
import ContentDraftsView from './views/ContentDraftsView.vue'
import PublishRecordsView from './views/PublishRecordsView.vue'
import ExecutorsView from './views/ExecutorsView.vue'
import MonitoringView from './views/MonitoringView.vue'
import MessagesView from './views/MessagesView.vue'
import AutoReplyView from './views/AutoReplyView.vue'
import RoadmapView from './views/RoadmapView.vue'
import TemplateImageView from './views/TemplateImageView.vue'
import { roadmapEntries } from './layout/menu'
import { restoreSession, session } from './stores/session'

/** 未实现模块的占位页：沿用原站目录名称，页面内给出范围与批次。 */
const roadmapRoutes: RouteRecordRaw[] = roadmapEntries.map((entry) => ({
  path: `/roadmap/${entry.slug}`,
  name: `roadmap-${entry.slug}`,
  component: RoadmapView,
  meta: { title: entry.title, roadmap: entry },
}))

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/workbench' },
    { path: '/login', component: LoginView, meta: { title: '登录', public: true } },
    { path: '/workbench', component: WorkbenchView, meta: { title: '工作台' } },
    { path: '/plans', component: PlansView, meta: { title: '发布计划' } },
    { path: '/media', component: MediaView, meta: { title: '素材库' } },
    { path: '/knowledge', component: KnowledgeView, meta: { title: '企业知识库' } },
    { path: '/prompts', component: PromptsView, meta: { title: '提示词管理' } },
    { path: '/ai-creation', component: AiCreationView, meta: { title: 'AI 一键创作' } },
    { path: '/ai-image', component: AiImageView, meta: { title: 'AI 图片创作' } },
    { path: '/smart-images', component: SmartImageView, meta: { title: '智能制图' } },
    { path: '/agents', component: AgentsView, meta: { title: '智能体中心' } },
    { path: '/video-mix', component: VideoMixView, meta: { title: '快速成片' } },
    { path: '/creation-history', component: CreationHistoryView, meta: { title: '创作历史' } },
    { path: '/grain', component: GrainView, meta: { title: '算粒明细' } },
    { path: '/text-resources', component: TextResourcesView, meta: { title: '文本资源' } },
    { path: '/channel-accounts', component: ChannelAccountsView, meta: { title: '矩阵账号' } },
    { path: '/content-drafts', component: ContentDraftsView, meta: { title: '稿件与审核' } },
    { path: '/publish-records', component: PublishRecordsView, meta: { title: '发布记录' } },
    { path: '/executors', component: ExecutorsView, meta: { title: '执行终端' } },
    { path: '/templates', component: TemplateImageView, meta: { title: '模板制图' } },
    { path: '/projects', component: ProjectsView, meta: { title: '客户项目' } },
    { path: '/members', component: MembersView, meta: { title: '成员管理', adminOnly: true } },
    { path: '/monitoring', component: MonitoringView, meta: { title: '运行监控', adminOnly: true } },
    { path: '/messages', component: MessagesView, meta: { title: '私信聚合' } },
    { path: '/auto-reply', component: AutoReplyView, meta: { title: '自动回复' } },
    ...roadmapRoutes,
    { path: '/:pathMatch(.*)*', component: NotFoundView, meta: { title: '页面不存在' } },
  ],
})

function isPublic(route: RouteLocationNormalized): boolean {
  return route.meta.public === true
}

router.beforeEach(async (to) => {
  if (isPublic(to)) {
    return true
  }
  if (!session.token) {
    return { path: '/login', query: to.fullPath === '/' ? undefined : { redirect: to.fullPath } }
  }
  if (!session.operator) {
    const restored = await restoreSession()
    if (!restored) {
      return { path: '/login', query: { redirect: to.fullPath } }
    }
  }
  if (to.meta.adminOnly === true && session.operator?.tenantRole !== 'ADMIN') {
    return { path: '/workbench' }
  }
  return true
})

router.afterEach((route) => {
  const title = typeof route.meta.title === 'string' ? route.meta.title : 'GEO 智推矩阵'
  document.title = `${title} · GEO 智推矩阵`
})
