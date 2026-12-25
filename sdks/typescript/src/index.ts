/**
 * @auctora/sdk — typed client for Auctora's human API and agent gateway.
 * Works in Node 22+ and browsers (uses global fetch).
 */

export interface AuctoraClientOptions {
  baseUrl: string
  humanToken?: string
  agentToken?: string
  /** Optional RFC 9449 ES256 proof generator for deployments with AUCTORA_DPOP_ENABLED=true. */
  makeDpopProof?: (method: string, htu: string, accessToken?: string) => string | Promise<string>
  fetch?: typeof fetch
}

export class AuctoraError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly body?: unknown,
  ) {
    super(message)
    this.name = 'AuctoraError'
  }
}

export interface AuthResult {
  token: string
  user: { id: string; email: string; name: string }
  workspaces: WorkspaceView[]
  activeWorkspaceId: string
}

export interface WorkspaceView {
  id: string
  name: string
  slug: string
  role: string
  createdAt: string
}

export interface AgentView {
  id: string
  workspaceId: string
  name: string
  description: string
  status: string
  clientId: string
  secretPrefix: string
}

export interface AgentCreated {
  agent: AgentView
  clientSecret: string
}

export interface TokenResponse {
  accessToken: string
  tokenType: string
  expiresIn: number
  agentId: string
  workspaceId: string
  intentId: string
}

export interface DelegatedToken extends TokenResponse {
  familyId: string
  jti: string
  parentJti: string
  depth: number
  expiresAt: string
}

export interface ActionOutcome {
  decision: 'ALLOW' | 'ASK' | 'DENY'
  tool: string
  reason?: string
  ruleId?: string
  receiptId?: string
  approvalId?: string
  result?: unknown
  intent?: { verdict: string; engine: string; reason?: string }
  [key: string]: unknown
}

export interface PolicyRule {
  id: string
  name: string
  effect: 'ALLOW' | 'ASK' | 'DENY'
  tools: string[]
  conditions: string[]
}

export interface PolicyRow {
  id: string
  name: string
  version: number
  active: boolean
  requireIntentCheck: boolean
  maxActionsPerDay: number
  maxDailyAmount: number
  rules: PolicyRule[]
}

export interface PolicyDraft {
  name: string
  requireIntentCheck?: boolean
  maxActionsPerDay?: number
  maxDailyAmount?: number
  rules: PolicyRule[]
}

export interface AuditEvent {
  id: string
  seq: number
  type: string
  occurredAt: string
  payload: Record<string, unknown>
  prevHash: string
  hash: string
}

export interface VerifyResult {
  valid: boolean
  count: number
  firstInvalidSeq?: number | null
  headHash: string
  message: string
}

export interface AuditAnchor {
  workspaceId: string
  sequence: number
  headHash: string
  signedAt: string
  algorithm: string
  signature: string
}

export interface SdkRequestOptions {
  body?: unknown
  auth?: 'human' | 'agent' | 'none'
  allowStatuses?: number[]
  rawText?: boolean
  signal?: AbortSignal
}

export class AuctoraClient {
  readonly baseUrl: string
  private readonly humanToken?: string
  private readonly agentToken?: string
  private readonly makeDpopProof?: AuctoraClientOptions['makeDpopProof']
  private readonly fetchImpl: typeof fetch

