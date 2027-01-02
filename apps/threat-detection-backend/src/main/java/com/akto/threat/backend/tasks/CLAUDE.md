# SIEM forwarding (Elastic, QRadar, Sentinel)

The threat backend copies malicious events to a customer's SIEM. This doc covers the shared outbox and Elastic.

## Data flow

1. `FlushMessagesToDB.java` queues each new event for every enabled SIEM, then stores it. Events with a `dedupeKey`
   (config and vulnerable-app findings) are never queued.
2. `ElasticForwarder.java` queues only `ENDPOINT` and `AGENTIC` events, mapped by `ElasticEventMapper.java`.
3. `SiemOutbox.java` holds them in the per-account `siem_outbox` collection and sends batches of 200 under a
   cluster lease (`siem_forwarder_lock`).
4. Elastic is sent to every 30s through `_bulk` with `create` and the Akto event id as `_id`.

Settings are one document per account and destination in `common.siem_integrations` (`SiemConfig` subclasses in
`apps/threat-detection-backend/src/main/java/com/akto/threat/backend/db/`). Routes are in
`apps/threat-detection-backend/src/main/java/com/akto/threat/backend/router/DashboardRouter.java`; the dashboard
proxies to them from `apps/dashboard/src/main/java/com/akto/action/siem/ElasticAction.java`. The page is
`apps/dashboard/web/polaris_web/web/src/apps/dashboard/pages/settings/integrations/Elastic.jsx`.

`SiemOutbox` is used by QRadar and Elastic. `SentinelForwarder.java` still has its own copy of the queue.

## Elastic decisions

- Data stream: `logs-akto.guardrail-activity` unless the customer names one (`logs-<dataset>-<namespace>`).
  `data_stream.*` and `event.dataset` come from the name at send time. Elastic creates the stream on first write.
- The API key needs only `auto_configure` and `create_doc` on that stream.
- Nothing from the request or response is sent: no payload, headers, evidence line or query string. The customer
  opens Akto for that. `akto.actor` can still be an email address.
- `event.severity` is 21, 47, 73 or 99: what Elastic's "External Alerts" rule maps to low through critical.
- Customers build rules on the field names: add fields, never rename or retype one.
- Per event result: 201 and 409 delivered; 401, 403, 404, 408, 429 and 5xx keep the whole batch and pause the
  account for 5 minutes; other 4xx count an attempt and are marked `FAILED` after 3.
- Any failed request or unreadable reply keeps the batch. It is never treated as delivered.
- Unsent events older than 1 day are dropped with a logged count. QRadar keeps 7 days (the TTL index).
- A blank API key keeps the saved one only when the URL is unchanged.
- `SiemUrlGuard.java`: HTTPS only, no redirects. This machine, link-local and metadata addresses are always
  refused; private networks too unless `SIEM_ALLOW_PRIVATE_HOSTS=true`.

## Gotchas

- Elasticsearch answers 200 when it refuses events, so read each item.
- `_id` is only unique within one backing index: a resend after a rollover is stored twice.
- Settings are cached for 60s, so events can be missed for a minute after enabling.
- Behind an HTTP proxy the connect-time address check covers only the proxy lookup; the check before each send
  still applies.
- Disabling a destination discards its queued events.

## Operating it

Off by default. Kill switch: set `enabled: false` on the account's `siem_integrations` document. Deploy the threat
backend before the dashboard. Broken looks like repeated `Elastic forwarding failed` lines for an account, or an
enabled account with no `Elastic forward` lines while events are stored.

## Open work

- Delivery status is not shown on the settings page; it is only logged.
- Checked on local Elastic 9.4.1: External Alerts severity and alert name, and alerts for late deliveries. Not on
  Serverless. Alert risk score stays at the rule's default (47) because `event.risk_score` is not sent.
- Not forwarded: audit logs, config and vulnerable-app findings, later status changes, events from before enabling.
- No private CA upload, so Elasticsearch needs a publicly trusted certificate.
