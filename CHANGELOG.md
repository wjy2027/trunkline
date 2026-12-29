# Changelog

English · [中文](CHANGELOG-ZH.md)

This project follows Semantic Versioning. Only released capabilities are recorded here; see [README](README.md) for what comes next.

## v0.5.0 — Stronger guardrails: prompt-injection defense, least privilege, output scanning, template market (2026-12-29)

### What's new

- **Prompt-injection detection (G10).** Requests pass an injection scan before reaching any model: six built-in rule families cover instruction override ("ignore previous instructions"), jailbreak phrasing, system-prompt probing, forged chat-control tokens, delimiter forgery and encoding obfuscation. Hits are **blocked by default** with a standard error response, or can be switched to log-only mode for false-positive tuning. Rules can be extended via config or disabled by id; scan failures fail open so the security layer never becomes an availability single point. Administrators see who injected what and when in the **alert center**, and can acknowledge, mute or resolve those alerts like any other.
- **Output scanning (gray release, off by default).** The counterpart to injection detection: model output is scanned incrementally while streaming against the same rule set. Off by default; when enabled it starts in log-only mode, and you switch to blocking after false positives are acceptable. Deployments running the commercial content-moderation extension take over automatically and this capability steps aside.
- **Sanitization and output-scan hits land in the alert center.** These two security event types were previously misrecorded as "system maintenance" (a known defect up to v0.4.5); they now persist under their correct types. **Historical mislabeled rows are not rewritten** — they remain identifiable via metadata but their stored type is left as-is.
- **Template market.** "Tools → One-click scenario" grows from 4 built-in templates to 8 (low-cost chat, reasoning assistant, internal compliance, high-availability production). Some templates carry cache suggestions — applying them adjusts the (global) response-cache configuration, as noted in each template's description; semantic cache is shown as a suggestion only, since its behavior depends on the deployment.
- **Least privilege (existing capability, now part of the release story).** Endpoints not registered in the authorization policy default to admin-only (fail-closed); platform-level operations (tenant management, cross-tenant usage statistics) require platform-admin scope so tenant admins cannot escalate; call-history request/response bodies are admin-only and every body access is itself audited. The code shipped in earlier releases; this version completes its acceptance and adds it to the release narrative.

### Upgrade notes

- **Upgrading from 0.4.5 runs two small database changes** (both embedded and PostgreSQL covered): the security-audit event whitelist grows by three types (injection detection, response sanitization, output scan), and the scenario-template table gains a column to persist cache suggestions (see Fixed below). Existing configuration, keys, usage and alert states are preserved.
- Output scanning is off by default — upgrading changes nothing until you explicitly enable it in configuration and restart (startup-time configuration, same as injection detection; no hot reload yet).

### Fixed

- **Injection-hit and response-sanitization events are no longer misrecorded as "system maintenance"**: they were invisible in the alert center and security statistics while polluting the maintenance event stream. Unmappable event-type strings now leave the original name in metadata (rawEventType) for on-disk traceability.
- **Template cache suggestions no longer vanish on persistence** (found during pre-release field testing): cache suggestions had no storage column, so they only existed in the built-in seed definitions — templates read back from the database never carried them, and applying a template never actually adjusted the cache configuration. Storage and read/write paths are now wired through. Existing rows are unaffected (the column stays empty and applying keeps cache config untouched) until the template is re-saved or overwritten with a built-in template.

## v0.4.5 — Easier to use: built-in AI assistant, visible prices, config that survives restarts (2026-12-23)

### What's new

- **A built-in AI assistant.** A draggable chat bubble sits in the corner of the page. Ask how a feature works or where to change a setting, and the answer appears as it is written — no waiting for a full block of text. Suggested questions get you started, each answer shows which feature it is based on with a one-click jump to the right settings page, and off-topic questions get clickable related topics instead of made-up answers.
- **It keeps up with the conversation.** Recent chats survive a page refresh, follow-up questions work in context, and relevant help appears right on the keys, quota and billing pages. You can paste an error screenshot to read its text into the question, or speak instead of type. Pressing Stop stops generation right away with no extra token use, and every answer can be copied or regenerated in one click.
- **Model pricing is now part of the open-source edition.** Prices are maintained right in the console and take effect immediately. Cost figures now show up in team usage, my bills, my quota and API key views, without needing a separate edition.
- **Runtime changes survive a restart.** Settings changed while running are saved to the database and restored automatically on startup, for both the built-in database and PostgreSQL. The service still starts if the database is temporarily unavailable.
- **Clearer playground notice.** The playground now states up front that it uses your login session rather than an API key, so it does not consume key quota; usage is recorded only under My Quota / My Bills.

