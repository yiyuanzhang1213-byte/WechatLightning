export type ArticleStatus = 'PENDING' | 'GENERATING' | 'UPLOADING' | 'SAVED' | 'FAILED'
export type GenerationMode = 'LIVE' | 'DEMO'

export interface ArticleTask {
  id: number
  topic: string
  title?: string
  digest?: string
  status: ArticleStatus
  progress: number
  generationMode: GenerationMode
  contentHtml?: string
  contentPreviewHtml?: string
  thumbMediaId?: string
  draftMediaId?: string
  localDraftId?: string
  errorMessage?: string
  createdAt: string
  updatedAt: string
}

export interface GenerateArticlePayload {
  topic: string
  digest?: string
  /** 幂等键：同一次提交的失败重试复用同一个 UUID。 */
  requestId?: string
}

export interface SystemHealth {
  ok: boolean
  service?: string
  version?: string
  mode: GenerationMode
  demo: boolean
  database: 'UP' | 'DOWN'
  redis?: 'UP' | 'DOWN'
  apiKeyRequired?: boolean
  checkedAt: string
}

export class ApiError extends Error {
  status: number

  constructor(message: string, status: number) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

const API_BASE = import.meta.env.VITE_API_BASE ?? '/api'
const BAKED_API_KEY = (import.meta.env.VITE_API_KEY ?? '').trim()
const API_KEY_STORAGE_KEY = 'wl-api-key'

/** 会话级密钥（sessionStorage）优先，其次构建期注入的 VITE_API_KEY。 */
export function getApiKey(): string {
  try {
    const sessionKey = window.sessionStorage.getItem(API_KEY_STORAGE_KEY)?.trim()
    return sessionKey || BAKED_API_KEY
  } catch {
    return BAKED_API_KEY
  }
}

export function setSessionApiKey(key: string): void {
  try {
    const trimmed = key.trim()
    if (trimmed) {
      window.sessionStorage.setItem(API_KEY_STORAGE_KEY, trimmed)
    } else {
      window.sessionStorage.removeItem(API_KEY_STORAGE_KEY)
    }
  } catch {
    // sessionStorage 不可用时仅忽略本地保存；VITE_API_KEY 仍然有效。
  }
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const apiKey = getApiKey()
  if (apiKey) {
    headers.set('X-API-Key', apiKey)
  }
  if (init.body !== undefined && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }

  let response: Response
  try {
    response = await fetch(`${API_BASE}${path}`, { ...init, headers })
  } catch {
    throw new ApiError('无法连接后端服务，请确认后端已启动并检查网络。', 0)
  }
  const data = await response.json().catch(() => null)
  if (!response.ok) {
    const message = typeof data?.message === 'string' && data.message ? data.message : `HTTP ${response.status}`
    throw new ApiError(message, response.status)
  }
  return data as T
}

export function listArticles(): Promise<ArticleTask[]> {
  return request<ArticleTask[]>('/articles')
}

export function getArticle(id: number): Promise<ArticleTask> {
  return request<ArticleTask>(`/articles/${id}`)
}

export function generateArticle(payload: GenerateArticlePayload): Promise<ArticleTask> {
  return request<ArticleTask>('/articles/generate', {
    method: 'POST',
    body: JSON.stringify(payload)
  })
}

export function getHealth(): Promise<SystemHealth> {
  return request<SystemHealth>('/system/health')
}
