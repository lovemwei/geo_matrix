import { request } from './http'
import { session } from '../stores/session'

export interface AgentItem {
  id: string
  projectId: string
  name: string
  category: string
  description: string
  systemPrompt: string
  knowledgeBaseIds: string[]
  status: 'ACTIVE' | 'ARCHIVED'
  createdAt: string
  updatedAt: string | null
}

export interface AgentPayload {
  projectId?: string
  name?: string
  category?: string
  description?: string
  systemPrompt?: string
  knowledgeBaseIds?: string[]
  archive?: boolean
}

export function loadAgents(projectId: string, filters: { category?: string; keyword?: string; status?: string } = {},
                          ): Promise<AgentItem[]> {
  const query = new URLSearchParams({ projectId })
  if (filters.category) query.set('category', filters.category)
  if (filters.keyword) query.set('keyword', filters.keyword)
  if (filters.status) query.set('status', filters.status)
  return request<AgentItem[]>(`/agents?${query.toString()}`, { token: session.token })
}

export function loadAgentCategories(projectId: string): Promise<string[]> {
  return request<string[]>(`/agents/categories?projectId=${encodeURIComponent(projectId)}`, { token: session.token })
}

export function createAgent(payload: AgentPayload): Promise<AgentItem> {
  return request<AgentItem>('/agents', { method: 'POST', token: session.token, body: payload })
}

export function updateAgent(agentId: string, payload: AgentPayload): Promise<AgentItem> {
  return request<AgentItem>(`/agents/${agentId}`, { method: 'PATCH', token: session.token, body: payload })
}
