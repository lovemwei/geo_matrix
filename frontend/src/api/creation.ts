import { request } from './http'
import { session } from '../stores/session'

export interface Counts {
  titles: number
  topics: number
  descriptions: number
  images: number
}

export interface Quote {
  unitPrices: Record<string, number>
  subtotals: Record<string, number>
  total: number
  available: number
  frozen: number
}

export interface CreationJob {
  id: string
  type: string
  requestedCount: number
  succeededCount: number
  status: string
  estimatedGrain: number
  settledGrain: number
  attempts: number
  lastError: string | null
}

export interface PromptRef {
  templateId: string
  version: number
}

export interface CreationRequest {
  id: string
  projectId: string
  knowledgeBaseId: string
  knowledgeVersion: number
  businessWords: string
  regionMode: string
  city: string | null
  brandName: string
  counts: Counts
  descriptionLength: number
  imageSpec: string | null
  status: string
  estimatedGrain: number
  reservedGrain: number
  settledGrain: number
  createdAt: string
  updatedAt: string | null
  jobs: CreationJob[]
  promptVersions: Record<string, PromptRef>
}

export interface TextResourceItem {
  id: string
  projectId: string
  groupId: string | null
  kind: string
  /** 可选业务分类（品牌词/长尾词/同城等），为空表示未归类 */
  category: string | null
  content: string
  source: string
  creationJobId: string | null
  outputNo: number | null
  status: string
  createdAt: string
}

export interface ResourceGroupItem {
  id: string
  projectId: string
  kind: string
  name: string
  createdAt: string
}

export interface WalletView {
  available: number
  frozen: number
}

export interface LedgerEntry {
  id: string
  businessKey: string
  action: string
  amount: number
  availableAfter: number
  frozenAfter: number
  refType: string | null
  refId: string | null
  detail: string | null
  createdAt: string
}

export function quote(projectId: string, counts: Counts): Promise<Quote> {
  return request<Quote>('/creation-requests/quote', {
    method: 'POST', token: session.token, body: { projectId, counts },
  })
}

export function createRequest(payload: {
  projectId: string
  knowledgeBaseId: string
  businessWords: string
  regionMode: string
  city: string | null
  brandName: string
  counts: Counts
  descriptionLength: number
  imageSpec: string
  promptVersions?: Record<string, PromptRef>
}): Promise<CreationRequest> {
  return request<CreationRequest>('/creation-requests', {
    method: 'POST', token: session.token, idempotencyKey: `creation-${crypto.randomUUID()}`, body: payload,
  })
}

export function listRequests(projectId: string, status?: string): Promise<CreationRequest[]> {
  const query = new URLSearchParams({ projectId })
  if (status) query.set('status', status)
  return request<CreationRequest[]>(`/creation-requests?${query.toString()}`, { token: session.token })
}

export function retryJob(jobId: string): Promise<CreationJob> {
  return request<CreationJob>(`/creation-jobs/${jobId}/retry`, { method: 'POST', token: session.token, body: {} })
}

export const jobTypeLabels: Record<string, string> = {
  TITLE: '标题', TOPIC: '话题', DESCRIPTION: '描述', IMAGE: '图片',
}
export const requestStatusLabels: Record<string, string> = {
  PENDING: '待处理', RUNNING: '生成中', SUCCEEDED: '全部成功', PARTIAL: '部分成功', FAILED: '失败',
}