  constructor(options: AuctoraClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, '')
    this.humanToken = options.humanToken
    this.agentToken = options.agentToken
    this.makeDpopProof = options.makeDpopProof
    // Keep the global receiver in browsers: an unbound window.fetch throws "Illegal invocation".
    this.fetchImpl = options.fetch
      ?? ((input, init) => globalThis.fetch(input as Parameters<typeof globalThis.fetch>[0], init))
  }

  /** Returns a new client authenticated with a human session token. */
  withHumanToken(token: string): AuctoraClient {
    return new AuctoraClient({
      baseUrl: this.baseUrl,
      humanToken: token,
      agentToken: this.agentToken,
      makeDpopProof: this.makeDpopProof,
      fetch: this.fetchImpl,
    })
  }

  /** Returns a new client authenticated with an agent bearer token. */
  withAgentToken(token: string): AuctoraClient {
    return new AuctoraClient({
      baseUrl: this.baseUrl,
      humanToken: this.humanToken,
      agentToken: token,
      makeDpopProof: this.makeDpopProof,
      fetch: this.fetchImpl,
    })
  }

  /** Generic request escape hatch used by adapters (e.g. the bundled dashboard). */
  async request<T>(method: string, path: string, options: SdkRequestOptions = {}): Promise<T> {
    const result = await this.requestWithStatus<T>(method, path, options)
    return result.body
  }

  private async requestWithStatus<T>(
    method: string,
    path: string,
    options: SdkRequestOptions = {},
  ): Promise<{ status: number; body: T }> {
    const url = `${this.baseUrl}${path}`
    const auth = options.auth ?? (path.startsWith('/gateway/') ? 'agent' : 'human')
    const token = auth === 'agent' ? this.agentToken : auth === 'human' ? this.humanToken : undefined
    const headers: Record<string, string> = { Accept: 'application/json' }
    if (options.body !== undefined) headers['Content-Type'] = 'application/json'
    if (token) headers.Authorization = `Bearer ${token}`
    if (this.makeDpopProof) {
      headers.DPoP = await this.makeDpopProof(method, url, auth === 'agent' ? token : undefined)
    }
    let response: Response
    try {
      response = await this.fetchImpl(url, {
        method,
        headers,
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
        signal: options.signal,
      })
    } catch (err) {
      if ((err as Error)?.name === 'AbortError') throw err
      throw new AuctoraError(0, 'network_error', 'Cannot reach the Auctora server. Is the backend running?')
    }
    const text = await response.text()
    const allowed = response.ok || (options.allowStatuses?.includes(response.status) ?? false)
    if (!allowed) {
      let code = 'request_failed'
      let message = `HTTP ${response.status}`
      try {
        const parsed = JSON.parse(text)
        code = parsed.error ?? code
        message = parsed.message ?? message
      } catch {
        if (text) message = text
      }
      throw new AuctoraError(response.status, code, message, text)
    }
    let body: T
    if (options.rawText) {
      body = text as T
    } else if (!text) {
      body = undefined as T
    } else {
      try {
        body = JSON.parse(text) as T
      } catch {
        body = text as T
      }
    }
    return { status: response.status, body }
  }

  // ------------------------------------------------------------------ human auth & workspace

  signup(input: { name: string; email: string; password: string }): Promise<AuthResult> {
    return this.request('POST', '/api/auth/signup', { body: input, auth: 'none' })
  }

  login(input: { email: string; password: string }): Promise<AuthResult> {
    return this.request('POST', '/api/auth/login', { body: input, auth: 'none' })
  }

  me(): Promise<{ user: AuthResult['user']; workspaces: WorkspaceView[] }> {
    return this.request('GET', '/api/me')
  }

  listAgents(workspaceId: string): Promise<AgentView[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/agents`)
  }

  createAgent(workspaceId: string, name: string, description = ''): Promise<AgentCreated> {
    return this.request('POST', `/api/workspaces/${workspaceId}/agents`, {
      body: { name, description },
    })
  }

  rotateAgentSecret(workspaceId: string, agentId: string): Promise<AgentCreated> {
    return this.request('POST', `/api/workspaces/${workspaceId}/agents/${agentId}/rotate-secret`, {
      body: {},
    })
  }

  setAgentEnabled(workspaceId: string, agentId: string, enabled: boolean): Promise<AgentView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/agents/${agentId}/${enabled ? 'enable' : 'disable'}`, {
      body: {},
    })
  }

  // ------------------------------------------------------------------ agent token & gateway

  /** Public client-credentials exchange; DPoP proof is attached if makeDpopProof was configured. */
  exchangeAgentToken(input: { clientId: string; clientSecret: string; intent: string }): Promise<TokenResponse> {
    return this.request('POST', '/api/v1/tokens', { body: input, auth: 'none' })
  }

  /** Allows ALLOW (200), ASK (202) and DENY (403) without throwing. */
  executeAction(input: {
    tool: string
    arguments?: Record<string, unknown>
    idempotencyKey?: string
  }): Promise<{ status: number; outcome: ActionOutcome }> {
    return this.requestWithStatus<ActionOutcome>('POST', '/gateway/v1/actions', {
      body: input,
      auth: 'agent',
      allowStatuses: [202, 403],
    }).then(({ status, body }) => ({ status, outcome: body }))
  }

  delegate(input: { childAgentId: string; intent: string }): Promise<DelegatedToken> {
    return this.request('POST', '/gateway/v1/delegate', { body: input, auth: 'agent' })
  }

  revokeDelegated(jti: string): Promise<{ jti: string; revoked: number }> {
    return this.request('POST', '/gateway/v1/tokens/revoke', { body: { jti }, auth: 'agent' })
  }

  mcp<T = Record<string, unknown>>(method: string, params: Record<string, unknown> = {}, id: number | string = 1): Promise<T> {
    return this.request('POST', '/gateway/mcp', {
      body: { jsonrpc: '2.0', id, method, params },
      auth: 'agent',
    })
  }

  // ------------------------------------------------------------------ policy & audit

  getPolicy(workspaceId: string): Promise<PolicyRow> {
    return this.request('GET', `/api/workspaces/${workspaceId}/policy`)
  }

  updatePolicy(workspaceId: string, draft: PolicyDraft): Promise<PolicyRow> {
    return this.request('PUT', `/api/workspaces/${workspaceId}/policy`, { body: draft })
  }

  copilot(workspaceId: string, description: string): Promise<Record<string, unknown>> {
    return this.request('POST', `/api/workspaces/${workspaceId}/policy/copilot`, {
      body: { description },
    })
  }

  getShadow(workspaceId: string): Promise<PolicyDraft | null> {
    return this.request('GET', `/api/workspaces/${workspaceId}/policy/shadow`)
  }

  updateShadow(workspaceId: string, draft: PolicyDraft): Promise<PolicyDraft> {
    return this.request('PUT', `/api/workspaces/${workspaceId}/policy/shadow`, { body: draft })
  }

  clearShadow(workspaceId: string): Promise<{ cleared: boolean }> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/policy/shadow`)
  }

  approve(workspaceId: string, approvalId: string, note?: string): Promise<Record<string, unknown>> {
    return this.request('POST', `/api/workspaces/${workspaceId}/approvals/${approvalId}/approve`, {
      body: note ? { note } : {},
    })
  }

  audit(workspaceId: string, limit = 100): Promise<AuditEvent[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/audit?limit=${limit}`)
  }

  verifyAudit(workspaceId: string): Promise<VerifyResult> {
    return this.request('POST', `/api/workspaces/${workspaceId}/audit/verify`, { body: {} })
  }

  auditAnchor(workspaceId: string): Promise<AuditAnchor> {
    return this.request('GET', `/api/workspaces/${workspaceId}/audit/anchor`)
  }

  verifyAuditAnchor(
    workspaceId: string,
    anchor: Pick<AuditAnchor, 'sequence' | 'headHash' | 'signedAt' | 'signature'>,
  ): Promise<Record<string, unknown>> {
    return this.request('POST', `/api/workspaces/${workspaceId}/audit/anchor/verify`, { body: anchor })
  }

  exportAudit(workspaceId: string): Promise<string> {
    return this.request('GET', `/api/workspaces/${workspaceId}/audit/export`, { rawText: true })
  }
}
