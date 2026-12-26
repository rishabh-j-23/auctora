# auctora-sdk (Python)

Stdlib-only typed Python client and CLI for [Auctora](../../README.md)'s human API and agent
gateway (REST + MCP). Requires Python 3.11+.

```bash
cd sdks/python
python -m unittest discover -s tests -v
```

## Client quickstart

```python
from auctora_sdk import AuctoraClient, AuctoraError

client = AuctoraClient("http://localhost:8080")
auth = client.signup("Ada", "ada@example.com", "correct-horse-42")
human = client.with_human_token(auth["token"])

rotated = human.rotate_agent_secret(auth["activeWorkspaceId"], agent_id)
token = client.exchange_agent_token(rotated["agent"]["clientId"], rotated["clientSecret"], "Check order 1042")
agent = human.with_agent_token(token["accessToken"])
status, outcome = agent.execute_action("billing.get_order", {"orderId": "1042"})
# 200 ALLOW, 202 ASK (outcome["approvalId"]), or 403 DENY

child = agent.delegate(other_agent_id, "Check order 1042")
anchor = human.audit_anchor(auth["activeWorkspaceId"])
```

`dpop_proof(method, htu, access_token)` can be supplied for deployments with DPoP enabled in Settings → Instance.
API failures raise `AuctoraError` with `status`, `code` and `message`.

## CLI

```bash
export AUCTORA_URL=http://localhost:8080
auctora signup --name Ada --email ada@example.com --password 'correct-horse-42'
export AUCTORA_HUMAN_TOKEN='<token>'
auctora me
auctora agents --workspace '<ws>'
auctora copilot --workspace '<ws>' --description 'Allow read lookups and small refunds'
auctora audit-verify --workspace '<ws>'
auctora set-setting tokenTtlSeconds 900
```
