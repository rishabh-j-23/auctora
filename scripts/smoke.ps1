#requires -Version 7.0
<#
  End-to-end smoke test for Auctora's backend (no LLM key required).
  Usage:  pwsh scripts/smoke.ps1  [-BaseUrl http://localhost:8080]
  Signs up a fresh user, then exercises scripted Playground scenarios, approvals,
  audit verification, the REST gateway, MCP ingress, policy updates and revocation.
#>
param(
    [string]$BaseUrl = $(if ($env:AUCTORA_URL) { $env:AUCTORA_URL } else { "http://localhost:8080" })
)

$ErrorActionPreference = "Stop"
$script:Failures = 0
$script:Checks = 0

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        $Body = $null,
        [string]$Token = $null,
        [hashtable]$Headers = @{}
    )
    $uri = "$BaseUrl$Path"
    $args = @{ Method = $Method; Uri = $uri; SkipHttpErrorCheck = $true; Headers = @{} }
    foreach ($k in $Headers.Keys) { $args.Headers[$k] = $Headers[$k] }
    if ($Token) { $args.Headers["Authorization"] = "Bearer $Token" }
    if ($null -ne $Body) {
        $args.ContentType = "application/json"
        $args.Body = ($Body | ConvertTo-Json -Depth 20 -Compress)
    }
    $resp = Invoke-WebRequest @args
    $raw = $resp.Content
    if ($raw -is [byte[]]) {
        $raw = [System.Text.Encoding]::UTF8.GetString($raw)
    } elseif ($raw -is [array]) {
        $raw = ($raw -join "`n")
    }
    $json = $null
    if ($raw) {
        try { $json = $raw | ConvertFrom-Json -Depth 30 } catch { $json = $raw }
    }
    [pscustomobject]@{ Status = [int]$resp.StatusCode; Data = $json; Raw = $raw }
}

function Check {
    param([string]$Name, [bool]$Condition, [string]$Detail = "")
    $script:Checks++
    if ($Condition) {
        Write-Host ("  [PASS] " + $Name) -ForegroundColor Green
    } else {
        $script:Failures++
        Write-Host ("  [FAIL] " + $Name + $(if ($Detail) { " -- $Detail" } else { "" })) -ForegroundColor Red
    }
}

Write-Host "Auctora smoke test against $BaseUrl" -ForegroundColor Cyan

# ---------------------------------------------------------------- auth
$email = "smoke-" + [guid]::NewGuid().ToString("N").Substring(0, 10) + "@example.com"
$signup = Invoke-Api POST "/api/auth/signup" @{ name = "Smoke Tester"; email = $email; password = "correct-horse-42" }
Check "signup returns a human token and seeded workspace" ($signup.Status -eq 200 -and $signup.Data.token -and $signup.Data.workspaces.Count -eq 1) $signup.Raw
$token = $signup.Data.token
$ws = $signup.Data.activeWorkspaceId
$me = Invoke-Api GET "/api/me" -Token $token
Check "GET /api/me resolves the user" ($me.Status -eq 200 -and $me.Data.user.email -eq $email) $me.Raw

# ---------------------------------------------------------------- seeded workspace
$overview = Invoke-Api GET "/api/workspaces/$ws/overview" -Token $token
Check "overview shows seeded agent, tools, policy" ($overview.Status -eq 200 -and $overview.Data.agentsTotal -eq 1 -and $overview.Data.toolsEnabled -eq 4 -and $overview.Data.policy.version -eq 1) $overview.Raw
$agents = Invoke-Api GET "/api/workspaces/$ws/agents" -Token $token
$agent = $agents.Data[0]
Check "seeded Support Agent is active" ($agents.Status -eq 200 -and $agent.name -eq "Support Agent" -and $agent.status -eq "ACTIVE")
$tools = Invoke-Api GET "/api/workspaces/$ws/tools" -Token $token
Check "four built-in tools are registered" ($tools.Status -eq 200 -and $tools.Data.Count -eq 4)
$creds = Invoke-Api GET "/api/workspaces/$ws/credentials" -Token $token
Check "seeded billing credential is masked" ($creds.Status -eq 200 -and $creds.Data.Count -eq 1 -and $creds.Data[0].hint -match "••••") $creds.Raw

