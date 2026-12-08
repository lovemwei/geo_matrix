export type TenantRole = 'ADMIN' | 'OPERATOR' | 'REVIEWER'
export type ProjectRole = 'OPERATOR' | 'REVIEWER'

export interface Operator {
  memberId: string
  tenantId: string
  tenantRole: TenantRole
  username: string
  displayName: string
}

export interface LoginResponse {
  token: string
  expiresAt: string
  operator: Operator
}

export interface BootstrapResponse {
  tenantId: string
  adminMemberId: string
}

export interface Member {
  id: string
  username: string
  displayName: string
  role: TenantRole
  status: string
}

export interface ProjectMember {
  projectId: string
  memberId: string
  username: string
  displayName: string
  role: ProjectRole
}

export interface Project {
  id: string
  tenantId: string
  name: string
  displayName: string | null
  status: string
  createdAt: string
  updatedAt: string | null
  members: ProjectMember[]
}

export type ScheduleKind = 'IMMEDIATE' | 'SINGLE' | 'RECURRING'

/** 排期规则，日期与时点都是计划时区下的本地字面值。 */
export interface PlanSchedule {
  kind: ScheduleKind
  scheduledAt?: string | null
  startDate?: string | null
  endDate?: string | null
  dailyTimes?: string[] | null
  intervalMinutes?: number | null
  intervalStartTime?: string | null
  intervalEndTime?: string | null
  /** 每账号最小发布间隔（分钟）；留空不限制。与 intervalMinutes（时点生成间隔）不是一回事。 */
  minIntervalMinutes?: number | null
}

export type MediaReuse = 'NO_REUSE_IN_PLAN' | 'REUSE_WITHIN_ACCOUNT' | 'REUSE_ALLOWED'

export interface PlanSelection {
  accountGroupId?: string | null
  accountIds?: string[]
  mediaGroupId?: string | null
  titleGroupId?: string | null
  topicGroupId?: string | null
  descriptionGroupId?: string | null
  imagesPerPost?: number | null
  mediaReuse?: MediaReuse
  contentIds?: string[]
}

export interface Plan {
  id: string
  projectId: string
  name: string
  purpose: 'TRIAL' | 'PRODUCTION'
  contentType: 'IMAGE_POST' | 'VIDEO'
  mode: 'SERVER_ON_DUE' | 'PLATFORM_NATIVE' | 'TERMINAL' | 'MANUAL'
  timezone: string
  status: string
  revision: number
  schedule: PlanSchedule
  selection: PlanSelection
  createdBy: string
  createdAt: string
  updatedAt: string | null
}

export interface PlanVersion {
  revision: number
  snapshot: Record<string, unknown>
  createdBy: string
  createdAt: string
}
