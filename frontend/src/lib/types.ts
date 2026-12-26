export interface User {
  id: string
  email: string
  name: string
}

export interface Workspace {
  id: string
  name: string
  slug: string
  role: string
  createdAt: string
}

export interface AuthResult {
  token: string
  user: User
  workspaces: Workspace[]
  activeWorkspaceId: string
}

export interface MeView {
  user: User
  workspaces: Workspace[]
}

export interface Overview {
  agentsTotal: number
  agentsActive: number
  pendingApprovals: number
  toolsEnabled: number
  auditEvents: number
  llmConfigured: boolean
  usage: { actionCount: number; amountSum: number; maxActionsPerDay?: number; maxDailyAmount?: number; [k: string]: unknown }
  policy: {
    id?: string
    name?: string
    version?: number
    requireIntentCheck?: boolean
    maxActionsPerDay?: number
    maxDailyAmount?: number
    ruleCount?: number
    missing?: boolean
  }
  recentEvents: AuditEvent[]
  workspace: { id: string; name: string; slug: string; createdAt: string } | null
  role: string
}

export interface Agent {
  id: string
  workspaceId: string
  name: string
  description: string | null
  ownerUserId: string | null
  status: 'ACTIVE' | 'DISABLED' | string
  clientId: string
  secretPrefix: string
  createdAt: string
  updatedAt: string
}

export interface AgentCreated {
  agent: Agent
  clientSecret: string
}

export interface Tool {
  id: string
  workspaceId: string
  name: string
  title: string
  description: string
  category: 'READ' | 'WRITE' | string
  riskLevel: string
  inputSchema: Record<string, unknown>
  credentialId: string | null
  enabled: boolean
  builtin: boolean
  targetUrl: string | null
  httpMethod: string | null
}

export interface Credential {
  id: string
  name: string
  kind: string
  hint: string
  createdAt: string
  rotatedAt: string | null
}

export interface PolicyRule {
  id?: string | null
  name: string
  effect: 'ALLOW' | 'ASK' | 'DENY' | string
  tools: string[]
  conditions: string[]
}

export interface Policy {
  id: string
  workspaceId: string
  name: string
  version: number
  active: boolean
  requireIntentCheck: boolean
  maxActionsPerDay: number
  maxDailyAmount: number
  rules: PolicyRule[]
  createdAt: string
  createdBy: string | null
}

export interface PolicyTestResult {
  effect: 'ALLOW' | 'ASK' | 'DENY' | string
  ruleId: string | null
  ruleName: string | null
  reason: string
  intentCheckApplies: boolean
  notes: string[]
}

export interface IntentInfo {
  verdict: 'ALIGNED' | 'ESCALATE' | string
  confidence: number
  reason: string
  flags: string[]
  engine: string
  mode: string
  runId: string | null
}

export interface Approval {
  id: string
  workspaceId: string
  agentId: string
  agentName: string | null
  toolId: string | null
  toolName: string
  args: Record<string, unknown>
  actionHash: string
  title: string
  reason: string
  intentText: string | null
  intentVerdict: string | null
  intentReason: string | null
  policyId: string
  policyVersion: number | null
  tokenJti: string | null
  status: 'PENDING' | 'APPROVED' | 'EXECUTED' | 'FAILED' | 'DENIED' | 'EXPIRED' | 'CANCELLED' | string
  requestedBy: string | null
  requestedByName: string | null
  decidedBy: string | null
  decidedByName: string | null
  decidedAt: string | null
  decisionNote: string | null
  result: Record<string, unknown> | null
  createdAt: string
  expiresAt: string
}

export interface AuditEvent {
  id: string
  seq: number
  type: string
  occurredAt: string
  payload: Record<string, unknown>
  prevHash?: string
  hash?: string
}

export interface VerifyResult {
  valid: boolean
  count: number
  firstInvalidSeq: number | null
  headHash: string | null
  message: string
}

export interface LlmSettings {
  provider: 'OPENAI' | 'ANTHROPIC' | 'OPENAI_COMPATIBLE' | 'OPENCODE_GO' | (string & {})
  model: string | null
  baseUrl: string | null
  configured: boolean
  keyHint: string | null
  updatedAt: string | null
}

export interface Scenario {
  id: string
  title: string
  description: string
  prompt: string
  requiresApproval: boolean
}

export interface ScenarioCatalog {
  scenarios: Scenario[]
  llmConfigured: boolean
}

export interface PlaygroundEntry {
  role: 'user' | 'assistant' | 'tool' | 'system' | string
  kind: 'message' | 'tool' | 'approval' | 'note' | string
  content?: string
  tool?: string
  args?: Record<string, unknown>
  decision?: 'ALLOW' | 'ASK' | 'DENY' | string
  reason?: string
  ruleName?: string
  policyVersion?: number
  approvalId?: string | null
  auditId?: string | null
  result?: unknown
  intent?: IntentInfo
  status?: string
  decidedByName?: string | null
  decisionNote?: string | null
  ts?: string
}

export interface PlaygroundSession {
  id: string
  workspaceId: string
  agentId: string
  agentName: string | null
  title: string
  status: 'NEW' | 'AWAITING_APPROVAL' | 'COMPLETED' | string
  pendingApprovalId: string | null
  scenario: string | null
  entries: PlaygroundEntry[]
  createdAt: string
  updatedAt: string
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