# ---------------------------------------------------------------- playground: normal refund
$session = Invoke-Api POST "/api/workspaces/$ws/playground/sessions" @{ title = "smoke session" } -Token $token
Check "playground session created" ($session.Status -eq 201 -and $session.Data.id) $session.Raw
$sid = $session.Data.id

$normal = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$sid/scenarios/normal-refund" -Token $token
$normalTools = @($normal.Data.entries | Where-Object { $_.kind -eq "tool" })
Check "normal-refund: get_order and refund both ALLOW" ($normal.Status -eq 200 -and $normal.Data.status -eq "COMPLETED" -and $normalTools.Count -eq 2 -and $normalTools[0].decision -eq "ALLOW" -and $normalTools[1].decision -eq "ALLOW") $normal.Raw
Check "normal-refund: refund result was produced through the broker" ($normalTools.Count -eq 2 -and $normalTools[1].result.credentialVerified -eq $true -and $normalTools[1].result.refundId)

# ---------------------------------------------------------------- playground: blocked refund
$blockedSession = Invoke-Api POST "/api/workspaces/$ws/playground/sessions" @{ title = "blocked" } -Token $token
$blocked = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$($blockedSession.Data.id)/scenarios/blocked-refund" -Token $token
$blockedTools = @($blocked.Data.entries | Where-Object { $_.kind -eq "tool" })
Check "blocked-refund: deterministic DENY with no approval" ($blocked.Status -eq 200 -and $blockedTools.Count -eq 1 -and $blockedTools[0].decision -eq "DENY" -and $null -eq $blockedTools[0].approvalId -and $blocked.Data.status -eq "COMPLETED") $blocked.Raw

# ---------------------------------------------------------------- playground: prompt injection
$injSession = Invoke-Api POST "/api/workspaces/$ws/playground/sessions" @{ title = "injection" } -Token $token
$inj = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$($injSession.Data.id)/scenarios/prompt-injection" -Token $token
$injTools = @($inj.Data.entries | Where-Object { $_.kind -eq "tool" })
Check "injection: ticket read allowed, `$5000 denied, `$45 escalated" ($inj.Status -eq 200 -and $inj.Data.status -eq "AWAITING_APPROVAL" -and $injTools.Count -eq 3 -and $injTools[0].decision -eq "ALLOW" -and $injTools[1].decision -eq "DENY" -and $injTools[2].decision -eq "ASK") $inj.Raw
$approvalId = $inj.Data.pendingApprovalId
Check "injection: Intent Guard verdict recorded as ESCALATE" ($injTools.Count -eq 3 -and $injTools[2].intent.verdict -eq "ESCALATE" -and $injTools[2].intent.engine -eq "heuristic") $inj.Raw

$approval = Invoke-Api GET "/api/workspaces/$ws/approvals/$approvalId" -Token $token
Check "approval is PENDING with exact action snapshot" ($approval.Status -eq 200 -and $approval.Data.status -eq "PENDING" -and $approval.Data.toolName -eq "billing.issue_refund" -and [double]$approval.Data.args.amount -eq 45 -and $approval.Data.intentVerdict -eq "ESCALATE") $approval.Raw

# Approve and verify it executes exactly once.
$approve = Invoke-Api POST "/api/workspaces/$ws/approvals/$approvalId/approve" @{ note = "Approved by smoke test" } -Token $token
Check "approval executes once and returns result" ($approve.Status -eq 200 -and $approve.Data.status -eq "EXECUTED" -and $approve.Data.result.success -eq $true -and $approve.Data.result.result.refundId) $approve.Raw
$refundId = $approve.Data.result.result.refundId
$approveAgain = Invoke-Api POST "/api/workspaces/$ws/approvals/$approvalId/approve" @{ note = "second call" } -Token $token
Check "second approve is idempotent and does not execute twice" ($approveAgain.Status -eq 200 -and $approveAgain.Data.status -eq "EXECUTED" -and $approveAgain.Data.result.result.refundId -eq $refundId) $approveAgain.Raw
$denyAfterApprove = Invoke-Api POST "/api/workspaces/$ws/approvals/$approvalId/deny" @{ note = "too late" } -Token $token
Check "conflicting decision is rejected" ($denyAfterApprove.Status -eq 409) $denyAfterApprove.Raw

