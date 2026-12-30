import { request } from './http'
import { session } from '../stores/session'

/** 已入库的成品：路径与素材库一致，assetId 可直接打开预览或下载。 */
export interface GenerationOutput {
  assetId: string
  originalName: string
  width: number | null
  height: number | null
  outputNo: number
  createdAt: string
}

export type GenerationMode = 'TEXT2IMG' | 'IMG2IMG'

export interface ImageGeneration {
  id: string
  projectId: string
  prompt: string
  negativePrompt: string
  spec: string
  mode: GenerationMode
  count: number
  groupId: string | null
  referenceAssetIds: string[]
  status: string
  succeededCount: number
  estimatedGrain: number
  reservedGrain: number
  settledGrain: number
  createdAt: string
  updatedAt: string | null
  outputs: GenerationOutput[]
}

export interface CreateGenerationPayload {
  projectId: string
  prompt: string
  negativePrompt?: string
  spec: string
  mode: GenerationMode
  count: number
  referenceAssetIds?: string[]
  groupId?: string
}

export function listGenerations(projectId: string, limit = 20): Promise<ImageGeneration[]> {
  const query = new URLSearchParams({ projectId, limit: String(limit) })
  return request<ImageGeneration[]>(`/image-generations?${query.toString()}`, { token: session.token })
}

export function getGeneration(generationId: string): Promise<ImageGeneration> {
  return request<ImageGeneration>(`/image-generations/${generationId}`, { token: session.token })
}

export function createGeneration(payload: CreateGenerationPayload): Promise<ImageGeneration> {
  return request<ImageGeneration>('/image-generations', {
    method: 'POST', token: session.token, body: payload,
  })
}

export function retryGeneration(generationId: string): Promise<ImageGeneration> {
  return request<ImageGeneration>(`/image-generations/${generationId}/retry`, {
    method: 'POST', token: session.token, body: {},
  })
}

/** 复用创作估算接口取图片单价：按张计价与「AI 一键创作」保持同一口径。 */
export async function quoteImages(projectId: string, count: number): Promise<number> {
  const quote = await request<{ total: number }>('/creation-requests/quote', {
    method: 'POST', token: session.token,
    body: { projectId, counts: { titles: 0, topics: 0, descriptions: 0, images: count } },
  })
  return quote?.total ?? 0
}
