# CodBi Guardian — Protection Suite (captcha as one module)

**Status:** Planning (no implementation yet)
**Relation to other plans:** [`plans/codbi-anti-bot-protection-plan.md`](codbi-anti-bot-protection-plan.md:1) defines scope resolution,
form switch, token verification and the workflow node. This document defines the *additional, non-captcha*
protection modules and the resulting config-page layout.

---

## 1. Principle

Captcha is no longer the gate; it becomes one optional **challenge module**. All other protection is
server-side, provider-independent and runs in the existing pre-process hook
(`GuardianFormValidation.check()`), records into the existing failure log and alerts through the existing
alert policy. A submission is judged by an ordered module pipeline and a risk merge, not by a single token.

Pipeline:

```
GuardianRequestContext  →  [module 1 … module n]  →  risk merge  →  decision
                                                                      ├─ ALLOW
                                                                      ├─ CHALLENGE (captcha)
                                                                      ├─ BLOCK
                                                                      └─ SHADOW (store, no mail/workflow)
```

Module SPI:

```kotlin
interface GuardianProtectionModule {
  val name: String
  val weight: Int
  fun isEnabled(settings: GuardianSettings, scope: CodbiFormProtectionScope): Boolean
  fun evaluate(ctx: GuardianRequestContext): ModuleVerdict
}

sealed interface ModuleVerdict {
  data object Allow : ModuleVerdict
  data class Score(val points: Int, val reason: String) : ModuleVerdict
  data class Challenge(val reason: String) : ModuleVerdict
  data class Block(val reason: String) : ModuleVerdict
}
```

---

## 2. Modules

### 2.1 Passive / zero friction

| Module | Purpose | Notes |
|---|---|---|
| Honeypot | Cheap signal for naive form fillers | Auxiliary evidence only — see §3 |
| Timing trap | Detects instant POSTs and stale replays | Signed render timestamp (HMAC), min/max age |
| Signed nonce (anti-replay) | Rejects direct POSTs, replayed and cross-form submissions | Single-use, bound to form + session + expiry |
| Payload fingerprint | Double-submit floods, identical sprayed payloads | Hash of normalized payload + form, dedupe window |
| Origin / Referer / Sec-Fetch-Site | Off-site and scripted POSTs | No user impact |

### 2.2 Rate limiting

Durable sliding windows per IP / IP+form / session / recipient address / email domain, stored in a table
with a GC job (survives restart, cluster-safe). Progressive response: allow → add latency → challenge →
block → temporary lockout. Separate low-and-slow daily quota. Mail-bomb defense per recipient.

### 2.3 Identity and content

Disposable-email blocklist (+ optional MX check), role-address block, link/URL reputation and content
scoring (URL count, keywords, invisible Unicode, mixed-script homoglyphs), cross-form duplicate content,
AI advisory score (score only, never a gate).

### 2.4 Uploads

Magic-byte vs. declared MIME, double extension, macro-enabled Office / SVG / HTML policy, image dimension
caps, zip-ratio check, optional ClamAV/ICAP hook with quarantine state.

### 2.5 Trust and lists

Trusted-device cookie (signed, revocable, skips friction), allow/deny lists (CIDR, ASN, country, UA glob)
per form and mandant, verified-crawler path (reverse DNS + forward confirm), trust decay per IP/ASN.

### 2.6 Endpoint and payload hardening

Origin/CSRF/session checks on the plugin's own servlets and the AI proxy, request size/depth caps,
HTTP parameter pollution detection, per-module fail-open vs. fail-closed policy plus a maintenance
bypass token.

---

## 3. Honeypot — honest assessment

Useful, but only as **one weak signal among several**, never as the sole gate.

What it really buys:

- Catches the cheapest tier: naive `requests`/curl scripts and low-effort scrapers that POST all form
  fields blindly. This tier is common on public contact forms.
- Essentially free: one hidden input, no third party, no latency, no user interaction.

What it does not buy:

- Modern bot frameworks and headless browsers fill only *visible* fields; a pure honeypot is skipped
  by anything that parses the DOM or uses a real browser.
- Accessibility and autofill risk: hidden fields can be filled by password managers and browser
  autofill in rare cases, and any field rendered off-screen can be announced by some screen readers.
  This must be mitigated (see rules below), otherwise the "protection" becomes an accessibility bug.
- It is trivially fingerprintable: a determined attacker reads the form once and stops filling the
  decoy.

Implementation rules to keep it safe and useful:

1. Randomized decoy names per render (never `website` / `honeypot`).
2. `aria-hidden="true"`, `tabindex="-1"`, `autocomplete="off"`, positioned off-screen — not `type="hidden"`
   (bots that only skip `type=hidden` should still fill it).
3. Never hard-block on honeypot alone: emit `Score(large)` so a single false positive cannot destroy a
   real submission; combine with the timing trap for a hard decision.
4. Log the trigger as its own event reason so operators can see whether it fires at all — if it never
   fires on a form that is clearly being spammed, it is not doing anything and can be switched off.

Verdict: worth shipping inside the passive bundle (Phase 1) because the cost is near zero, but the
protection value comes from the *bundle* (honeypot + timing + nonce + fingerprint + rate limiting), not
from the honeypot itself.

---

## 4. Guardian config page layout (agreed)

Top to bottom:

1. Existing header row (title + CodBi logo, animations unchanged).
2. Scope hint, 1em below the header.
3. Master checkbox (darkorange border) — settings only apply when checked; all inputs except the
   checkbox are disabled while unchecked.
4. Alert threshold / window.
5. **Mail settings — own foldable section** (`<details>`-style summary "Benachrichtigung / E-Mail"),
   **collapsed by default**: recipients, subject, body (TinyMCE). Collapsed state must survive the
   post-save redirect (restore via a query/anchor flag or `localStorage`), and the section header must
   show whether mail alerting is active so a collapsed section does not hide a broken configuration.
6. **Dashboard counters — below the mail settings**: blocks per module, top offending IP/ASN,
   block-rate spike, duplicate rate. Read-only, therefore *not* disabled by the master checkbox;
   shows an explanatory hint when the event table is still empty.
7. Save / Cancel actions last.

Constraints:

- Dashboard rendering must not query the event table on every keystroke; load it once at page render
  (server-side, bounded time window) and keep it read-only — no client polling.
- Counters are aggregate only (no raw payloads, no plain IPs unless the IP-pseudonymisation option is
  off), so the page stays DSGVO-friendly.
- Keep the existing stagger animation indices after re-ordering; the foldable mail section gets one
  index, the dashboard block gets one index.

---

## 5. Phases

| Phase | Content |
|---|---|
| 1 | Honeypot, timing trap, signed nonce + replay detection, payload fingerprint, origin/referer check |
| 2 | Durable rate limiting, progressive throttle/lockout, per-form + per-mandant limits, unified event log, dashboard counters + foldable mail section |
| 3 | Disposable email, content/link scoring, allow/deny lists, trusted-device cookie, fail-open/closed policy |
| 4 | Upload validation + AV hook, GeoIP/ASN, crawler verification, AI advisory scoring, anomaly alerting |