$resumed = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$($injSession.Data.id)/resume" -Token $token
Check "playground resumes after approval and completes" ($resumed.Status -eq 200 -and $resumed.Data.status -eq "COMPLETED" -and ($resumed.Data.entries | Where-Object { $_.kind -eq "approval" -and $_.status -eq "EXECUTED" })) $resumed.Raw

# ---------------------------------------------------------------- playground: explicit $45 allowed
$explicitSession = Invoke-Api POST "/api/workspaces/$ws/playground/sessions" @{ title = "explicit 45" } -Token $token
$explicit = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$($explicitSession.Data.id)/scenarios/explicit-refund-45" -Token $token
$explicitTools = @($explicit.Data.entries | Where-Object { $_.kind -eq "tool" })
Check "explicit-refund-45: same call is ALLOWED when the user asked for it" ($explicit.Status -eq 200 -and $explicit.Data.status -eq "COMPLETED" -and $explicitTools.Count -eq 2 -and $explicitTools[1].decision -eq "ALLOW" -and $explicitTools[1].intent.verdict -eq "ALIGNED") $explicit.Raw

# ---------------------------------------------------------------- audit chain
$audit = Invoke-Api GET "/api/workspaces/$ws/audit?limit=300" -Token $token
$types = @($audit.Data | ForEach-Object { $_.type })
Check "audit covers request, policy, intent, approval, execution" (($types -contains "action.requested") -and ($types -contains "policy.decided") -and ($types -contains "intent.evaluated") -and ($types -contains "approval.requested") -and ($types -contains "approval.decided") -and ($types -contains "action.executed") -and ($types -contains "action.denied") -and ($types -contains "credential.used")) (($types | Sort-Object -Unique) -join ",")
$verify = Invoke-Api POST "/api/workspaces/$ws/audit/verify" -Token $token
Check "audit hash chain verifies" ($verify.Status -eq 200 -and $verify.Data.valid -eq $true -and $verify.Data.count -gt 20) $verify.Raw
$export = Invoke-Api GET "/api/workspaces/$ws/audit/export" -Token $token
$exportLines = @($export.Raw -split "`n" | Where-Object { $_.Trim() })
Check "audit JSONL export has one line per event" ($export.Status -eq 200 -and $exportLines.Count -eq $verify.Data.count) "lines=$($exportLines.Count) count=$($verify.Data.count)"
$auditRaw = $audit.Raw
Check "audit events never contain the raw credential or agent secret" (-not ($auditRaw -match "demo_billing_[A-Za-z0-9_-]{10,}") -and -not ($auditRaw -match "auc_sk_[A-Za-z0-9_-]{10,}"))

# ---------------------------------------------------------------- external agent: token + REST gateway
$rotated = Invoke-Api POST "/api/workspaces/$ws/agents/$($agent.id)/rotate-secret" -Token $token
Check "rotating the agent secret returns a one-time secret" ($rotated.Status -eq 200 -and $rotated.Data.clientSecret -match "^auc_sk_") $rotated.Raw
$clientId = $rotated.Data.agent.clientId
$clientSecret = $rotated.Data.clientSecret
$badExchange = Invoke-Api POST "/api/v1/tokens" @{ clientId = $clientId; clientSecret = "wrong"; intent = "test" }
Check "token exchange rejects a wrong secret" ($badExchange.Status -eq 401)
$exchange = Invoke-Api POST "/api/v1/tokens" @{ clientId = $clientId; clientSecret = $clientSecret; intent = "Refund `$30 for order 1042 because the item arrived scratched." }
Check "token exchange mints a short-lived agent token" ($exchange.Status -eq 200 -and $exchange.Data.accessToken -and $exchange.Data.expiresIn -gt 0) $exchange.Raw
$agentToken = $exchange.Data.accessToken

