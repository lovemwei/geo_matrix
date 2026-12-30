import { request } from './http'
import { session } from '../stores/session'

export interface VideoMixTask {
  id: string
  projectId: string
  title: string
  script: string
  subtitleEnabled: boolean
  durationSeconds: number
  spec: string
  clipAssetIds: string[]
  outputGroupId: string | null
  status: string
  outputAssetId: string | null
  estimatedGrain: number
  reservedGrain: number
  settledGrain: number
  lastError: string | null
  createdAt: string
  updatedAt: string | null
}

export interface CreateVideoMixPayload {
  projectId: string
  title: string
  script?: string
  subtitleEnabled?: boolean
  durationSeconds?: number
  spec: string
  clipAssetIds: string[]
  groupId?: string
}

export function listVideoMixTasks(projectId: string, limit = 20): Promise<VideoMixTask[]> {
  const query = new URLSearchParams({ projectId, limit: String(limit) })
  return request<VideoMixTask[]>(`/video-mix-tasks?${query.toString()}`, { token: session.token })
}

export function getVideoMixTask(taskId: string): Promise<VideoMixTask> {
  return request<VideoMixTask>(`/video-mix-tasks/${taskId}`, { token: session.token })
}

export function createVideoMixTask(payload: CreateVideoMixPayload): Promise<VideoMixTask> {
  return request<VideoMixTask>('/video-mix-tasks', { method: 'POST', token: session.token, body: payload })
}

export function retryVideoMixTask(taskId: string): Promise<VideoMixTask> {
  return request<VideoMixTask>(`/video-mix-tasks/${taskId}/retry`, {
    method: 'POST', token: session.token, body: {},
  })
}
