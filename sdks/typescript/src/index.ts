/**
 * @auctora/sdk — typed client for Auctora's human API and agent gateway.
 * Works in Node 22+ and browsers (uses global fetch).
 */

export interface AuctoraClientOptions {
  baseUrl: string
  humanToken?: string
  agentToken?: string
  /** Optional RFC 9449 ES256 proof generator for deployments with DPoP enabled in Settings. */
  makeDpopProof?: (method: string, htu: string, accessToken?: string) => string | Promise<string>
  /** Called when a request with a bearer token receives 401 (e.g. to clear UI session state). */
  onUnauthorized?: () => void
  fetch?: typeof fetch
}

export interface InstanceSettings {
  tokenTtlSeconds: number
  approvalTtlSeconds: number
  delegationMaxDepth: number
  dpopEnabled: boolean
  maxBodyBytes: number
  auditExportUrl: string
  auditExportSecretConfigured: boolean
  auditExportIntervalSeconds: number
  auditExportInitialDelaySeconds: number
  auditExportBatchSize: number
  oauthRedirectUri: string
  oauthStateTtlSeconds: number
}

export interface OAuthProviderView {
  name: string
  clientId: string
  scopes: string
  authorizeUrl: string
  tokenUrl: string
  userInfoUrl: string
  revokeUrl: string
  apiBaseUrl: string
  enabled: boolean
  updatedAt: string
}

export interface OidcSettings {
  enabled: boolean
  issuerUri: string
  clientId: string
  scopes: string
  emailClaim: string
  nameClaim: string
  autoProvision: boolean
  loginLabel: string
  clientSecretConfigured: boolean
}

export type OidcSettingsUpdate = Partial<Omit<OidcSettings, 'clientSecretConfigured'>> & {
  clientSecret?: string
}

export interface OAuthProviderInput {
  clientId: string
  clientSecret?: string
  scopes?: string
  authorizeUrl: string
  tokenUrl: string
  userInfoUrl?: string
  revokeUrl?: string
  apiBaseUrl?: string
  enabled?: boolean
}

export type SettingsUpdate = Partial<Omit<InstanceSettings, 'auditExportSecretConfigured'>> & {
  auditExportSecret?: string
}

export interface OAuthConnection {
  credentialId: string
  provider: string
  name: string
  hint: string
  createdAt: string
}

export interface AuthOptions {
  oidcEnabled: boolean
  oidcLabel: string
  oidcStartUrl: string
}

export interface OAuthStart {
  provider: string
  state: string
  authorizationUrl: string
  expiresAt: string
}

