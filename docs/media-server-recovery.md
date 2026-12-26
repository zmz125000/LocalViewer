# Media server connection and recovery

Scope covers linked Plex, Emby, Jellyfin and Navidrome. Leave WebDAV and SMB behavior unchanged. Keep the saved source, library keys, bookmarks and playback position stable across URL changes.

## Choosing an address

PlexLink.servers already runs GDM alongside Plex resources. Keep the account's server ID, token and approved HTTPS addresses authoritative. Use matching GDM replies to derive local HTTPS candidates under the server's existing Plex domain. Never send a token to a raw discovery address. Deduplicate by normalized origin and base path. Require valid TLS and a matching machineIdentifier from unauthenticated /identity before first use on each network.

Keep PlexRoutes' parallel probes and 200 ms LAN preference. Use the current healthy route immediately. On failure, race eligible cached alternatives before refreshing resources. Keep failed URLs with a cooldown (15 s, 60 s, then 5 min, reset on success). If all are cooling down, allow one shared refresh and recheck the earliest candidate once. Merge refreshed addresses without clearing failures. Share discovery per profile, server and network. Discard stale results after network or account changes. A 401 allows one shared credential refresh for safe reads. A second 401 requires sign-in. Never treat 403 as a route failure.

## Automatic HTTP access

**Allow implicit HTTP connections** is a single preference under both Advanced and Privacy. It defaults to off. It applies to Emby, Jellyfin and Navidrome. Plex always requires HTTPS.

With the preference off, opening a source from Browse, a pinned source or the explorer source list grants the browser access to local HTTP for that source. Playback started there can continue using the stream instance. Background jobs that load the same source independently, including history covers and sync, do not inherit the grant. Explicit source setup and tests can contact a local HTTP address. A network change clears manual grants and cancels active HTTP calls. Open the source again to reconnect over HTTP.

With the preference on, background requests may use local HTTP. The separate cover and sync settings still apply. HTTP exposes authentication data and media to anyone able to intercept the connection. The app checks the connected socket before sending HTTP requests and rejects public peers and proxies. Local addressing does not establish trust. Use HTTPS on untrusted networks.

Self-hosted servers use ordered fallback. The alternate needs approval in the source editor. Leave the trust switch off to save an inactive alternate. Previously configured alternates need approval before use. Approval is tied to the address pair and account. Test checks the selected addresses without persisting approval.

| Primary | Approved alternate | Automatic requests |
| --- | --- | --- |
| HTTPS | HTTPS | Prefer primary and fall back on transient failure. |
| HTTP | HTTPS | Skip HTTP when the setting is off. |
| HTTPS | HTTP | Only a manual source session can use the HTTP fallback. |
| HTTP | HTTP | Both require the setting or a manual session. |
| Either | Empty or inactive | Apply the same transport restrictions to the primary. |

### Credential boundaries

- Emby and Jellyfin login passwords go only to the selected primary during explicit login. For paired addresses, store the expected server ID obtained from System/Info/Public. Check it without credentials before sending a token to a newly selected root, including return to primary after a network change. Verify the user with the issued token. A mismatch blocks that route. The ID checks configuration consistency and cannot authenticate an HTTP peer.
- Navidrome uses a username, salt and password-derived token. Treat all three as sensitive. Alternate verification needs authentication to compare albums, so approval comes first. Album agreement is a consistency check only, especially for empty libraries. Generate fresh authentication parameters after selecting each destination, including range retries. Never copy a signed query between hosts.
- Build requests from the canonical relative path and allowlisted media parameters. Attach credentials last. Redact query strings, authorization headers, passwords and tokens from errors, logs and notices.

Keep the working alternate for five minutes and renew it during active playback. After that, try the primary on the next independent safe operation. For active playback keep the selected address until failure or session end. Share verification and the first recovery attempt among concurrent requests. Never replay writes or side effects automatically, including progress updates encoded as GET.

## Recovery and timeout targets

Initial values for testing, in seconds. Measure on LAN, cellular, VPN and a sleeping server before tuning.

| Operation | Connect | Response headers | Body |
| --- | ---: | ---: | --- |
| Plex identity | 2 | 3 | 3 total including connect |
| Catalog or metadata read | 4 | 8 | 15 total per attempt |
| Playback or file range | 4 | 8 | 15 idle during playback, 30 idle for bulk reads |
| Explicit login or setup | 5 | 10 | 15 total, no replay |

Header deadlines include DNS, connect and TLS. Cancel the deadline when headers arrive. Keep caller-specified shorter limits. Never impose a short whole-call deadline on a progressing media body. Measure idle time while waiting for network bytes, excluding pauses due to player backpressure. After a network change, reselect for the next request. Allow a secure stream still making progress to finish.

Use one retry owner across WebDavClient.connectionSignal, withTransportRetry and AlternateMediaRoute. Allow at most two authenticated sends per safe operation or buffered range, including token refresh. Limit selection plus headers across attempts to 20 seconds, excluding time spent consuming a successful body. Bound discovery by remaining time. Cancel losing probes and failed bodies. Propagate user cancellation immediately.

1. Record the route and network generation on the response. On DNS/connect failure, reset, header timeout, stalled body, premature EOF or HTTP 502/503/504, mark only that attempt's route unhealthy if still current. A late failure must not evict a newer selection. Count a range as successful only after validation and consumption.
2. With budget remaining, select another eligible address. For a single eligible URL allow one fresh connection on transient transport failure. Stop on TLS or identity errors, malformed responses, invalid ranges, permission errors and other HTTP errors. Respect 429 backoff. Avoid classifying every IOException as a transport failure.
3. Retry an uncommitted buffered range from its original offset. For streamed output resume at the first byte not delivered. Require the same representation, identity encoding, matching total length and a valid 206 Content-Range covering the requested bytes. Use a strong ETag with If-Range when available. Reject changed validators, unexpected 200 on resume and truncated ranges. Without reliable version evidence, reopen at the saved playback time or restart the download safely. Never splice uncertain bytes or resume a transcode by raw offset.
4. On exhaustion report one actionable error with the failed stage and address label. Keep progress and allow manual retry.

## Regression checks

- WebDavEditUi and AlternateMediaRoute should share one destination policy with MediaServer, Navidrome and WebDavClient. Test both URL orders, saved sources, changed hosts, public HTTP, mixed DNS answers, redirects and network changes. Capture requests at both servers and assert zero credentials at unapproved destinations, including during setup.
- Extend PlexRoutesTest with stale GDM, wrong identity, dead LAN, live WAN, cooldown expiry and concurrent network changes. Assert no token reaches an unverified server and no repeated discovery during a failure burst.
- Check that progressing media bodies survive the former 12 s alternate timeout and 120 s range cap. Extend PlaybackResponseHeadersTest with delayed headers, a progressing transfer longer than 120 s, a stalled body and a cancelled seek. Verify byte-for-byte recovery and bounded send counts on both clients.
- Test 401, 403, 429, gateway errors, invalid Content-Range, changed file, missing validators and side-effecting GETs. Record time to first byte, recovery delay, stalls and attempt counts without recording URLs or credentials.

References include [Android cleartext guidance](https://developer.android.com/privacy-and-security/risks/cleartext-communications) and [HTTP If-Range semantics](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.5).
