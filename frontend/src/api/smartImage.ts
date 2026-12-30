import { request } from './http'
import { session } from '../stores/session'

export interface SmartImageDescription {
  id: string
  content: string
}

export interface SmartImageOutput {
  assetId: string
  originalName: string
  width: number | null
  height: number | null
  outputNo: number
}

export interface SmartImageTask {
  id: string
  projectId: string
  titleCategory: string
  titles: string[]
  knowledgeBaseId: string | null
  templateId: string
  articleLength: number
  count: number
  groupId: string | null
  status: string
  succeededCount: number
  estimatedGrain: number
  reservedGrain: number
  settledGrain: number
  createdAt: string
  updatedAt: string | null
  descriptions: SmartImageDescription[]
  outputs: SmartImageOutput[]
}

export interface CreateSmartImagePayload {
  projectId: string
  titleCategory: string
  templateId: string
  knowledgeBaseId?: string
  articleLength?: number
  count?: number
  groupId?: string
}

export function listSmartImageTasks(projectId: string, limit = 20): Promise<SmartImageTask[]> {
  const query = new URLSearchParams({ projectId, limit: String(limit) })
  return request<SmartImageTask[]>(`/smart-image-tasks?${query.toString()}`, { token: session.token })
}

export function getSmartImageTask(taskId: string): Promise<SmartImageTask> {
  return request<SmartImageTask>(`/smart-image-tasks/${taskId}`, { token: session.token })
}

export function createSmartImageTask(payload: CreateSmartImagePayload): Promise<SmartImageTask> {
  return request<SmartImageTask>('/smart-image-tasks', {
    method: 'POST', token: session.token, body: payload,
  })
}

export function retrySmartImageTask(taskId: string): Promise<SmartImageTask> {
  return request<SmartImageTask>(`/smart-image-tasks/${taskId}/retry`, {
    method: 'POST', token: session.token, body: {},
  })
}
