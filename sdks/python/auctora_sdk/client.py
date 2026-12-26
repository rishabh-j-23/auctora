"""Stdlib-only typed client for Auctora's human API and agent gateway (REST + MCP)."""

from __future__ import annotations

import json
import urllib.error
import urllib.request
from typing import Any


class AuctoraError(Exception):
    def __init__(self, status: int, code: str, message: str, body: Any = None) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.body = body


class AuctoraClient:
    def __init__(
        self,
        base_url: str = "http://localhost:8080",
        *,
        human_token: str | None = None,
        agent_token: str | None = None,
        dpop_proof: Any = None,
        timeout: float = 30.0,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.human_token = human_token
        self.agent_token = agent_token
        self.dpop_proof = dpop_proof
        self.timeout = timeout

    def with_human_token(self, token: str) -> AuctoraClient:
        return AuctoraClient(self.base_url, human_token=token, agent_token=self.agent_token,
                             dpop_proof=self.dpop_proof, timeout=self.timeout)

    def with_agent_token(self, token: str) -> AuctoraClient:
        return AuctoraClient(self.base_url, human_token=self.human_token, agent_token=token,
                             dpop_proof=self.dpop_proof, timeout=self.timeout)

    def request(
        self,
        method: str,
        path: str,
        *,
        body: Any = None,
        auth: str | None = None,
        allow_statuses: tuple[int, ...] = (),
    ) -> Any:
        """Generic request escape hatch; allows ALLOW(200)/ASK(202)/DENY(403) when requested."""
        if auth is None:
            auth = "agent" if path.startswith("/gateway/") else "human"
        token = self.agent_token if auth == "agent" else self.human_token if auth == "human" else None
        headers: dict[str, str] = {"Accept": "application/json"}
        payload: bytes | None = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(body).encode("utf-8")
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if self.dpop_proof:
            headers["DPoP"] = self.dpop_proof(method, f"{self.base_url}{path}", token)
        req = urllib.request.Request(f"{self.base_url}{path}", data=payload, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as response:
                status, text = response.status, response.read().decode("utf-8")
        except urllib.error.HTTPError as exc:
            status, text = exc.code, exc.read().decode("utf-8")
        except urllib.error.URLError as exc:
            raise AuctoraError(0, "network_error", f"Cannot reach the Auctora server: {exc}") from exc

        if status not in range(200, 300) and status not in allow_statuses:
            code, message = "request_failed", f"Request failed ({status})"
            try:
                parsed = json.loads(text) if text else {}
                if isinstance(parsed, dict):
                    code = parsed.get("error", code)
                    message = parsed.get("message", message)
            except json.JSONDecodeError:
                if text:
                    message = text
            raise AuctoraError(status, code, message, text)
        if not text:
            return None
        try:
            return json.loads(text)
        except json.JSONDecodeError:
            return text

    # ------------------------------------------------------------------ human auth & workspace

    def signup(self, name: str, email: str, password: str, workspace_name: str | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {"name": name, "email": email, "password": password}
        if workspace_name:
            body["workspaceName"] = workspace_name
        return self.request("POST", "/api/auth/signup", body=body, auth="none")

    def login(self, email: str, password: str) -> dict[str, Any]:
        return self.request("POST", "/api/auth/login", body={"email": email, "password": password}, auth="none")

    def logout(self) -> dict[str, Any]:
        return self.request("POST", "/api/auth/logout", body={})

    def auth_options(self) -> dict[str, Any]:
        return self.request("GET", "/api/public/auth-options", auth="none")

    def exchange_oidc_code(self, code: str) -> dict[str, Any]:
        return self.request("POST", "/api/auth/oidc/exchange", body={"code": code}, auth="none")

    def me(self) -> dict[str, Any]:
        return self.request("GET", "/api/me")

    def get_workspaces(self) -> list[dict[str, Any]]:
        return self.request("GET", "/api/workspaces")

    def create_workspace(self, name: str) -> dict[str, Any]:
        return self.request("POST", "/api/workspaces", body={"name": name})

    def get_workspace(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}")

    def rename_workspace(self, workspace_id: str, name: str) -> dict[str, Any]:
        return self.request("PATCH", f"/api/workspaces/{workspace_id}", body={"name": name})

    def get_workspace_members(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/members")

    def get_overview(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/overview")

    # ------------------------------------------------------------------ tools & credentials

    def get_tools(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/tools")

    def create_tool(self, workspace_id: str, tool: dict[str, Any]) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/tools", body=tool)

    def update_tool(self, workspace_id: str, tool_id: str, tool: dict[str, Any]) -> dict[str, Any]:
        return self.request("PUT", f"/api/workspaces/{workspace_id}/tools/{tool_id}", body=tool)

    def delete_tool(self, workspace_id: str, tool_id: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/tools/{tool_id}")

    def set_tool_enabled(self, workspace_id: str, tool_id: str, enabled: bool) -> dict[str, Any]:
        return self.request("PATCH", f"/api/workspaces/{workspace_id}/tools/{tool_id}", body={"enabled": enabled})

    def get_credentials(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/credentials")

    def create_credential(self, workspace_id: str, *, name: str, kind: str, value: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/credentials",
                            body={"name": name, "kind": kind, "value": value})

    def delete_credential(self, workspace_id: str, credential_id: str) -> None:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/credentials/{credential_id}")

    # ------------------------------------------------------------------ LLM settings

    def get_llm_settings(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/llm")

    def save_llm_settings(self, workspace_id: str, *, provider: str | None = None, model: str | None = None,
                          api_key: str | None = None, base_url: str | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {}
        for key, value in (("provider", provider), ("model", model),
                           ("apiKey", api_key), ("baseUrl", base_url)):
            if value is not None:
                body[key] = value
        return self.request("PUT", f"/api/workspaces/{workspace_id}/llm", body=body)

    def delete_llm_settings(self, workspace_id: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/llm")

    def test_llm_settings(self, workspace_id: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/llm/test", body={})

    # ------------------------------------------------------------------ playground

    def get_playground_scenarios(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/playground/scenarios")

    def get_playground_sessions(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/playground/sessions")

    def create_playground_session(self, workspace_id: str, *, agent_id: str | None = None,
                                  title: str | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {}
        if agent_id is not None:
            body["agentId"] = agent_id
        if title is not None:
            body["title"] = title
        return self.request("POST", f"/api/workspaces/{workspace_id}/playground/sessions", body=body)

    def get_playground_session(self, workspace_id: str, session_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}")

    def delete_playground_session(self, workspace_id: str, session_id: str) -> None:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}")

    def run_playground_scenario(self, workspace_id: str, session_id: str, scenario_id: str) -> dict[str, Any]:
        return self.request(
            "POST",
            f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}/scenarios/{scenario_id}",
            body={},
        )

    def send_playground_message(self, workspace_id: str, session_id: str, content: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}/messages",
                            body={"content": content})

    def decide_playground_session(self, workspace_id: str, session_id: str, *, approve: bool,
                                  note: str | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {"approve": approve}
        if note is not None:
            body["note"] = note
        return self.request("POST", f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}/decision",
                            body=body)

    def resume_playground_session(self, workspace_id: str, session_id: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/playground/sessions/{session_id}/resume",
                            body={})

    def list_agents(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/agents")

    def create_agent(self, workspace_id: str, name: str, description: str = "") -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/agents", body={"name": name, "description": description})

    def rotate_agent_secret(self, workspace_id: str, agent_id: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/agents/{agent_id}/rotate-secret", body={})

    def set_agent_enabled(self, workspace_id: str, agent_id: str, enabled: bool) -> dict[str, Any]:
        action = "enable" if enabled else "disable"
        return self.request("POST", f"/api/workspaces/{workspace_id}/agents/{agent_id}/{action}", body={})

    # ------------------------------------------------------------------ agent token & gateway

    def exchange_agent_token(self, client_id: str, client_secret: str, intent: str) -> dict[str, Any]:
        return self.request("POST", "/api/v1/tokens",
                            body={"clientId": client_id, "clientSecret": client_secret, "intent": intent}, auth="none")

    def execute_action(self, tool: str, arguments: dict[str, Any] | None = None,
                       idempotency_key: str | None = None) -> tuple[int, dict[str, Any]]:
        body: dict[str, Any] = {"tool": tool, "arguments": arguments or {}}
        if idempotency_key:
            body["idempotencyKey"] = idempotency_key
        outcome = self.request("POST", "/gateway/v1/actions", body=body, allow_statuses=(202, 403))
        # Preserve the HTTP status for ALLOW(200)/ASK(202)/DENY(403).
        status = 202 if outcome.get("decision") == "ASK" else 403 if outcome.get("decision") == "DENY" else 200
        return status, outcome

    def delegate(self, child_agent_id: str, intent: str) -> dict[str, Any]:
        return self.request("POST", "/gateway/v1/delegate", body={"childAgentId": child_agent_id, "intent": intent})

    def revoke_delegated(self, jti: str) -> dict[str, Any]:
        return self.request("POST", "/gateway/v1/tokens/revoke", body={"jti": jti})

    def mcp(self, method: str, params: dict[str, Any] | None = None, id: int = 1) -> dict[str, Any]:
        return self.request("POST", "/gateway/mcp",
                            body={"jsonrpc": "2.0", "id": id, "method": method, "params": params or {}})

    # ------------------------------------------------------------------ policy, audit, settings, OAuth

    def get_policy(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/policy")

    def get_policy_versions(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/policies")

    def update_policy(self, workspace_id: str, draft: dict[str, Any]) -> dict[str, Any]:
        return self.request("PUT", f"/api/workspaces/{workspace_id}/policy", body=draft)

    def test_policy(self, workspace_id: str, tool: str, *, args: dict[str, Any] | None = None,
                    agent_id: str | None = None, name: str | None = None,
                    require_intent_check: bool | None = None, max_actions_per_day: int | None = None,
                    max_daily_amount: float | None = None,
                    rules: list[dict[str, Any]] | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {"tool": tool}
        for key, value in (("args", args), ("agentId", agent_id), ("name", name),
                           ("requireIntentCheck", require_intent_check),
                           ("maxActionsPerDay", max_actions_per_day),
                           ("maxDailyAmount", max_daily_amount), ("rules", rules)):
            if value is not None:
                body[key] = value
        return self.request("POST", f"/api/workspaces/{workspace_id}/policy/test", body=body)

    def copilot(self, workspace_id: str, description: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/policy/copilot", body={"description": description})

    def get_shadow(self, workspace_id: str) -> dict[str, Any] | None:
        return self.request("GET", f"/api/workspaces/{workspace_id}/policy/shadow")

    def update_shadow(self, workspace_id: str, draft: dict[str, Any]) -> dict[str, Any]:
        return self.request("PUT", f"/api/workspaces/{workspace_id}/policy/shadow", body=draft)

    def clear_shadow(self, workspace_id: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/policy/shadow")

    def approve(self, workspace_id: str, approval_id: str, note: str | None = None) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/approvals/{approval_id}/approve",
                            body={"note": note} if note else {})

    def deny(self, workspace_id: str, approval_id: str, note: str | None = None) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/approvals/{approval_id}/deny",
                            body={"note": note} if note else {})

    def poll_approval(self, approval_id: str) -> dict[str, Any]:
        """Agent-side poll for the status/result of its own approval request."""
        return self.request("GET", f"/gateway/v1/approvals/{approval_id}")

    def audit(self, workspace_id: str, limit: int = 100) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/audit?limit={limit}")

    def verify_audit(self, workspace_id: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/audit/verify", body={})

    def audit_anchor(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/audit/anchor")

    def verify_audit_anchor(self, workspace_id: str, anchor: dict[str, Any]) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/audit/anchor/verify", body=anchor)

    def export_audit(self, workspace_id: str) -> str:
        return self.request("GET", f"/api/workspaces/{workspace_id}/audit/export")

    def get_settings(self) -> dict[str, Any]:
        return self.request("GET", "/api/settings")

    def update_settings(self, update: dict[str, Any]) -> dict[str, Any]:
        return self.request("PUT", "/api/settings", body=update)

    def oauth_providers(self) -> list[dict[str, Any]]:
        return self.request("GET", "/api/oauth/providers")

    def upsert_oauth_provider(self, name: str, *, client_id: str, authorize_url: str,
                              token_url: str, client_secret: str | None = None,
                              scopes: str | None = None, user_info_url: str | None = None,
                              revoke_url: str | None = None, api_base_url: str | None = None,
                              enabled: bool | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {"clientId": client_id, "authorizeUrl": authorize_url, "tokenUrl": token_url}
        for key, value in (("clientSecret", client_secret), ("scopes", scopes),
                           ("userInfoUrl", user_info_url), ("revokeUrl", revoke_url),
                           ("apiBaseUrl", api_base_url), ("enabled", enabled)):
            if value is not None:
                body[key] = value
        return self.request("PUT", f"/api/oauth/providers/{name}", body=body)

    def delete_oauth_provider(self, name: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/oauth/providers/{name}")

    def get_oidc_settings(self) -> dict[str, Any]:
        return self.request("GET", "/api/oidc/settings")

    def update_oidc_settings(self, **kwargs: Any) -> dict[str, Any]:
        return self.request("PUT", "/api/oidc/settings", body=kwargs)

    def list_oauth_connections(self, workspace_id: str) -> list[dict[str, Any]]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/oauth")

    def start_oauth(self, workspace_id: str, provider: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/oauth/{provider}/start", body={})

    def disconnect_oauth(self, workspace_id: str, provider: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/oauth/{provider}")

    def demo_status(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/demo")

    def delete_demo_data(self, workspace_id: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/demo")

    def reset_demo_data(self, workspace_id: str) -> dict[str, Any]:
        return self.request("POST", f"/api/workspaces/{workspace_id}/demo/reset", body={})

    def get_team(self, workspace_id: str) -> dict[str, Any]:
        return self.request("GET", f"/api/workspaces/{workspace_id}/team")

    def add_team_member(self, workspace_id: str, *, email: str, role: str = "MEMBER",
                        name: str | None = None, password: str | None = None) -> dict[str, Any]:
        body: dict[str, Any] = {"email": email, "role": role}
        if name:
            body["name"] = name
        if password:
            body["password"] = password
        return self.request("POST", f"/api/workspaces/{workspace_id}/team/members", body=body)

    def change_member_role(self, workspace_id: str, user_id: str, role: str) -> dict[str, Any]:
        return self.request("PATCH", f"/api/workspaces/{workspace_id}/team/members/{user_id}", body={"role": role})

    def remove_team_member(self, workspace_id: str, user_id: str) -> dict[str, Any]:
        return self.request("DELETE", f"/api/workspaces/{workspace_id}/team/members/{user_id}")