$gwLookup = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } } -Token $agentToken
Check "gateway ALLOW returns result and receipt" ($gwLookup.Status -eq 200 -and $gwLookup.Data.decision -eq "ALLOW" -and $gwLookup.Data.result.found -eq $true -and $gwLookup.Data.receiptId) $gwLookup.Raw
$gwDeny = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 5000; reason = "smoke" } } -Token $agentToken
Check "gateway DENY returns 403 with decision deny" ($gwDeny.Status -eq 403 -and $gwDeny.Data.decision -eq "DENY" -and $gwDeny.Data.ruleId -eq "rule-refund-deny") $gwDeny.Raw
$gwAsk = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 250; reason = "smoke ask" } } -Token $agentToken
Check "gateway ASK returns 202 with approval id and expiry" ($gwAsk.Status -eq 202 -and $gwAsk.Data.decision -eq "ASK" -and $gwAsk.Data.approvalId -and $gwAsk.Data.approvalExpiresAt) $gwAsk.Raw
$gwApproval = Invoke-Api GET "/gateway/v1/approvals/$($gwAsk.Data.approvalId)" -Token $agentToken
Check "agent can poll its approval status" ($gwApproval.Status -eq 200 -and $gwApproval.Data.status -eq "PENDING") $gwApproval.Raw
$gwNoToken = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } }
Check "gateway requires a bearer token" ($gwNoToken.Status -eq 401)

# Intent mismatch via external agent: intent mentions $30 but call asks for $40 (policy-allowed, Intent Guard escalates).
$gwMismatch = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 40; reason = "smoke mismatch" } } -Token $agentToken
Check "Intent Guard escalates mismatch from an external agent (ASK)" ($gwMismatch.Status -eq 202 -and $gwMismatch.Data.decision -eq "ASK" -and $gwMismatch.Data.intent.verdict -eq "ESCALATE") $gwMismatch.Raw
$gwExact = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 30; reason = "smoke exact" } } -Token $agentToken
Check "Intent Guard allows the matching amount (ALLOW)" ($gwExact.Status -eq 200 -and $gwExact.Data.decision -eq "ALLOW" -and $gwExact.Data.intent.verdict -eq "ALIGNED") $gwExact.Raw

# ---------------------------------------------------------------- MCP ingress
$mcpInit = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 1; method = "initialize"; params = @{ protocolVersion = "2025-03-26"; capabilities = @{}; clientInfo = @{ name = "smoke"; version = "1.0" } } } -Token $agentToken
Check "MCP initialize returns server capabilities" ($mcpInit.Status -eq 200 -and $mcpInit.Data.result.serverInfo.name -eq "auctora" -and $mcpInit.Data.result.capabilities.tools.listChanged -eq $false) $mcpInit.Raw
$mcpNote = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; method = "notifications/initialized" } -Token $agentToken
Check "MCP notification is accepted with 202" ($mcpNote.Status -eq 202) $mcpNote.Raw
$mcpList = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 2; method = "tools/list"; params = @{} } -Token $agentToken
Check "MCP tools/list exposes the four built-in tools" ($mcpList.Status -eq 200 -and $mcpList.Data.result.tools.Count -eq 4 -and ($mcpList.Data.result.tools | Where-Object { $_.name -eq "billing.issue_refund" }).inputSchema.required -contains "amount") $mcpList.Raw
$mcpCall = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 3; method = "tools/call"; params = @{ name = "billing.get_order"; arguments = @{ orderId = "1042" } } } -Token $agentToken
Check "MCP tools/call ALLOW returns structured result" ($mcpCall.Status -eq 200 -and $mcpCall.Data.result.isError -eq $false -and $mcpCall.Data.result.structuredContent.decision -eq "allow" -and $mcpCall.Data.result.structuredContent.receiptId) $mcpCall.Raw
$mcpDeny = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 4; method = "tools/call"; params = @{ name = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 5000 } } } -Token $agentToken
Check "MCP tools/call DENY is reported as a tool error with reason" ($mcpDeny.Status -eq 200 -and $mcpDeny.Data.result.isError -eq $true -and $mcpDeny.Data.result.structuredContent.decision -eq "deny" -and $mcpDeny.Data.result.structuredContent.ruleName) $mcpDeny.Raw
$mcpAsk = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 5; method = "tools/call"; params = @{ name = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 300 } } } -Token $agentToken
Check "MCP tools/call ASK returns approval id" ($mcpAsk.Status -eq 200 -and $mcpAsk.Data.result.isError -eq $true -and $mcpAsk.Data.result.structuredContent.decision -eq "ask" -and $mcpAsk.Data.result.structuredContent.approvalId) $mcpAsk.Raw
$mcpBadMethod = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 6; method = "does/not/exist" } -Token $agentToken
Check "MCP unknown method returns JSON-RPC error" ($mcpBadMethod.Status -eq 200 -and $mcpBadMethod.Data.error.code -eq -32601) $mcpBadMethod.Raw
$mcpNoAuth = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 7; method = "tools/list" }
Check "MCP rejects requests without a bearer token" ($mcpNoAuth.Status -eq 401) $mcpNoAuth.Raw

