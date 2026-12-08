import { request, requestBinary, requestCsv, requestForm, requestZip } from './http'
import { session } from '../stores/session'

export interface PreviewCandidate {
  index: string
  scheduledLocal: string
  scheduledAt: string
  accountId: string
  accountName: string
  draftId: string | null
  draftVersion: number | null
  revisionId: string | null
  draftTitle: string | null
  conflicts: string[]
  messages: string[]
  draftSnapshot: {
    title: string
    topics: string[]
    description: string
    mediaIds: string[]
    promotionArea: string | null
  } | null
}

export interface PreviewResponse {
  id: string
  planId: string
  planRevision: number
  status: string
  timezone: string
  candidateCount: number
  conflictCount: number
  createdAt: string
  expiresAt: string
  conflictSummary: Record<string, number>
  candidates: PreviewCandidate[]
  imageCapacity: { required: number; available: number; remaining: number } | null
  grouped: boolean
}

export interface ConfirmedItem {
  id: string
  accountId: string
  accountName: string
  draftId: string
  draftVersion: number
  scheduledAt: string
  scheduledLocal: string
  status: string
}

export interface ConfirmResponse {
  previewId: string
  planId: string
  status: string
  createdItems: number
  skippedItems: number
  items: ConfirmedItem[]
}

export function createPreview(planId: string, planRevision: number): Promise<PreviewResponse> {
  return request<PreviewResponse>(`/publish-plans/${planId}/preview`, {
    method: 'POST', token: session.token, body: { planRevision },
  })
}

export function confirmPreview(previewId: string, planRevision: number,
  acceptedSkippedCandidateIds: string[]): Promise<ConfirmResponse> {
  return request<ConfirmResponse>(`/publish-previews/${previewId}/confirm`, {
    method: 'POST', token: session.token, idempotencyKey: `confirm-${previewId}`,
    body: { planRevision, acceptedSkippedCandidateIds },
  })
}
export interface AttemptView {
  attemptNo: number
  result: string
  externalId: string | null
  receiptUrl: string | null
  receiptNote: string | null
  error: string | null
  eventId: string | null
  channel: string | null
  leaseEpoch: number | null
  startedAt: string
  finishedAt: string | null
}

export interface RecordDetail {
  id: string
  planId: string
  planName: string
  mode: string
  draftId: string
  draftTitle: string
  draftVersion: number
  accountId: string
  accountName: string
  channel: string
  contentType: string
  scheduledAt: string
  scheduledLocal: string
  status: string
  attempts: number
  lastError: string | null
  finishedAt: string | null
  publishedAt: string | null
  receiptUrl: string | null
  externalId: string | null
  searchEvidenceCount: number
  purpose: string
}

export interface EvidenceView {
  id: string
  kind: string
  keyword: string | null
  channel: string | null
  region: string | null
  capturedAt: string | null
  source: string
  note: string | null
  objectKey: string | null
  createdAt: string
}

export interface RecordView {
  detail: RecordDetail
  attempts: AttemptView[]
}

export const recordBuckets = {
  CONFIRMED: '已确认发布',
  SIMULATED: '模拟成功',
  PENDING: '待执行及执行中',
  MANUAL: '待人工处理',
  EXCEPTION: '失败及阻塞',
  UNKNOWN: '待确认',
} as const

export type RecordBucket = keyof typeof recordBuckets

export const publishStatusLabels: Record<string, string> = {
  PENDING: '待发布', MANUAL_REQUIRED: '待人工处理', RUNNING: '发布中',
  SUCCEEDED: '成功', FAILED: '失败', SKIPPED: '已跳过', CANCELED: '已取消',
  UNKNOWN: '待确认', BLOCKED: '阻塞', SUBMITTED: '已提交', RETRY_WAIT: '等待重试',
  LEASED: '已认领', DISPATCHING: '正在提交',
}

export interface WorkbenchSummary {
  date: string
  timezone: string
  counts: Partial<Record<RecordBucket, number>>
  recent: RecordDetail[]
  availableAccounts: number
  unavailableAccounts: number
}

