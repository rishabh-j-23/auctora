"""Command-line client for Auctora's human API and agent gateway."""

from __future__ import annotations

import argparse
import json
import os
import sys
from typing import Any

from .client import AuctoraClient, AuctoraError


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="auctora", description="Auctora delegated-authority CLI")
    parser.add_argument("--base-url", default=os.environ.get("AUCTORA_URL", "http://localhost:8080"))
    parser.add_argument("--human-token", default=os.environ.get("AUCTORA_HUMAN_TOKEN"))
    parser.add_argument("--agent-token", default=os.environ.get("AUCTORA_AGENT_TOKEN"))
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("signup", help="Create a workspace and human token")
    p.add_argument("--name", required=True)
    p.add_argument("--email", required=True)
    p.add_argument("--password", required=True)

    p = sub.add_parser("login", help="Sign in with email and password")
    p.add_argument("--email", required=True)
    p.add_argument("--password", required=True)

    sub.add_parser("me", help="Show current user and workspaces")
    sub.add_parser("settings", help="Get instance settings")

    p = sub.add_parser("set-setting", help="Update an instance setting (admin)")
    p.add_argument("key")
    p.add_argument("value")
    p.add_argument("--json", action="store_true", help="Parse value as JSON (default: number/boolean/string)")

    p = sub.add_parser("agents", help="List agents in a workspace")
    p.add_argument("--workspace", required=True)

    p = sub.add_parser("rotate-secret", help="Rotate an agent secret (one-time display)")
    p.add_argument("--workspace", required=True)
    p.add_argument("--agent", required=True)

    p = sub.add_parser("exchange", help="Exchange agent client credentials for a short-lived token")
    p.add_argument("--client-id", required=True)
    p.add_argument("--client-secret", required=True)
    p.add_argument("--intent", required=True)

    p = sub.add_parser("action", help="Call a tool through the gateway")
    p.add_argument("--tool", required=True)
    p.add_argument("--args", default="{}", help="JSON object of tool arguments")

    p = sub.add_parser("delegate", help="Mint a scoped child token for another agent")
    p.add_argument("--child-agent", required=True)
    p.add_argument("--intent", required=True)

    p = sub.add_parser("mcp", help="Call an MCP method")
    p.add_argument("--method", required=True)
    p.add_argument("--params", default="{}")

    p = sub.add_parser("copilot", help="Draft a policy from natural language (never publishes)")
    p.add_argument("--workspace", required=True)
    p.add_argument("--description", required=True)

    p = sub.add_parser("audit-verify", help="Verify a workspace's audit hash chain")
    p.add_argument("--workspace", required=True)

    p = sub.add_parser("anchor", help="Get a signed audit head anchor")
    p.add_argument("--workspace", required=True)
    return parser


def _coerce(value: str, as_json: bool) -> Any:
    if as_json:
        return json.loads(value)
    if value.lower() in ("true", "false"):
        return value.lower() == "true"
    try:
        return int(value)
    except ValueError:
        try:
            return float(value)
        except ValueError:
            return value


def run(argv: list[str] | None = None, out: Any = None, err: Any = None) -> int:
    out = out or sys.stdout
    err = err or sys.stderr
    args = build_parser().parse_args(argv)
    client = AuctoraClient(args.base_url, human_token=args.human_token, agent_token=args.agent_token)
    try:
        c = args.command
        if c == "signup":
            result = client.signup(args.name, args.email, args.password)
        elif c == "login":
            result = client.login(args.email, args.password)
        elif c == "me":
            result = client.me()
        elif c == "settings":
            result = client.get_settings()
        elif c == "set-setting":
            result = client.update_settings({args.key: _coerce(args.value, args.json)})
        elif c == "agents":
            result = client.list_agents(args.workspace)
        elif c == "rotate-secret":
            result = client.rotate_agent_secret(args.workspace, args.agent)
        elif c == "exchange":
            result = client.exchange_agent_token(args.client_id, args.client_secret, args.intent)
        elif c == "action":
            status, result = client.execute_action(args.tool, json.loads(args.args))
            result = {"status": status, **result} if isinstance(result, dict) else result
        elif c == "delegate":
            result = client.delegate(args.child_agent, args.intent)
        elif c == "mcp":
            result = client.mcp(args.method, json.loads(args.params))
        elif c == "copilot":
            result = client.copilot(args.workspace, args.description)
        elif c == "audit-verify":
            result = client.verify_audit(args.workspace)
        elif c == "anchor":
            result = client.audit_anchor(args.workspace)
        else:
            raise AuctoraError(0, "unknown_command", f"Unknown command: {c}")
        print(json.dumps(result, indent=2, default=str), file=out)
        return 0
    except (AuctoraError, json.JSONDecodeError) as exc:
        code = exc.code if isinstance(exc, AuctoraError) else "invalid_json"
        print(f"error: {code}: {exc}", file=err)
        return 1


def main() -> None:
    raise SystemExit(run())


if __name__ == "__main__":
    main()