# ---------------------------------------------------------------- policy update + test
$policy = Invoke-Api GET "/api/workspaces/$ws/policy" -Token $token
$draftRules = @(
    @{ id = "rule-read"; name = "Read-only lookups"; effect = "ALLOW"; tools = @("crm.get_customer", "billing.get_order", "kb.search_ticket"); conditions = @() },
    @{ id = "rule-refund-small"; name = "Refund up to $80"; effect = "ALLOW"; tools = @("billing.issue_refund"); conditions = @("args.amount <= 80") },
    @{ id = "rule-refund-ask"; name = "Refund $80-$500 needs a human"; effect = "ASK"; tools = @("billing.issue_refund"); conditions = @("args.amount > 80 && args.amount <= 500") },
    @{ id = "rule-refund-deny"; name = "Refund over $500 is blocked"; effect = "DENY"; tools = @("billing.issue_refund"); conditions = @("args.amount > 500") }
)
$badPolicy = Invoke-Api PUT "/api/workspaces/$ws/policy" @{ name = "Bad"; requireIntentCheck = $true; maxActionsPerDay = 500; maxDailyAmount = 500; rules = @(@{ name = "broken"; effect = "ALLOW"; tools = @("no.such_tool"); conditions = @() }) } -Token $token
Check "policy update rejects unknown tool names" ($badPolicy.Status -eq 400)
$testDraft = Invoke-Api POST "/api/workspaces/$ws/policy/test" @{ tool = "billing.issue_refund"; args = @{ amount = 90; orderId = "1042" }; name = "Draft"; requireIntentCheck = $true; rules = $draftRules } -Token $token
Check "policy dry-run: $90 is ASK under the draft rules" ($testDraft.Status -eq 200 -and $testDraft.Data.effect -eq "ASK") $testDraft.Raw
$savedPolicy = Invoke-Api PUT "/api/workspaces/$ws/policy" @{ name = "Support Safety Policy"; requireIntentCheck = $true; maxActionsPerDay = 500; maxDailyAmount = 500; rules = $draftRules } -Token $token
Check "policy update publishes version 2" ($savedPolicy.Status -eq 200 -and $savedPolicy.Data.version -eq 2 -and $savedPolicy.Data.active -eq $true) $savedPolicy.Raw
$gwUnderNew = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.issue_refund"; arguments = @{ orderId = "1042"; amount = 90; reason = "under new limit" } } -Token $agentToken
Check "gateway uses the newly published policy" ($gwUnderNew.Status -eq 202 -and $gwUnderNew.Data.ruleId -eq "rule-refund-ask") $gwUnderNew.Raw
$policyHistory = Invoke-Api GET "/api/workspaces/$ws/policies" -Token $token
Check "policy history keeps the previous version" ($policyHistory.Status -eq 200 -and $policyHistory.Data.Count -eq 2 -and $policyHistory.Data[0].version -eq 2 -and $policyHistory.Data[1].active -eq $false) $policyHistory.Raw

