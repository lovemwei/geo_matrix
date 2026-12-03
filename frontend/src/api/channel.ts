import { request } from './http'
import { session } from '../stores/session'

/** 渠道账号：人工登记与官方授权共用一条记录，authProvider/authExpiresAt 仅授权完成后有值。 */
export interface ChannelAccount {
  id: string
  projectId: string
  channel: string
  accountIdentifier: string
  displayName: string
  homeUrl: string | null
  source: string
  authStatus: string
  publishEnabled: boolean
  dailyLimit: number
  status: string
  authExpiresAt: string | null
  authProvider: string | null
  createdAt: string
  updatedAt: string | null
}

export interface StartAuthorizationResult {
  authorizationId: string
  authorizeUrl: string
  state: string
  expiresAt: string
}

/** 发起官方授权，返回平台授权地址与一次性状态；完成授权时必须回带该状态。 */
export function startAuthorization(projectId: string, accountId: string): Promise<StartAuthorizationResult> {
  return request<StartAuthorizationResult>('/channel-authorizations', {
    method: 'POST', token: session.token, body: { projectId, accountId },
  })
}

/** 提交授权码：用平台返回的授权码换取令牌并激活账号。 */
export function completeAuthorization(
  authorizationId: string, code: string, state: string,
): Promise<ChannelAccount> {
  return request<ChannelAccount>(`/channel-authorizations/${authorizationId}/complete`, {
    method: 'POST', token: session.token, body: { code, state },
  })
}
