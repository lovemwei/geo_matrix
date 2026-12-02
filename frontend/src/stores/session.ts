import { computed, reactive } from 'vue'
import { onUnauthorized, request } from '../api/http'
import type { BootstrapResponse, LoginResponse, Member, Operator, Project } from '../api/types'
import { resetTags } from './layout'

const TOKEN_KEY = 'geo.token'
const PROJECT_KEY = 'geo.projectId'

export const session = reactive({
  token: localStorage.getItem(TOKEN_KEY) ?? '',
  operator: null as Operator | null,
  projects: [] as Project[],
  members: [] as Member[],
  currentProjectId: localStorage.getItem(PROJECT_KEY) ?? '',
  restoring: false,
})

export const isAdmin = computed(() => session.operator?.tenantRole === 'ADMIN')
export const currentProject = computed<Project | null>(
  () => session.projects.find((project) => project.id === session.currentProjectId) ?? null,
)

/** 当前身份能否维护计划草稿：租户管理员，或在该项目承担运营分工。 */
export const canEditPlans = computed(() => {
  if (!session.operator) return false
  if (session.operator.tenantRole === 'ADMIN') return true
  const project = currentProject.value
  return Boolean(project?.members.some(
    (member) => member.memberId === session.operator?.memberId && member.role === 'OPERATOR',
  ))
})

export function setToken(token: string): void {
  session.token = token
  if (token) {
    localStorage.setItem(TOKEN_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_KEY)
  }
}

export async function login(username: string, password: string): Promise<void> {
  const result = await request<LoginResponse>('/auth/login', {
    method: 'POST',
    body: { username, password },
  })
  setToken(result.token)
  session.operator = result.operator
  await Promise.all([loadProjects(), isAdmin.value ? loadMembers() : Promise.resolve([])])
}

export async function bootstrap(payload: {
  tenantName: string
  adminUsername: string
  adminPassword: string
  adminDisplayName: string
  timezone?: string
}): Promise<BootstrapResponse> {
  return request<BootstrapResponse>('/auth/bootstrap', { method: 'POST', body: payload })
}

/**
 * 默认项目：优先本人参与且进行中的项目，其次进行中的项目，最后任意可见项目。
 * 避免刷新后停在一个与当前身份无关、或已归档的项目上。
 */
function pickDefaultProject(projects: Project[]): string {
  const memberId = session.operator?.memberId
  const active = projects.filter((project) => project.status === 'ACTIVE')
  const mine = active.find((project) => project.members.some((member) => member.memberId === memberId))
  // 列表按创建时间倒序：管理员取最早建立的进行中项目，通常是最先接入的客户
  const fallback = mine ?? active[active.length - 1] ?? projects[projects.length - 1]
  return fallback ? fallback.id : ''
}

export async function loadProjects(): Promise<Project[]> {
  session.projects = await request<Project[]>('/projects', { token: session.token })
  if (!session.projects.some((project) => project.id === session.currentProjectId)) {
    session.currentProjectId = pickDefaultProject(session.projects)
    if (session.currentProjectId) {
      localStorage.setItem(PROJECT_KEY, session.currentProjectId)
    } else {
      localStorage.removeItem(PROJECT_KEY)
    }
  }
  return session.projects
}

export async function loadMembers(): Promise<Member[]> {
  if (!session.operator) {
    session.members = []
    return session.members
  }
  session.members = await request<Member[]>(`/tenants/${session.operator.tenantId}/members`, {
    token: session.token,
  })
  return session.members
}

export function switchProject(projectId: string): void {
  session.currentProjectId = projectId
  if (projectId) {
    localStorage.setItem(PROJECT_KEY, projectId)
  } else {
    localStorage.removeItem(PROJECT_KEY)
  }
}

export function logout(): void {
  resetTags()
  setToken('')
  session.operator = null
  session.projects = []
  session.members = []
  session.currentProjectId = ''
  localStorage.removeItem(PROJECT_KEY)
}

/** 刷新页面后用已保存的令牌恢复身份；失败即视为未登录。 */
export async function restoreSession(): Promise<boolean> {
  if (!session.token || session.restoring) {
    return Boolean(session.operator)
  }
  session.restoring = true
  try {
    session.operator = await request<Operator>('/auth/me', { token: session.token })
    await Promise.all([loadProjects(), isAdmin.value ? loadMembers() : Promise.resolve([])])
    return true
  } catch {
    logout()
    return false
  } finally {
    session.restoring = false
  }
}

onUnauthorized(() => logout())