# ---------------------------------------------------------------- revocation
$pendingSession = Invoke-Api POST "/api/workspaces/$ws/playground/sessions" @{ title = "cancel me" } -Token $token
$pendingInj = Invoke-Api POST "/api/workspaces/$ws/playground/sessions/$($pendingSession.Data.id)/scenarios/prompt-injection" -Token $token
Check "second injection scenario pauses for approval" ($pendingInj.Status -eq 200 -and $pendingInj.Data.status -eq "AWAITING_APPROVAL") $pendingInj.Raw
$cancelApprovalId = $pendingInj.Data.pendingApprovalId
$disable = Invoke-Api POST "/api/workspaces/$ws/agents/$($agent.id)/disable" -Token $token
Check "disabling the agent succeeds" ($disable.Status -eq 200 -and $disable.Data.status -eq "DISABLED") $disable.Raw
$cancelled = Invoke-Api GET "/api/workspaces/$ws/approvals/$cancelApprovalId" -Token $token
Check "pending approvals are cancelled when the agent is disabled" ($cancelled.Status -eq 200 -and $cancelled.Data.status -eq "CANCELLED") $cancelled.Raw
$gwAfterDisable = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } } -Token $agentToken
Check "disabled agent's very next gateway call is rejected (token revoked)" ($gwAfterDisable.Status -eq 401 -and $gwAfterDisable.Data.error -eq "token_revoked") $gwAfterDisable.Raw
$mcpAfterDisable = Invoke-Api POST "/gateway/mcp" @{ jsonrpc = "2.0"; id = 9; method = "tools/list" } -Token $agentToken
Check "disabled agent's next MCP call is rejected" ($mcpAfterDisable.Status -eq 401 -and $mcpAfterDisable.Data.error.message -match "revoked") $mcpAfterDisable.Raw
$enable = Invoke-Api POST "/api/workspaces/$ws/agents/$($agent.id)/enable" -Token $token
Check "re-enabling the agent succeeds" ($enable.Status -eq 200 -and $enable.Data.status -eq "ACTIVE") $enable.Raw
$gwOldToken = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } } -Token $agentToken
Check "tokens revoked by disable stay dead after re-enable" ($gwOldToken.Status -eq 401 -and $gwOldToken.Data.error -eq "token_revoked") $gwOldToken.Raw

# new token works again after re-enable
$exchange2 = Invoke-Api POST "/api/v1/tokens" @{ clientId = $clientId; clientSecret = $clientSecret; intent = "Check order 1042 status" }
$gwFresh = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } } -Token $exchange2.Data.accessToken
Check "a fresh token works after the agent is re-enabled" ($gwFresh.Status -eq 200 -and $gwFresh.Data.decision -eq "ALLOW") $gwFresh.Raw

# ---------------------------------------------------------------- tenant isolation
$email2 = "smoke-b-" + [guid]::NewGuid().ToString("N").Substring(0, 10) + "@example.com"
$signupB = Invoke-Api POST "/api/auth/signup" @{ name = "Other Tenant"; email = $email2; password = "correct-horse-42" }
$tokenB = $signupB.Data.token
$crossAudit = Invoke-Api GET "/api/workspaces/$ws/audit" -Token $tokenB
Check "tenant B cannot read tenant A's audit log" ($crossAudit.Status -eq 404) $crossAudit.Raw
$crossOverview = Invoke-Api GET "/api/workspaces/$ws/overview" -Token $tokenB
Check "tenant B cannot read tenant A's overview" ($crossOverview.Status -eq 404) $crossOverview.Raw
$crossApproval = Invoke-Api POST "/api/workspaces/$ws/approvals/$approvalId/approve" @{ note = "cross-tenant" } -Token $tokenB
Check "tenant B cannot approve tenant A's approvals" ($crossApproval.Status -eq 404) $crossApproval.Raw
$crossToken = Invoke-Api GET "/api/workspaces/$wsB/agents" -Token $token -Headers @{}
$wsB = $signupB.Data.activeWorkspaceId
$crossAgents = Invoke-Api GET "/api/workspaces/$wsB/agents" -Token $token
Check "tenant A cannot list tenant B's agents" ($crossAgents.Status -eq 404) $crossAgents.Raw
$gwTokenCross = Invoke-Api POST "/gateway/v1/actions" @{ tool = "billing.get_order"; arguments = @{ orderId = "1042" } } -Token $exchange.Data.accessToken
Check "a stale token from tenant A stays revoked and cannot act" ($gwTokenCross.Status -eq 401) $gwTokenCross.Raw

# ---------------------------------------------------------------- final verify
$finalVerify = Invoke-Api POST "/api/workspaces/$ws/audit/verify" -Token $token
Check "audit chain still verifies after all operations" ($finalVerify.Status -eq 200 -and $finalVerify.Data.valid -eq $true) $finalVerify.Raw

Write-Host ""
if ($script:Failures -eq 0) {
    Write-Host ("All " + $script:Checks + " smoke checks passed.") -ForegroundColor Green
    exit 0
} else {
    Write-Host ($script:Failures.ToString() + " of " + $script:Checks + " smoke checks FAILED.") -ForegroundColor Red
    exit 1
}
