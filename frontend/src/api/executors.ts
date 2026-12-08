import { request } from './http'
import { session } from '../stores/session'

export interface ExecutorGrant {
  accountId: string
  accountName: string
  accountIdentifier: string
  channel: string
  status: string
}

export interface ExecutorDevice {
  id: string
  name: string
  platform: string
  version: string | null
  status: string
  online: boolean
  lastHeartbeatAt: string | null
  lastError: string | null
  createdAt: string
  grants: ExecutorGrant[]
}

export interface PairCodeResult {
  code: string
  expiresAt: string
  accountIds: string[]
}

export function listExecutors(projectId: string, signal?: AbortSignal): Promise<ExecutorDevice[]> {
  return request<ExecutorDevice[]>(`/executors?projectId=${encodeURIComponent(projectId)}`, {
    token: session.token, signal,
  })
}

export function issuePairCode(projectId: string, accountIds: string[]): Promise<PairCodeResult> {
  return request<PairCodeResult>('/executors/pair-codes', {
    method: 'POST', token: session.token, body: { projectId, accountIds },
  })
}

export function updateExecutorGrants(deviceId: string, accountIds: string[]): Promise<ExecutorDevice> {
  return request<ExecutorDevice>(`/executors/${deviceId}/grants`, {
    method: 'PUT', token: session.token, body: { accountIds },
  })
}

export function revokeExecutor(deviceId: string): Promise<ExecutorDevice> {
  return request<ExecutorDevice>(`/executors/${deviceId}/revoke`, {
    method: 'POST', token: session.token, body: {},
  })
}

/** 终端计划启动：READY → ACTIVE，服务端复核设备在线、版本与账号授权范围。 */
export function startTerminalPlan(planId: string, deviceId: string): Promise<{ id: string; status: string; canceledItems: number }> {
  return request<{ id: string; status: string; canceledItems: number }>(`/publish-plans/${planId}/start`, {
    method: 'POST', token: session.token, body: { deviceId },
  })
}
