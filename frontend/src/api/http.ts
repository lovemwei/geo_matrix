import { apiBaseUrl } from '../config'

/** 后端统一错误体：稳定 code + 可展示摘要 + 处理建议。 */
export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly hint?: string

  constructor(status: number, code: string, message: string, hint?: string) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.hint = hint
  }
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  body?: unknown
  token?: string | null
  idempotencyKey?: string
  signal?: AbortSignal
}

let unauthorizedHandler: (() => void) | null = null

/** 会话失效（401）时由会话层注册统一登出，避免每个页面重复处理。 */
export function onUnauthorized(handler: () => void): void {
  unauthorizedHandler = handler
}

async function send(path: string, options: RequestOptions, accept: string): Promise<Response> {
  const headers: Record<string, string> = { Accept: accept }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`
  }
  if (options.idempotencyKey) {
    headers['Idempotency-Key'] = options.idempotencyKey
  }

  const response = await fetch(`${apiBaseUrl}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    signal: options.signal ?? AbortSignal.timeout(20000),
  })

  if (!response.ok) {
    const body = await response.json().catch(() => null) as { code?: string; message?: string; hint?: string } | null
    if (response.status === 401) {
      unauthorizedHandler?.()
    }
    throw new ApiError(
      response.status,
      body?.code ?? 'REQUEST_FAILED',
      body?.message ?? `请求失败（HTTP ${response.status}）`,
      body?.hint ?? undefined,
    )
  }

  return response
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await send(path, options, 'application/json')
  const text = await response.text()
  try {
    return JSON.parse(text) as T
  } catch {
    return null as T
  }
}

export async function requestZip(path: string, options: RequestOptions): Promise<Blob> {
  const response = await send(path, options, 'application/zip, application/json')
  return response.blob()
}

export async function requestBinary(path: string, options: RequestOptions): Promise<Blob> {
  const response = await send(path, options, 'application/octet-stream, application/json')
  return response.blob()
}

export async function requestCsv(path: string, options: RequestOptions): Promise<Blob> {
  const response = await send(path, options, 'text/csv, application/json')
  return response.blob()
}

/** 上传凭证等 multipart 请求：自动以 FormData 发送，不带 JSON Content-Type。 */
export async function requestForm<T>(path: string, form: FormData, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`
  }
  const response = await fetch(`${apiBaseUrl}${path}`, {
    method: options.method ?? 'POST',
    headers,
    body: form,
    signal: options.signal ?? AbortSignal.timeout(30000),
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null) as { code?: string; message?: string; hint?: string } | null
    if (response.status === 401) {
      unauthorizedHandler?.()
    }
    throw new ApiError(
      response.status,
      body?.code ?? 'REQUEST_FAILED',
      body?.message ?? `请求失败（HTTP ${response.status}）`,
      body?.hint ?? undefined,
    )
  }
  const text = await response.text()
  try {
    return JSON.parse(text) as T
  } catch {
    return null as T
  }
}