### Upgrading

- **Upgrading from 0.4.0 runs two small database changes automatically** (both the built-in database and PostgreSQL are covered): one for runtime config, one for model prices. Existing configuration, keys, usage and billing records keep working.
- Model prices are seeded from the built-in baseline on first upgrade and can be edited any time in the console, with changes taking effect immediately.

### Fixes

- **The assistant no longer exposes internal rule text.** Answers are filtered by role and edition so each user only sees what applies to them.
- **Everyday questions now get answered.** Expanded synonyms and common phrasings cover questions such as adding tenants or finding logs.

## v0.4.0 — Choose better: semantic routing, cost savings and built-in governance (2026-12-15)

### Highlights

- **Cost-reduction controls you can turn on and verify.** A new Savings section in Global Settings lets you enable routing-level savings features one by one, each with a plain-language description. Savings attribution now records the real facts behind every call — tokens, cache hits and downgrades — and reports the resulting net saving, so you can see what was actually saved instead of a guessed number.
- **Semantic-aware routing with a hard safety floor.** Custom rules are evaluated through a semantic routing guard before any semantic downgrade is applied, so a rule hit can never bypass the price check. When no price can be determined the guard fails closed rather than routing blind. Explicit model requests are left untouched.
- **Semantic caching.** Repeated or similar prompts can reuse a prior answer, with a DLP guard on cache hits and prompt-prefix stabilization so trivial wording changes don't defeat the cache.
- **Built-in AI governance guardrails.** A set of opt-in guards covers fallback price checks, net-saving decisions, anomaly detection, output budgets, schema validation, in-flight deduplication, client-disconnect auditing and showback reporting. Each is feature-flagged with a kill switch, so you can adopt them gradually.
- **Capability profiles and scenario templates are now database-backed.** The built-in baselines are seeded into the database at startup and managed through admin APIs, while deployments can still override or extend them through the existing provider SPI. The console reads from the database with a short-lived snapshot cache, so edits show up without a restart.

### Fixes

- **Model capability profiles load on first open.** A concurrency race in the profile snapshot cache could return an empty list on the first page load when two requests arrived together; the snapshot is now re-read inside the lock, and empty reads are not cached.
- **Anonymous feature discovery no longer clears your session.** The enterprise features probe endpoint is anonymously accessible and no longer triggers the client's global 401 handler.
- **Savings configuration labels are readable.** Every savings switch now shows a proper name and description in both English and Chinese instead of a bare "Enabled".
- **Playground and capability pages no longer show two vertical scrollbars.** Both pages fit the viewport height and scroll only inside their content areas.

## v0.3.0 — See more clearly: alerts you can act on, and a heads-up before you run out (2026-12-09)

### What's new

- **Alerts have a home of their own.** Instead of digging through records, you get a list you can browse and filter. Mark an alert as handled, silence it for a while, or reopen it. Handling an alert keeps the list and the alert count honest.
- **A warning before you hit your limit.** The overview shows roughly when an API key will use up its allowance, based on recent usage — and stays quiet when there isn't enough data to make a sensible guess.
- **Quota alerts.** You can now get alerted when a key, a model pool, or a provider is close to its limit. This is off by default, so you can try it before turning it on.

## v0.2.5 — Reliable multi-replica operation (2026-12-07)

### Highlights

- **Multi-replica config hot-reload**: configuration changes propagate across replicas through Redis pub/sub with a polling fallback, covering six version lines. A fail-fast startup self-check refuses to boot when replica count and shared-state settings disagree.
- **Hardened authentication and audit**: audit persistence now routes identity lifecycle events to the audit-chain hook only, keeping them out of the fixed-schema security audit table. A circular bean dependency in account deletion was removed.
- **Quota and tracing hardening**: quota ledger defaults aligned, trace archival and config-audit trace correlation added, and health probes separated from readiness.

