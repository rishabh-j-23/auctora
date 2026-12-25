import type { Tone } from '../components/ui'

export interface EventMeta {
  label: string
  tone: Tone
}

const META: Record<string, EventMeta> = {
  'user.signup': { label: 'User signed up', tone: 'zinc' },
  'workspace.created': { label: 'Workspace created', tone: 'zinc' },
  'workspace.renamed': { label: 'Workspace renamed', tone: 'zinc' },
  'action.requested': { label: 'Action requested', tone: 'sky' },
  'policy.decided': { label: 'Policy decided', tone: 'violet' },
  'intent.evaluated': { label: 'Intent evaluated', tone: 'violet' },
  'credential.used': { label: 'Credential brokered', tone: 'zinc' },
  'action.executed': { label: 'Action executed', tone: 'mint' },
  'action.denied': { label: 'Action denied', tone: 'rose' },
  'action.failed': { label: 'Action failed', tone: 'rose' },
  'approval.requested': { label: 'Approval requested', tone: 'amber' },
  'approval.decided': { label: 'Approval decided', tone: 'amber' },
  'approval.expired': { label: 'Approval expired', tone: 'zinc' },
  'approval.cancelled': { label: 'Approval cancelled', tone: 'zinc' },
  'agent.created': { label: 'Agent created', tone: 'sky' },
  'agent.secret_rotated': { label: 'Agent secret rotated', tone: 'sky' },
  'agent.disabled': { label: 'Agent disabled', tone: 'rose' },
  'agent.enabled': { label: 'Agent enabled', tone: 'mint' },
  'token.issued': { label: 'Agent token issued', tone: 'zinc' },
  'policy.updated': { label: 'Policy updated', tone: 'violet' },
  'credential.created': { label: 'Credential stored', tone: 'sky' },
  'credential.deleted': { label: 'Credential deleted', tone: 'rose' },
  'llm.settings_updated': { label: 'LLM settings updated', tone: 'zinc' },
  'llm.settings_cleared': { label: 'LLM settings removed', tone: 'zinc' },
  'demo.reset': { label: 'Demo data reset', tone: 'zinc' },
}

export function eventMeta(type: string): EventMeta {
  return META[type] ?? { label: type.replace(/[._]/g, ' '), tone: 'zinc' }
}

export function summarizeEvent(payload: Record<string, unknown> | null | undefined): string {
  if (!payload) return ''
  const parts: string[] = []
  const tool = payload.tool ?? payload.toolName
  if (typeof tool === 'string' && tool) parts.push(tool)
  const effect = typeof payload.decision === 'string' ? payload.decision : typeof payload.effect === 'string' ? payload.effect : null
  if (effect && !['allow', 'deny', 'ask'].includes(effect.toLowerCase())) parts.push(effect)
  if (typeof payload.ruleName === 'string' && payload.ruleName) parts.push(payload.ruleName)
  if (typeof payload.verdict === 'string' && payload.verdict) parts.push(`intent ${payload.verdict.toLowerCase()}`)
  if (typeof payload.amount === 'number') parts.push(`$${payload.amount}`)
  if (typeof payload.status === 'string' && payload.status) parts.push(payload.status)
  if (typeof payload.name === 'string' && payload.name && parts.length === 0) parts.push(payload.name)
  if (typeof payload.reason === 'string' && parts.length === 0) parts.push(payload.reason)
  return parts.join(' · ')
}

/** Groups audit events that belong to the same gateway action trace. */
export function traceKey(payload: Record<string, unknown> | null | undefined): string | null {
  if (!payload) return null
  const id = payload.actionId ?? payload.traceId ?? payload.requestId
  return typeof id === 'string' ? id : null
}
