import { request } from './http'
import { session } from '../stores/session'

export interface AccountCapability {
  accountId: string
  displayName: string
  channel: string
  authStatus: string
  readEnabled: boolean
  replyEnabled: boolean
  lastSyncedAt: string | null
  lastError: string | null
  unread: number
}

export interface MessageItem {
  id: string
  accountId: string
  accountName: string
  channel: string
  conversationId: string
  direction: 'IN' | 'OUT'
  senderName: string | null
  content: string
  sentAt: string
  readAt: string | null
  repliedAt: string | null
}

export interface SyncResult {
  fetched: number
  stored: number
  cursor: string
  syncedAt: string
}

export interface RuleItem {
  id: string
  projectId: string
  accountId: string | null
  matchType: 'KEYWORD' | 'DEFAULT'
  keywords: string[]
  replyText: string
  enabled: boolean
  priority: number
  createdAt: string
}

export interface ReplyLogItem {
  id: string
  accountId: string
  ruleId: string | null
  messageId: string
  replyText: string | null
  status: 'SENT' | 'FAILED' | 'SKIPPED'
  error: string | null
  createdAt: string
}

export interface RulePayload {
  projectId?: string
  accountId?: string | null
  matchType: 'KEYWORD' | 'DEFAULT'
  keywords?: string[]
  replyText: string
  enabled?: boolean
  priority?: number
}

export function loadCapabilities(projectId: string): Promise<AccountCapability[]> {
  return request<AccountCapability[]>(`/channel-messages/capabilities?projectId=${encodeURIComponent(projectId)}`,
    { token: session.token })
}

export function loadMessages(projectId: string, accountId: string, unreadOnly: boolean,
                             limit = 100): Promise<MessageItem[]> {
  const query = new URLSearchParams({ projectId, unreadOnly: String(unreadOnly), limit: String(limit) })
  if (accountId) query.set('accountId', accountId)
  return request<MessageItem[]>(`/channel-messages?${query.toString()}`, { token: session.token })
}

export function syncMessages(projectId: string, accountId: string): Promise<SyncResult> {
  return request<SyncResult>('/channel-messages/sync', {
    method: 'POST', token: session.token, body: { projectId, accountId },
  })
}

export function markMessageRead(messageId: string): Promise<MessageItem> {
  return request<MessageItem>(`/channel-messages/${messageId}/read`, {
    method: 'POST', token: session.token, body: {},
  })
}

export function replyMessage(messageId: string, content: string): Promise<MessageItem> {
  return request<MessageItem>(`/channel-messages/${messageId}/replies`, {
    method: 'POST', token: session.token, body: { content },
  })
}

export function loadRules(projectId: string): Promise<RuleItem[]> {
  return request<RuleItem[]>(`/auto-reply-rules?projectId=${encodeURIComponent(projectId)}`, { token: session.token })
}

export function createRule(payload: RulePayload): Promise<RuleItem> {
  return request<RuleItem>('/auto-reply-rules', { method: 'POST', token: session.token, body: payload })
}

export function updateRule(ruleId: string, payload: RulePayload): Promise<RuleItem> {
  return request<RuleItem>(`/auto-reply-rules/${ruleId}`, { method: 'PATCH', token: session.token, body: payload })
}

export function deleteRule(ruleId: string): Promise<void> {
  return request<void>(`/auto-reply-rules/${ruleId}`, { method: 'DELETE', token: session.token })
}

export function loadReplyLogs(projectId: string, limit = 50): Promise<ReplyLogItem[]> {
  return request<ReplyLogItem[]>(`/auto-reply-logs?projectId=${encodeURIComponent(projectId)}&limit=${limit}`,
    { token: session.token })
}
