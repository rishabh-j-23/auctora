import io
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

from auctora_sdk import AuctoraClient, AuctoraError
from auctora_sdk.cli import run as cli_run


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

    def _body(self):
        length = int(self.headers.get("Content-Length", "0"))
        return json.loads(self.rfile.read(length)) if length else {}

    def do_GET(self):
        path = urlparse(self.path).path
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
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_POST(self):
        path = urlparse(self.path).path
        body = self._body()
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
        return self._send(404, {"error": "not_found", "message": "Unknown route"})

    def do_PUT(self):
        path = urlparse(self.path).path
        if path == "/api/settings":
            body = self._body()
            return self._send(200, {"tokenTtlSeconds": body.get("tokenTtlSeconds", 900)})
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

    def test_client_flows_and_errors(self):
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
