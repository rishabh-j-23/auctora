import { AuctoraClient, AuctoraError } from '@auctora/sdk'

const TOKEN_KEY = 'auctora.token'

/** Shared API error type from @auctora/sdk (status, code, message). */
export { AuctoraError as ApiError } from '@auctora/sdk'

const baseClient = new AuctoraClient({
  baseUrl: '',
  onUnauthorized: () => window.dispatchEvent(new CustomEvent('auctora:unauthorized')),
})

/** Returns a typed SDK client bound to the current stored human session token. */
export function client(): AuctoraClient {
  const token = getToken()
  return token ? baseClient.withHumanToken(token) : baseClient
}

export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function setToken(token: string | null) {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch {
    // storage unavailable (private mode) — session simply won't persist
  }
}

interface RequestOptions {
  method?: string
  body?: unknown
  token?: string | null
  signal?: AbortSignal
}

/** Thin UI adapter over @auctora/sdk: attaches the stored session token and signals 401s. */
export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const token = options.token !== undefined ? options.token : getToken()
  const scoped = token ? baseClient.withHumanToken(token) : baseClient
  return scoped.request<T>(options.method ?? (options.body !== undefined ? 'POST' : 'GET'), path, {
    body: options.body,
    signal: options.signal,
    auth: 'human',
  })
}

export function errorMessage(err: unknown): string {
  if (err instanceof AuctoraError) return err.message
  if (err instanceof Error) return err.message
  return 'Something went wrong.'
}

/** Downloads an authenticated GET endpoint as a file. */
export async function downloadFile(path: string, fallbackName: string) {
  const token = getToken()
  const response = await fetch(path, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  })
  if (!response.ok) {
    let message = `Download failed (${response.status})`
    try {
      const body = await response.json()
      if (body?.message) message = body.message
    } catch {
      // ignore
    }
    throw new AuctoraError(response.status, 'download_failed', message)
  }
  const blob = await response.blob()
  const disposition = response.headers.get('Content-Disposition') ?? ''
  const match = /filename="([^"]+)"/.exec(disposition)
  const name = match?.[1] ?? fallbackName
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    try {
      const area = document.createElement('textarea')
      area.value = text
      area.style.position = 'fixed'
      area.style.opacity = '0'
      document.body.appendChild(area)
      area.select()
      const ok = document.execCommand('copy')
      area.remove()
      return ok
    } catch {
      return false
    }
  }
}