export interface CopilotSuggestion {
  engine: string
  description: string
  draft: PolicyDraft
  dryRun: Array<{ tool: string; args?: Record<string, unknown>; effect: string; ruleId: string | null; reason: string }>
  notes: string[]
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

export interface ShadowConfig extends PolicyDraft {
  createdBy: string
  createdAt: string
}

export interface PolicyTestRequest {
  tool: string
  args?: Record<string, unknown>
  agentId?: string
  name?: string
  requireIntentCheck?: boolean
  maxActionsPerDay?: number
  maxDailyAmount?: number
  rules?: PolicyRule[]
}

export interface PolicyTestResult {
  effect: 'ALLOW' | 'ASK' | 'DENY'
  ruleId: string | null
  ruleName: string | null
  reason: string
  intentCheckApplies: boolean
  notes: string[]
}

export interface ToolView {
  id: string
  workspaceId: string
  name: string
  title: string
  description: string
  category: string
  riskLevel: string
  inputSchema: Record<string, unknown> | null
  credentialId: string | null
  enabled: boolean
  builtin: boolean
  targetUrl: string | null
  httpMethod: string | null
}

export interface ToolInput {
  name: string
  title?: string
  description?: string
  category?: string
  riskLevel?: string
  inputSchema?: Record<string, unknown>
  credentialId?: string | null
  enabled?: boolean
  targetUrl?: string
  httpMethod?: string
}

export interface CredentialView {
  id: string
  name: string
  kind: string
  hint: string
  createdAt: string
  rotatedAt: string | null
}

export interface CredentialInput {
  name: string
  kind: string
  value: string
}

export interface LlmSettingsView {
  provider: string | null
  model: string | null
  baseUrl: string | null
  configured: boolean
  keyHint: string | null
  updatedAt: string | null
}

export interface SaveLlmSettingsInput {
  provider: string
  model: string
  apiKey?: string
  baseUrl?: string
}

export interface WorkspaceMember {
  id: string
  email: string
  name: string
  role: string
  createdAt: string
}

export interface WorkspaceDetail {
  workspace: WorkspaceView
  role: string
  members: WorkspaceMember[]
}

export interface WorkspaceOverview {
  agentsTotal: number
  agentsActive: number
  pendingApprovals: number
  toolsEnabled: number
  auditEvents: number
  llmConfigured: boolean
  usage: Record<string, unknown>
  policy: Record<string, unknown>
  recentEvents: Array<{
    id: string
    seq: number
    type: string
    occurredAt: string
    payload: Record<string, unknown>
  }>
  workspace: { id: string; name: string; slug: string; createdAt: string } | null
  role?: string | null
}

export interface PlaygroundScenario {
  id: string
  title: string
  description: string
  prompt: string
  requiresApproval: boolean
}

export interface PlaygroundScenarioCatalog {
  scenarios: PlaygroundScenario[]
  llmConfigured: boolean
}

export interface PlaygroundSessionSummary {
  id: string
  workspaceId: string
  agentId: string
  agentName: string | null
  title: string
  status: string
  pendingApprovalId: string | null
  createdAt: string
  updatedAt: string
}

export interface PlaygroundSessionView extends PlaygroundSessionSummary {
  scenario: string | null
  entries: Array<Record<string, unknown>>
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
  private readonly onUnauthorized?: () => void
  private readonly fetchImpl: typeof fetch

  constructor(options: AuctoraClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, '')
    this.humanToken = options.humanToken
    this.agentToken = options.agentToken
    this.makeDpopProof = options.makeDpopProof
    this.onUnauthorized = options.onUnauthorized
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
      onUnauthorized: this.onUnauthorized,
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
      onUnauthorized: this.onUnauthorized,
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
    if (response.status === 401 && token) this.onUnauthorized?.()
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

  signup(input: { name: string; email: string; password: string; workspaceName?: string }): Promise<AuthResult> {
    return this.request('POST', '/api/auth/signup', { body: input, auth: 'none' })
  }

  login(input: { email: string; password: string }): Promise<AuthResult> {
    return this.request('POST', '/api/auth/login', { body: input, auth: 'none' })
  }

  /** Stateless logout hook; the client should discard its human token. */
  logout(): Promise<{ ok: boolean }> {
    return this.request('POST', '/api/auth/logout', { body: {} })
  }

  authOptions(): Promise<AuthOptions> {
    return this.request('GET', '/api/public/auth-options', { auth: 'none' })
  }

  exchangeOidcCode(code: string): Promise<AuthResult> {
    return this.request('POST', '/api/auth/oidc/exchange', { body: { code }, auth: 'none' })
  }

  me(): Promise<{ user: AuthResult['user']; workspaces: WorkspaceView[] }> {
    return this.request('GET', '/api/me')
  }

  getWorkspaces(): Promise<WorkspaceView[]> {
    return this.request('GET', '/api/workspaces')
  }

  createWorkspace(name: string): Promise<WorkspaceView> {
    return this.request('POST', '/api/workspaces', { body: { name } })
  }

  getWorkspace(workspaceId: string): Promise<WorkspaceDetail> {
    return this.request('GET', `/api/workspaces/${workspaceId}`)
  }

  renameWorkspace(workspaceId: string, name: string): Promise<{ workspace: WorkspaceView }> {
    return this.request('PATCH', `/api/workspaces/${workspaceId}`, { body: { name } })
  }

  getWorkspaceMembers(workspaceId: string): Promise<WorkspaceMember[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/members`)
  }

  getOverview(workspaceId: string): Promise<WorkspaceOverview> {
    return this.request('GET', `/api/workspaces/${workspaceId}/overview`)
  }

  // ------------------------------------------------------------------ tools & credentials

  getTools(workspaceId: string): Promise<ToolView[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/tools`)
  }