export function loadWorkbench(projectId: string, date: string, signal: AbortSignal): Promise<WorkbenchSummary> {
  const query = new URLSearchParams({ projectId })
  if (date) query.set('date', date)
  return request<WorkbenchSummary>(`/workbench?${query}`, { token: session.token, signal })
}

export function listRecords(projectId: string, filters: {
  status: string; contentType: string; date: string; bucket: string; beforeId: string; limit: number
},
  signal?: AbortSignal): Promise<RecordView[]> {
  const query = new URLSearchParams({ projectId, limit: String(filters.limit) })
  if (filters.status) query.set('status', filters.status)
  if (filters.contentType) query.set('contentType', filters.contentType)
  if (filters.date) query.set('date', filters.date)
  if (filters.bucket) query.set('bucket', filters.bucket)
  if (filters.beforeId) query.set('beforeId', filters.beforeId)
  return request<RecordView[]>(`/publish-records?${query.toString()}`, { token: session.token, signal })
}

export function exportDelivery(projectId: string, from: string, to: string, signal: AbortSignal): Promise<Blob> {
  return requestCsv('/delivery-exports', { method: 'POST', token: session.token, body: { projectId, from, to }, signal })
}

export function submitReceipt(itemId: string, payload: {
  result: string; receiptUrl?: string | null; note?: string | null; externalId?: string | null; publishedAt?: string | null
}): Promise<RecordView> {
  return request<RecordView>(`/publish-items/${itemId}/receipt`, {
    method: 'POST', token: session.token, body: payload,
  })
}

export function batchReceipt(itemIds: string[], receipt: {
  result: string; receiptUrl?: string | null; note?: string | null; externalId?: string | null; publishedAt?: string | null
}): Promise<RecordView[]> {
  return request<RecordView[]>('/publish-items/batch-receipt', {
    method: 'POST', token: session.token, body: { itemIds, receipt },
  })
}

export function reconcileItem(itemId: string, payload: {
  conclusion: string; reason?: string | null; externalId?: string | null; receiptUrl?: string | null; publishedAt?: string | null
}): Promise<RecordView> {
  return request<RecordView>(`/publish-items/${itemId}/reconcile`, {
    method: 'POST', token: session.token, body: payload,
  })
}

export function downloadMaterials(itemId: string): Promise<Blob> {
  return requestZip(`/publish-items/${itemId}/materials`, {
    token: session.token, signal: AbortSignal.timeout(120000),
  })
}

export function retryItem(itemId: string): Promise<RecordView> {
  return request<RecordView>(`/publish-items/${itemId}/retry`, {
    method: 'POST', token: session.token, body: {},
  })
}

export function skipItem(itemId: string): Promise<RecordView> {
  return request<RecordView>(`/publish-items/${itemId}/skip`, {
    method: 'POST', token: session.token, body: {},
  })
}

export interface BatchReconcileItem {
  itemId: string
  conclusion: string
  reason?: string | null
  externalId?: string | null
  receiptUrl?: string | null
  publishedAt?: string | null
}

export function batchReconcile(items: BatchReconcileItem[]): Promise<RecordView[]> {
  return request<RecordView[]>('/publish-items/batch-reconcile', {
    method: 'POST', token: session.token, body: { items },
  })
}

export function batchRetry(itemIds: string[]): Promise<RecordView[]> {
  return request<RecordView[]>('/publish-items/batch-retry', {
    method: 'POST', token: session.token, body: { itemIds },
  })
}

export function listEvidence(itemId: string): Promise<EvidenceView[]> {
  return request<EvidenceView[]>(`/publish-items/${itemId}/evidence`, { token: session.token })
}

export function downloadEvidence(evidenceId: string): Promise<Blob> {
  return requestBinary(`/publish-evidence/${evidenceId}/download`, { token: session.token })
}

export function uploadEvidence(itemId: string, form: FormData): Promise<EvidenceView> {
  return requestForm<EvidenceView>(`/publish-items/${itemId}/evidence`, form, { token: session.token })
}

export function deleteEvidence(evidenceId: string): Promise<{ deleted: boolean }> {
  return request<{ deleted: boolean }>(`/publish-evidence/${evidenceId}`, {
    method: 'DELETE', token: session.token,
  })
}
