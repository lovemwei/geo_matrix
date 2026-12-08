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
