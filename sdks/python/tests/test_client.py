import io
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

from auctora_sdk import AuctoraClient, AuctoraError
from auctora_sdk.cli import run as cli_run


CALLS = []
LLM_SETTINGS = {"provider": None, "model": None, "baseUrl": None, "configured": False,
                "keyHint": None, "updatedAt": None}


def tool_row(tool_id, **overrides):
    row = {"id": tool_id, "workspaceId": "ws1", "name": "billing.get_order", "title": "Get order",
           "description": "", "category": "READ", "riskLevel": "LOW", "inputSchema": {"type": "object"},
           "credentialId": None, "enabled": True, "builtin": False, "targetUrl": None, "httpMethod": None}
    row.update(overrides)
    return row


def session_view(session_id, **overrides):
    view = {"id": session_id, "workspaceId": "ws1", "agentId": "agent1", "agentName": "Support Agent",
            "title": "Support run", "status": "ACTIVE", "pendingApprovalId": "ap1", "scenario": None,
            "entries": [], "createdAt": "2026-12-26T00:00:00Z", "updatedAt": "2026-12-26T00:00:00Z"}
    view.update(overrides)
    return view


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def _send(self, status, body):
        raw = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _empty(self, status=204):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _body(self):
        length = int(self.headers.get("Content-Length", "0"))
        return json.loads(self.rfile.read(length)) if length else {}

    def _record(self, method, body=None):
        CALLS.append({"method": method, "path": urlparse(self.path).path,
                      "headers": dict(self.headers), "body": body})

    def do_GET(self):
        path = urlparse(self.path).path
        self._record("GET")
        if path == "/api/public/auth-options":
            return self._send(200, {"oidcEnabled": False, "oidcLabel": "Sign in with SSO", "oidcStartUrl": "/oauth2/authorization/oidc"})
        if path == "/api/me":
            if self.headers.get("Authorization") != "Bearer human-jwt":
                return self._send(401, {"error": "unauthorized", "message": "Sign in to continue."})
            return self._send(200, {"user": {"id": "u1", "email": "a@b.com"}, "workspaces": []})
        if path == "/api/settings":
            return self._send(200, {"tokenTtlSeconds": 900})
        if path == "/api/workspaces/ws1/audit/anchor":
            return self._send(200, {"workspaceId": "ws1", "sequence": 3, "headHash": "a" * 64,
                                    "signedAt": "2026-12-25T00:00:00Z", "algorithm": "HMAC-SHA256", "signature": "sig"})
        if path == "/api/workspaces":
            return self._send(200, [{"id": "ws1", "name": "Acme Support", "slug": "acme",
                                     "role": "OWNER", "createdAt": "2026-01-01T00:00:00Z"}])
        if path == "/api/workspaces/ws1":
            return self._send(200, {
                "workspace": {"id": "ws1", "name": "Acme Support", "slug": "acme",
                              "role": "OWNER", "createdAt": "2026-01-01T00:00:00Z"},
                "role": "OWNER",
                "members": [{"id": "u1", "email": "a@b.com", "name": "A", "role": "OWNER",
                             "createdAt": "2026-01-01T00:00:00Z"}],
            })
        if path == "/api/workspaces/ws1/members":
            return self._send(200, [{"id": "u1", "email": "a@b.com", "name": "A", "role": "OWNER",
                                     "createdAt": "2026-01-01T00:00:00Z"}])
        if path == "/api/workspaces/ws1/overview":
            return self._send(200, {"agentsTotal": 1, "agentsActive": 1, "pendingApprovals": 1,
                                    "toolsEnabled": 1, "auditEvents": 3, "llmConfigured": LLM_SETTINGS["configured"],
                                    "usage": {}, "policy": {"id": "p1", "version": 1},
                                    "recentEvents": [], "workspace": {"id": "ws1", "name": "Acme Support"},
                                    "role": "OWNER"})
        if path == "/api/workspaces/ws1/demo":
            return self._send(200, {"demoDataPresent": True, "seededCredentialPresent": True})
        if path == "/api/workspaces/ws1/tools":
            return self._send(200, [tool_row("tool1")])
        if path == "/api/workspaces/ws1/credentials":
            return self._send(200, [{"id": "cred1", "name": "Stripe", "kind": "API_KEY",
                                     "hint": "••••4242", "createdAt": "2026-01-01T00:00:00Z", "rotatedAt": None}])
        if path == "/api/workspaces/ws1/llm":
            return self._send(200, LLM_SETTINGS)
        if path == "/api/workspaces/ws1/playground/scenarios":
            return self._send(200, {"scenarios": [{"id": "sc1", "title": "Refund request",
                                                   "description": "Issue a refund", "prompt": "Refund order 1042",
                                                   "requiresApproval": True}], "llmConfigured": True})
        if path == "/api/workspaces/ws1/playground/sessions":
            return self._send(200, [session_view("sess1")])
        if path == "/api/workspaces/ws1/playground/sessions/sess1":
            return self._send(200, session_view("sess1"))
        if path == "/api/workspaces/ws1/policies":
            return self._send(200, [{"id": "p1", "name": "Support Safety Policy", "version": 2, "active": True},
                                    {"id": "p0", "name": "Initial Policy", "version": 1, "active": False}])
        if path == "/api/workspaces/ws1/policy/shadow":
            return self._send(200, {"name": "Shadow draft", "requireIntentCheck": True,
                                    "maxActionsPerDay": 500, "maxDailyAmount": 1000, "rules": [],
                                    "createdBy": "u1", "createdAt": "2026-12-25T00:00:00Z"})
        if path == "/gateway/v1/approvals/ap1":
            return self._send(200, {"approvalId": "ap1", "status": "DENIED", "decision": "DENY",
                                    "note": "too large"})
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_POST(self):
        path = urlparse(self.path).path
        body = self._body()
        self._record("POST", body)
        if path == "/api/auth/signup":
            return self._send(200, {"token": "human-jwt", "user": {"id": "u1", "email": body["email"]},
                                    "workspaces": [], "activeWorkspaceId": "ws1"})
        if path.startswith("/api/workspaces/") and path.endswith("/rotate-secret"):
            return self._send(200, {"agent": {"id": "agent1", "clientId": "agt_1"}, "clientSecret": "auc_sk_ok"})
        if path == "/api/v1/tokens":
            if body.get("clientSecret") != "auc_sk_ok":
                return self._send(401, {"error": "invalid_client", "message": "Invalid agent credentials."})
            return self._send(200, {"accessToken": "agent-jwt", "tokenType": "Bearer", "expiresIn": 900,
                                    "agentId": "agent1", "workspaceId": "ws1", "intentId": "i1"})
        if path == "/gateway/v1/actions":
            if self.headers.get("Authorization") != "Bearer agent-jwt":
                return self._send(401, {"error": "missing_token", "message": "An agent bearer token is required."})
            if body["tool"] == "billing.get_order":
                return self._send(200, {"decision": "ALLOW", "receiptId": "r1", "result": {"found": True}})
            if body["arguments"].get("amount") == 250:
                return self._send(202, {"decision": "ASK", "approvalId": "ap1"})
            return self._send(403, {"decision": "DENY", "ruleId": "rule-refund-deny"})
        if path == "/gateway/v1/delegate":
            return self._send(200, {"accessToken": "child-jwt", "depth": 2, "parentJti": "jti1", "familyId": "fam1"})
        if path == "/gateway/mcp":
            return self._send(200, {"jsonrpc": "2.0", "id": body["id"], "result": {"tools": [{"name": "billing.get_order"}]}})
        if path == "/api/workspaces/ws1/policy/copilot":
            return self._send(200, {"engine": "heuristic", "draft": {"name": "Draft", "rules": []}, "dryRun": [], "notes": []})
        if path == "/api/workspaces/ws1/audit/verify":
            return self._send(200, {"valid": True, "count": 3, "headHash": "a" * 64, "message": "All 3 events verified."})
        if path == "/api/auth/logout":
            return self._send(200, {"ok": True})
        if path == "/api/workspaces":
            return self._send(201, {"id": "ws2", "name": body["name"], "slug": "ws2",
                                    "role": "OWNER", "createdAt": "2026-01-01T00:00:00Z"})
        if path == "/api/workspaces/ws1/demo/reset":
            return self._send(200, {"ok": True, "message": "Demo data reset."})
        if path == "/api/workspaces/ws1/tools":
            return self._send(200, tool_row("tool2", **body))
        if path == "/api/workspaces/ws1/credentials":
            return self._send(201, {"id": "cred2", "name": body["name"], "kind": body["kind"],
                                    "hint": "••••" + str(body["value"])[-4:],
                                    "createdAt": "2026-01-01T00:00:00Z", "rotatedAt": None})
        if path == "/api/workspaces/ws1/llm/test":
            return self._send(200, {"ok": True, "reply": "pong"})
        if path == "/api/workspaces/ws1/playground/sessions":
            return self._send(201, session_view("sess1", title=body.get("title", "New session"),
                                                agentId=body.get("agentId", "agent1")))
        if path == "/api/workspaces/ws1/playground/sessions/sess1/scenarios/sc1":
            return self._send(200, session_view("sess1", scenario="sc1"))
        if path == "/api/workspaces/ws1/playground/sessions/sess1/messages":
            return self._send(200, session_view("sess1", entries=[{"role": "user", "content": body["content"]}]))
        if path == "/api/workspaces/ws1/playground/sessions/sess1/decision":
            return self._send(200, session_view("sess1", status="APPROVED" if body["approve"] else "DENIED",
                                                entries=[{"note": body.get("note")}]))
        if path == "/api/workspaces/ws1/playground/sessions/sess1/resume":
            return self._send(200, session_view("sess1", status="RESUMED"))
        if path == "/api/workspaces/ws1/policy/test":
            effect = "ASK" if body.get("args", {}).get("amount", 0) > 100 else "ALLOW"
            return self._send(200, {"effect": effect, "ruleId": "rule-refund", "ruleName": "Refund guard",
                                    "reason": "Amount above threshold", "intentCheckApplies": False, "notes": []})
        if path == "/api/workspaces/ws1/approvals/ap1/deny":
            return self._send(200, {"id": "ap1", "status": "DENIED", "note": body.get("note")})
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_PUT(self):
        path = urlparse(self.path).path
        body = self._body()
        self._record("PUT", body)
        if path == "/api/settings":
            return self._send(200, {"tokenTtlSeconds": body.get("tokenTtlSeconds", 900)})
        global LLM_SETTINGS
        if path == "/api/workspaces/ws1/llm":
            LLM_SETTINGS = {"provider": body.get("provider"), "model": body.get("model"),
                            "baseUrl": body.get("baseUrl"), "configured": True,
                            "keyHint": "••••" + body["apiKey"][-4:] if body.get("apiKey") else None,
                            "updatedAt": "2026-12-26T00:00:00Z"}
            return self._send(200, LLM_SETTINGS)
        if path == "/api/workspaces/ws1/tools/tool2":
            return self._send(200, tool_row("tool2", **body))
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_PATCH(self):
        path = urlparse(self.path).path
        body = self._body()
        self._record("PATCH", body)
        if path == "/api/workspaces/ws1":
            return self._send(200, {"workspace": {"id": "ws1", "name": body["name"], "slug": "acme",
                                                  "role": "OWNER", "createdAt": "2026-01-01T00:00:00Z"}})
        if path == "/api/workspaces/ws1/tools/tool2":
            return self._send(200, tool_row("tool2", enabled=body["enabled"]))
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_DELETE(self):
        path = urlparse(self.path).path
        self._record("DELETE")
        if path in ("/api/workspaces/ws1/credentials/cred2",
                    "/api/workspaces/ws1/playground/sessions/sess1"):
            return self._empty()
        if path in ("/api/workspaces/ws1/tools/tool2",
                    "/api/workspaces/ws1/llm",
                    "/api/workspaces/ws1/demo"):
            global LLM_SETTINGS
            if path == "/api/workspaces/ws1/llm":
                LLM_SETTINGS = {"provider": None, "model": None, "baseUrl": None,
                                "configured": False, "keyHint": None, "updatedAt": None}
            return self._send(200, {"ok": True})
        return self._send(404, {"error": "not_found", "message": "Unknown route"})


class PythonSdkTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def assert_called(self, method, path, body=None):
        call = next((c for c in CALLS if c["method"] == method and c["path"] == path), None)
        self.assertIsNotNone(call, f"Expected {method} {path} to be called")
        if body is not None:
            self.assertEqual(call["body"], body)
        return call

    def test_client_flows_and_errors(self):
        CALLS.clear()
        c = AuctoraClient(self.url)
        self.assertFalse(c.auth_options()["oidcEnabled"])
        auth = c.signup("Ada", "ada@example.com", "correct-horse-42")
        human = c.with_human_token(auth["token"])
        self.assertEqual(auth["user"]["email"], "ada@example.com")
        self.assertEqual(human.me()["user"]["email"], "a@b.com")
        with self.assertRaises(AuctoraError) as ctx:
            AuctoraClient(self.url).me()
        self.assertEqual(ctx.exception.code, "unauthorized")

        rotated = human.rotate_agent_secret("ws1", "agent1")
        self.assertTrue(rotated["clientSecret"].startswith("auc_sk_"))
        with self.assertRaises(AuctoraError) as bad:
            c.exchange_agent_token("agt_1", "wrong", "test")
        self.assertEqual(bad.exception.status, 401)
        token = c.exchange_agent_token("agt_1", "auc_sk_ok", "Check order 1042")
        agent = human.with_agent_token(token["accessToken"])

        status, allow = agent.execute_action("billing.get_order", {"orderId": "1042"})
        self.assertEqual((status, allow["decision"]), (200, "ALLOW"))
        status, ask = agent.execute_action("billing.issue_refund", {"amount": 250})
        self.assertEqual((status, ask["decision"]), (202, "ASK"))
        status, deny = agent.execute_action("billing.issue_refund", {"amount": 5000})
        self.assertEqual((status, deny["decision"]), (403, "DENY"))
        self.assertEqual(agent.delegate("agent2", "Check order 1042")["depth"], 2)
        self.assertEqual(agent.mcp("tools/list")["result"]["tools"][0]["name"], "billing.get_order")
        self.assertEqual(human.copilot("ws1", "allow reads")["engine"], "heuristic")
        self.assertTrue(human.verify_audit("ws1")["valid"])
        self.assertEqual(human.audit_anchor("ws1")["algorithm"], "HMAC-SHA256")
        self.assertEqual(human.update_settings({"tokenTtlSeconds": 120})["tokenTtlSeconds"], 120)

    def test_tools_credentials_and_llm_settings(self):
        CALLS.clear()
        c = AuctoraClient(self.url, human_token="human-jwt")

        self.assertEqual(len(c.get_tools("ws1")), 1)
        created = c.create_tool("ws1", {"name": "billing.refund", "title": "Refund", "category": "WRITE"})
        self.assertEqual(created["id"], "tool2")
        self.assertEqual(created["title"], "Refund")
        updated = c.update_tool("ws1", "tool2", {"name": "billing.refund", "title": "Refund v2"})
        self.assertEqual(updated["title"], "Refund v2")
        self.assertFalse(c.set_tool_enabled("ws1", "tool2", False)["enabled"])
        self.assertEqual(c.delete_tool("ws1", "tool2"), {"ok": True})

        self.assert_called("GET", "/api/workspaces/ws1/tools")
        self.assert_called("POST", "/api/workspaces/ws1/tools",
                           {"name": "billing.refund", "title": "Refund", "category": "WRITE"})
        self.assert_called("PUT", "/api/workspaces/ws1/tools/tool2",
                           {"name": "billing.refund", "title": "Refund v2"})
        self.assert_called("PATCH", "/api/workspaces/ws1/tools/tool2", {"enabled": False})
        self.assert_called("DELETE", "/api/workspaces/ws1/tools/tool2")

        self.assertEqual(c.get_credentials("ws1")[0]["hint"], "••••4242")
        cred = c.create_credential("ws1", name="Stripe", kind="API_KEY", value="sk_test_4242")
        self.assertEqual(cred["hint"], "••••4242")
        self.assertIsNone(c.delete_credential("ws1", "cred2"))
        self.assert_called("POST", "/api/workspaces/ws1/credentials",
                           {"name": "Stripe", "kind": "API_KEY", "value": "sk_test_4242"})
        self.assert_called("DELETE", "/api/workspaces/ws1/credentials/cred2")

        self.assertFalse(c.get_llm_settings("ws1")["configured"])
        saved = c.save_llm_settings("ws1", provider="openai", model="gpt-4o", api_key="sk-9999")
        self.assertTrue(saved["configured"])
        self.assertEqual(saved["keyHint"], "••••9999")
        self.assertEqual(c.get_llm_settings("ws1")["model"], "gpt-4o")
        self.assertEqual(c.test_llm_settings("ws1"), {"ok": True, "reply": "pong"})
        self.assertEqual(c.delete_llm_settings("ws1"), {"ok": True})
        self.assertFalse(c.get_llm_settings("ws1")["configured"])
        self.assert_called("PUT", "/api/workspaces/ws1/llm",
                           {"provider": "openai", "model": "gpt-4o", "apiKey": "sk-9999"})
        self.assert_called("POST", "/api/workspaces/ws1/llm/test", {})
        self.assert_called("DELETE", "/api/workspaces/ws1/llm")

    def test_playground_sessions_and_scenarios(self):
        CALLS.clear()
        c = AuctoraClient(self.url, human_token="human-jwt")

        catalog = c.get_playground_scenarios("ws1")
        self.assertEqual(catalog["scenarios"][0]["id"], "sc1")
        self.assertEqual(c.get_playground_sessions("ws1")[0]["id"], "sess1")
        session = c.create_playground_session("ws1", agent_id="agent1", title="Demo run")
        self.assertEqual(session["title"], "Demo run")
        self.assertEqual(c.get_playground_session("ws1", "sess1")["status"], "ACTIVE")
        self.assertEqual(c.run_playground_scenario("ws1", "sess1", "sc1")["scenario"], "sc1")
        messaged = c.send_playground_message("ws1", "sess1", "Refund order 1042")
        self.assertEqual(messaged["entries"][0]["content"], "Refund order 1042")
        decided = c.decide_playground_session("ws1", "sess1", approve=False, note="Too large")
        self.assertEqual(decided["status"], "DENIED")
        self.assertEqual(c.resume_playground_session("ws1", "sess1")["status"], "RESUMED")
        self.assertIsNone(c.delete_playground_session("ws1", "sess1"))

        self.assert_called("GET", "/api/workspaces/ws1/playground/scenarios")
        self.assert_called("GET", "/api/workspaces/ws1/playground/sessions")
        self.assert_called("POST", "/api/workspaces/ws1/playground/sessions",
                           {"agentId": "agent1", "title": "Demo run"})
        self.assert_called("GET", "/api/workspaces/ws1/playground/sessions/sess1")
        self.assert_called("POST", "/api/workspaces/ws1/playground/sessions/sess1/scenarios/sc1", {})
        self.assert_called("POST", "/api/workspaces/ws1/playground/sessions/sess1/messages",
                           {"content": "Refund order 1042"})
        self.assert_called("POST", "/api/workspaces/ws1/playground/sessions/sess1/decision",
                           {"approve": False, "note": "Too large"})
        self.assert_called("POST", "/api/workspaces/ws1/playground/sessions/sess1/resume", {})
        self.assert_called("DELETE", "/api/workspaces/ws1/playground/sessions/sess1")

    def test_workspaces_policy_approvals_and_logout(self):
        CALLS.clear()
        c = AuctoraClient(self.url, human_token="human-jwt")

        self.assertEqual(c.get_workspaces()[0]["id"], "ws1")
        self.assertEqual(c.create_workspace("New WS")["name"], "New WS")
        self.assertEqual(c.get_workspace("ws1")["role"], "OWNER")
        self.assertEqual(c.rename_workspace("ws1", "Acme")["workspace"]["name"], "Acme")
        self.assertEqual(c.get_workspace_members("ws1")[0]["email"], "a@b.com")
        self.assertEqual(c.get_overview("ws1")["agentsActive"], 1)
        self.assertTrue(c.demo_status("ws1")["demoDataPresent"])
        self.assertTrue(c.reset_demo_data("ws1")["ok"])
        self.assertEqual(c.delete_demo_data("ws1"), {"ok": True})
        self.assertEqual(c.logout(), {"ok": True})

        self.assert_called("POST", "/api/workspaces", {"name": "New WS"})
        self.assert_called("PATCH", "/api/workspaces/ws1", {"name": "Acme"})
        self.assert_called("GET", "/api/workspaces/ws1/members")
        self.assert_called("GET", "/api/workspaces/ws1/overview")
        self.assert_called("GET", "/api/workspaces/ws1/demo")
        self.assert_called("DELETE", "/api/workspaces/ws1/demo")
        self.assert_called("POST", "/api/workspaces/ws1/demo/reset", {})
        self.assert_called("POST", "/api/auth/logout", {})

        versions = c.get_policy_versions("ws1")
        self.assertEqual(len(versions), 2)
        self.assertEqual(versions[0]["version"], 2)
        result = c.test_policy("ws1", "billing.issue_refund", args={"amount": 250})
        self.assertEqual(result["effect"], "ASK")
        self.assert_called("GET", "/api/workspaces/ws1/policies")
        self.assert_called("POST", "/api/workspaces/ws1/policy/test",
                           {"tool": "billing.issue_refund", "args": {"amount": 250}})
        self.assertEqual(c.get_shadow("ws1")["createdBy"], "u1")
        self.assert_called("GET", "/api/workspaces/ws1/policy/shadow")

        self.assertEqual(c.deny("ws1", "ap1", "Too large")["status"], "DENIED")
        self.assert_called("POST", "/api/workspaces/ws1/approvals/ap1/deny", {"note": "Too large"})
        self.assertEqual(c.with_agent_token("agent-jwt").poll_approval("ap1")["status"], "DENIED")
        self.assert_called("GET", "/gateway/v1/approvals/ap1")

    def test_cli_outputs_json_and_reports_errors(self):
        out, err = io.StringIO(), io.StringIO()
        code = cli_run(["--base-url", self.url, "--human-token", "human-jwt", "me"], out=out, err=err)
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(out.getvalue())["user"]["email"], "a@b.com")

        out, err = io.StringIO(), io.StringIO()
        code = cli_run(["--base-url", self.url, "me"], out=out, err=err)
        self.assertEqual(code, 1)
        self.assertIn("unauthorized", err.getvalue())


if __name__ == "__main__":
    unittest.main()
