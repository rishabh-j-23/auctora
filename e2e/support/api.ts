import { randomUUID } from 'node:crypto'
import { request as playwrightRequest, type APIRequestContext } from '@playwright/test'
import { baseURL } from '../scripts/stack.mjs'

/**
 * Standalone request context for serial `beforeAll` setups: Playwright disallows reusing
 * the test-scoped `request` fixture captured in beforeAll across individual tests.
 */
export function createApiContext() {
  return playwrightRequest.newContext({ baseURL })
}

export interface ApiResult<T = any> {
  status: number
  body: T
  text: string
}

/** Thin HTTP client over Playwright's request context; token is attached when present. */
export class ApiClient {
  constructor(
    readonly request: APIRequestContext,
    readonly token?: string,
  ) {}

  withToken(token: string): ApiClient {
    return new ApiClient(this.request, token)
  }

  async send<T = any>(
    method: string,
    path: string,
    body?: unknown,
    headers: Record<string, string> = {},
  ): Promise<ApiResult<T>> {
    const response = await this.request.fetch(path, {
      method,
      headers: {
        ...(this.token ? { Authorization: `Bearer ${this.token}` } : {}),
        ...headers,
      },
      data: body,
    })
    const text = await response.text()
    let parsed: any = text
    if (text) {
      try {
        parsed = JSON.parse(text)
      } catch {
        // Non-JSON responses (e.g. JSONL export) stay as text.
      }
    }
    return { status: response.status(), body: parsed, text }
  }

  get<T = any>(path: string, headers?: Record<string, string>) {
    return this.send<T>('GET', path, undefined, headers)
  }

  post<T = any>(path: string, body?: unknown, headers?: Record<string, string>) {
    return this.send<T>('POST', path, body, headers)
  }

  put<T = any>(path: string, body?: unknown) {
    return this.send<T>('PUT', path, body)
  }

  patch<T = any>(path: string, body?: unknown) {
    return this.send<T>('PATCH', path, body)
  }

  delete<T = any>(path: string) {
    return this.send<T>('DELETE', path)
  }
}

export interface Tenant {
  name: string
  email: string
  password: string
  token: string
  workspaceId: string
  api: ApiClient
}

export const TEST_PASSWORD = 'correct-horse-42'

/** Signs up a fresh, isolated tenant and explicitly restores the demo template. */
export async function createTenant(request: APIRequestContext, label = 'e2e'): Promise<Tenant> {
  const suffix = randomUUID().slice(0, 10)
  const name = `${label} Tester`
  const email = `${label}-${suffix}@example.com`
  const api = new ApiClient(request)
  const res = await api.post('/api/auth/signup', { name, email, password: TEST_PASSWORD })
  if (res.status !== 200 || !res.body?.token) {
    throw new Error(`signup failed (${res.status}): ${res.text}`)
  }
  const tenant: Tenant = {
    name,
    email,
    password: TEST_PASSWORD,
    token: res.body.token,
    workspaceId: res.body.activeWorkspaceId,
    api: api.withToken(res.body.token),
  }
  const seeded = await tenant.api.post(`/api/workspaces/${tenant.workspaceId}/demo/reset`)
  if (seeded.status !== 200) {
    throw new Error(`demo seed failed (${seeded.status}): ${seeded.text}`)
  }
  return tenant
}

export const DRAFT_RULES = [
  {
    id: 'rule-read',
    name: 'Read-only lookups',
    effect: 'ALLOW',
    tools: ['crm.get_customer', 'billing.get_order', 'kb.search_ticket'],
    conditions: [],
  },
  {
    id: 'rule-refund-small',
    name: 'Refund up to $80',
    effect: 'ALLOW',
    tools: ['billing.issue_refund'],
    conditions: ['args.amount <= 80'],
  },
  {
    id: 'rule-refund-ask',
    name: 'Refund $80-$500 needs a human',
    effect: 'ASK',
    tools: ['billing.issue_refund'],
    conditions: ['args.amount > 80 && args.amount <= 500'],
  },
  {
    id: 'rule-refund-deny',
    name: 'Refund over $500 is blocked',
    effect: 'DENY',
    tools: ['billing.issue_refund'],
    conditions: ['args.amount > 500'],
  },
]