### Behavior changes

- **Quota ledger Java default aligned to enabled** (upstream 3.8.2 #1089): the `trunkline.quota.enabled` field default changed from `false` to `true`. Because `config/quota/quota-base.yml` has explicitly set `enabled: true` since the first release, **deployments using the default application.yml see no behavior change**; only deployments that drop this yml or trim the config surface are affected. To restore the fully disabled ledger behavior, set `trunkline.quota.enabled=false` explicitly.

## v0.2.0 — Faster setup and a platform overview (2026-11-30)

### Highlights

- **Model capability profiles**: a built-in baseline for mainstream models ships with the server. Browse profiles in the console and filter by vendor or purpose; deployments can override or extend the baseline through a provider SPI without touching community code.
- **One-click virtual models**: the scenario wizard turns a purpose (for example, customer support) into a model pool and routing rules. Preview the generated configuration, apply it, and use the result for real calls.
- **Platform overview**: a new top-level Overview page brings together platform metrics, 30-day trends, model top-5 and monthly usage rankings by user, department and tenant. Service status and platform health checks moved to the bottom of the page, and the exception card now opens a detail dialog backed by real exception events.
- **Tenant-safe API keys**: platform credentials live in one shared configuration row while tenant ownership stays on each key, so tenant keys no longer disappear after the 60-second cache refresh. Cross-tenant access stays filtered in the application layer.

### Under the hood

- Capability and scenario data are bundled as JSON in the jar; no new business table. The V1 baseline keeps its v0.1.0 checksum, and only `V3__audit_event_type_whitelist.sql` is added as an incremental migration to fix the audit event whitelist.
- Compatibility extensions use default SPI methods; the SPI version remains v3.
- Pre-release checks: 4,883 backend tests passed in the last full run, with frontend type-check, lint and unit tests green.

## v0.1.0 — First public release (2026-11-17)

The first official release of Trunkline. It brings local and cloud models together behind a single gateway, with a ready-to-use management console, security controls, and usage statistics out of the box. Anyone can download an installer, unzip and double-click — no Java or Docker installation required.

### Highlights

- **One gateway for every model**: manage local models (Ollama, vLLM, GPUStack, Xinference, LocalAI) and cloud models in one place, with templates for 13 common providers and custom adapters for any OpenAI-compatible endpoint.
- **More than chat**: besides text generation, support embeddings, reranking, speech, and images.
- **Reliable by design**: automatic failover, per-request retries, rate limiting, and condition-based routing.
- **Secure and controllable**: account plus API-key credentials, role-based permissions, sensitive-data masking, and full call audit trails.
- **Usage at a glance**: per-model token usage, plus visual dashboards for success rate and latency.
- **A console that makes sense**: a three-part interface with light/dark themes and English/Chinese bilingual support.

### Security and privacy

- No built-in default administrator account — create one on first launch through a three-step wizard, avoiding weak default passwords.
- The API accepts a dedicated token header only; unregistered endpoints are denied by default.
- Sensitive content in call records is masked automatically, and the built-in documentation is visible to administrators only.

### User experience

- Ready-to-run installers for Windows, macOS, and Linux, with the runtime bundled — no Java or Docker needed.
- 38 built-in help articles for non-technical users, in English and Chinese; a three-step wizard gets you started.
- Data stays local by default, so you can try it fully offline.

### Changes from the upstream project

This release is forked from the open-source project JAiRouter, with the following Trunkline-specific changes:

- Default database, image name, and documentation branding unified under Trunkline.
- Legacy compatibility and migration logic removed for a simpler configuration.

### Under the hood

- More accurate metering: every call's token usage is fully recorded; unpriced models are flagged separately instead of being counted as zero.
- More robust deployment: a single, checksum-verified database baseline, with more reliable cross-replica event notifications and isolation checks.
- Quality you can count on: all 4,733 backend tests pass, with both frontend and backend covered by continuous integration.