  createTool(workspaceId: string, input: ToolInput): Promise<ToolView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/tools`, { body: input })
  }

  updateTool(workspaceId: string, toolId: string, input: ToolInput): Promise<ToolView> {
    return this.request('PUT', `/api/workspaces/${workspaceId}/tools/${toolId}`, { body: input })
  }

  deleteTool(workspaceId: string, toolId: string): Promise<{ ok: boolean }> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/tools/${toolId}`)
  }

  setToolEnabled(workspaceId: string, toolId: string, enabled: boolean): Promise<ToolView> {
    return this.request('PATCH', `/api/workspaces/${workspaceId}/tools/${toolId}`, { body: { enabled } })
  }

  getCredentials(workspaceId: string): Promise<CredentialView[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/credentials`)
  }

  createCredential(workspaceId: string, input: CredentialInput): Promise<CredentialView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/credentials`, { body: input })
  }

  deleteCredential(workspaceId: string, credentialId: string): Promise<void> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/credentials/${credentialId}`)
  }

  // ------------------------------------------------------------------ LLM settings

  getLlmSettings(workspaceId: string): Promise<LlmSettingsView> {
    return this.request('GET', `/api/workspaces/${workspaceId}/llm`)
  }

  saveLlmSettings(workspaceId: string, input: SaveLlmSettingsInput): Promise<LlmSettingsView> {
    return this.request('PUT', `/api/workspaces/${workspaceId}/llm`, { body: input })
  }

  deleteLlmSettings(workspaceId: string): Promise<{ ok: boolean }> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/llm`)
  }

  testLlmSettings(workspaceId: string): Promise<{ ok: boolean; reply: string }> {
    return this.request('POST', `/api/workspaces/${workspaceId}/llm/test`, { body: {} })
  }

  // ------------------------------------------------------------------ playground

  getPlaygroundScenarios(workspaceId: string): Promise<PlaygroundScenarioCatalog> {
    return this.request('GET', `/api/workspaces/${workspaceId}/playground/scenarios`)
  }

  getPlaygroundSessions(workspaceId: string): Promise<PlaygroundSessionSummary[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/playground/sessions`)
  }

  createPlaygroundSession(
    workspaceId: string,
    input: { agentId?: string; title?: string } = {},
  ): Promise<PlaygroundSessionView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/playground/sessions`, { body: input })
  }

  getPlaygroundSession(workspaceId: string, sessionId: string): Promise<PlaygroundSessionView> {
    return this.request('GET', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}`)
  }

  deletePlaygroundSession(workspaceId: string, sessionId: string): Promise<void> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}`)
  }

  runPlaygroundScenario(
    workspaceId: string,
    sessionId: string,
    scenarioId: string,
  ): Promise<PlaygroundSessionView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}/scenarios/${scenarioId}`, {
      body: {},
    })
  }

  sendPlaygroundMessage(
    workspaceId: string,
    sessionId: string,
    content: string,
  ): Promise<PlaygroundSessionView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}/messages`, {
      body: { content },
    })
  }

  decidePlaygroundSession(
    workspaceId: string,
    sessionId: string,
    input: { approve: boolean; note?: string },
  ): Promise<PlaygroundSessionView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}/decision`, {
      body: input,
    })
  }

  resumePlaygroundSession(workspaceId: string, sessionId: string): Promise<PlaygroundSessionView> {
    return this.request('POST', `/api/workspaces/${workspaceId}/playground/sessions/${sessionId}/resume`, {
      body: {},
    })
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

  /** Full version history of policies for a workspace. */
  getPolicyVersions(workspaceId: string): Promise<PolicyRow[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/policies`)
  }

  updatePolicy(workspaceId: string, draft: PolicyDraft): Promise<PolicyRow> {
    return this.request('PUT', `/api/workspaces/${workspaceId}/policy`, { body: draft })
  }

  /** Dry-runs a tool call against draft rules or the active policy without executing or auditing. */
  testPolicy(workspaceId: string, input: PolicyTestRequest): Promise<PolicyTestResult> {
    return this.request('POST', `/api/workspaces/${workspaceId}/policy/test`, { body: input })
  }

  copilot(workspaceId: string, description: string): Promise<CopilotSuggestion> {
    return this.request('POST', `/api/workspaces/${workspaceId}/policy/copilot`, {
      body: { description },
    })
  }

  getShadow(workspaceId: string): Promise<ShadowConfig | null> {
    return this.request('GET', `/api/workspaces/${workspaceId}/policy/shadow`)
  }

  updateShadow(workspaceId: string, draft: PolicyDraft): Promise<ShadowConfig> {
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

  deny(workspaceId: string, approvalId: string, note?: string): Promise<Record<string, unknown>> {
    return this.request('POST', `/api/workspaces/${workspaceId}/approvals/${approvalId}/deny`, {
      body: note ? { note } : {},
    })
  }

  /** Agent-side poll for the status/result of its own approval request. */
  pollApproval(approvalId: string): Promise<Record<string, unknown>> {
    return this.request('GET', `/gateway/v1/approvals/${approvalId}`)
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

  // ------------------------------------------------------------------ instance settings & OAuth

  getSettings(): Promise<InstanceSettings> {
    return this.request('GET', '/api/settings')
  }

  updateSettings(update: SettingsUpdate): Promise<InstanceSettings> {
    return this.request('PUT', '/api/settings', { body: update })
  }

  oauthProviders(): Promise<OAuthProviderView[]> {
    return this.request('GET', '/api/oauth/providers')
  }

  upsertOAuthProvider(name: string, input: OAuthProviderInput): Promise<OAuthProviderView> {
    return this.request('PUT', `/api/oauth/providers/${name}`, { body: input })
  }

  deleteOAuthProvider(name: string): Promise<{ deleted: boolean; name: string }> {
    return this.request('DELETE', `/api/oauth/providers/${name}`)
  }

  getOidcSettings(): Promise<OidcSettings> {
    return this.request('GET', '/api/oidc/settings')
  }

  updateOidcSettings(update: OidcSettingsUpdate): Promise<OidcSettings> {
    return this.request('PUT', '/api/oidc/settings', { body: update })
  }

  listOAuthConnections(workspaceId: string): Promise<OAuthConnection[]> {
    return this.request('GET', `/api/workspaces/${workspaceId}/oauth`)
  }

  startOAuth(workspaceId: string, provider: string): Promise<OAuthStart> {
    return this.request('POST', `/api/workspaces/${workspaceId}/oauth/${provider}/start`, { body: {} })
  }

  disconnectOAuth(workspaceId: string, provider: string): Promise<{ disconnected: boolean; provider: string }> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/oauth/${provider}`)
  }

  demoStatus(workspaceId: string): Promise<{ demoDataPresent: boolean; seededCredentialPresent: boolean }> {
    return this.request('GET', `/api/workspaces/${workspaceId}/demo`)
  }

  deleteDemoData(workspaceId: string): Promise<{ ok: boolean; message: string }> {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/demo`)
  }

  resetDemoData(workspaceId: string): Promise<{ ok: boolean; message: string }> {
    return this.request('POST', `/api/workspaces/${workspaceId}/demo/reset`, { body: {} })
  }

  // ------------------------------------------------------------------ team & RBAC

  getTeam(workspaceId: string): Promise<{
    team: { id: string; name: string; createdBy: string; createdAt: string }
    members: Array<{ userId: string; email: string; name: string; role: string; createdAt: string }>
    roles: Array<{ name: string; description: string }>
    role: string
  }> {
    return this.request('GET', `/api/workspaces/${workspaceId}/team`)
  }

  addTeamMember(workspaceId: string, input: {
    email: string; name?: string; password?: string; role?: 'OWNER' | 'ADMIN' | 'MEMBER'
  }): Promise<{ member: Record<string, unknown>; generatedPassword?: string }> {
    return this.request('POST', `/api/workspaces/${workspaceId}/team/members`, { body: input })
  }

  changeMemberRole(workspaceId: string, userId: string, role: 'OWNER' | 'ADMIN' | 'MEMBER') {
    return this.request('PATCH', `/api/workspaces/${workspaceId}/team/members/${userId}`, { body: { role } })
  }

  removeTeamMember(workspaceId: string, userId: string) {
    return this.request('DELETE', `/api/workspaces/${workspaceId}/team/members/${userId}`)
  }
}
