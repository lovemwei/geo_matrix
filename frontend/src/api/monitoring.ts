import { request } from './http'
import { session } from '../stores/session'

export interface NeedsAttention {
  bucket: string
  count: number
  items: Array<{
    id: string
    planName: string
    draftTitle: string
    accountName: string
    channel: string
    scheduledLocal: string
    status: string
  }>
}

export interface AccountAlert {
  accountId: string
  displayName: string
  channel: string
  authStatus: string
  authExpiresAt: string | null
  level: string
}

export interface Notifications {
  generatedAt: string
  projectId: string
  publish: NeedsAttention[]
  accounts: AccountAlert[]
}

export function loadNotifications(projectId: string, authWarningDays = 7): Promise<Notifications> {
  const query = new URLSearchParams({ projectId, authWarningDays: String(authWarningDays) })
  return request<Notifications>(`/monitoring/notifications?${query.toString()}`, { token: session.token })
}

/** 发布侧运行指标：队列积压、最老延迟、状态分布与尝试失败率。 */
export interface PublishMetrics {
  queueBacklog: number
  oldestDelaySeconds: number
  statusCounts: Record<string, number>
  unknownCount: number
  manualRequiredCount: number
  blockedCount: number
  attemptsTotal: number
  attemptsFailed: number
  attemptFailureRate: number
}

export interface CreationMetrics {
  jobsTotal: number
  jobsFailed: number
  jobsPending: number
  failureRate: number
}

export interface MediaMetrics {
  pending: number
  running: number
  failed: number
  oldestPendingSeconds: number
}

/** `GET /monitoring` 的完整快照，字段与后端 MonitoringQuery.Monitoring 对应。 */
export interface MonitoringSnapshot {
  generatedAt: string
  projectId: string
  publish: PublishMetrics
  creation: CreationMetrics
  media: MediaMetrics
  channelEvents: Record<string, number>
  accounts: Record<string, number>
  grain: Record<string, number>
  recovery: Record<string, number>
}

/** 恢复演练的处理结果，只统计本轮实际改动的行数。 */
export interface RecoveryReport {
  expiredLeases: number
  timeoutToUnknown: number
  retryRequeued: number
  eventsReplayed: number
  eventsRemaining: number
  attemptsRepaired: number
  completedAt: string
}

/** 账务核验结果：只读，不修改数据。 */
export interface RecoveryVerification {
  grainConsistent: boolean
  ledgerEntries: number
  walletAvailable: number
  walletFrozen: number
  recomputedAvailable: number
  recomputedFrozen: number
  confirmedWorks: number
  attemptMismatches: number
  verifiedAt: string
}

export function loadMonitoring(projectId: string): Promise<MonitoringSnapshot> {
  const query = new URLSearchParams({ projectId })
  return request<MonitoringSnapshot>(`/monitoring?${query.toString()}`, { token: session.token })
}

export function runRecoveryDrill(): Promise<RecoveryReport> {
  return request<RecoveryReport>('/monitoring/recovery/drill', { method: 'POST', token: session.token })
}

export function verifyRecovery(): Promise<RecoveryVerification> {
  return request<RecoveryVerification>('/monitoring/recovery/verify', { token: session.token })
}
