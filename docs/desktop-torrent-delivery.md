# Desktop torrent delivery — embedded engine and uTorrent

Desktop can deliver torrent streams with an in-process engine (`builtin`, the default) or
with an external uTorrent WebUI client (`utorrent`, optional). The protocol, consent
gating, storage policy and import path are the same for both engines. The embedded engine
removes the need to install, run or configure any external torrent client.

## Quick path

1. Open Settings → Torrents and keep the engine on Built-in (default), or select uTorrent.
2. Confirm the legal warning, then enable the torrent master switch.
3. Grant the per-addon `torrent` consent for each addon whose torrent options should be
   shown.
4. Start a torrent option. The file downloads under NEXO's app data, imports into the
   library with provenance, and then follows the seed policy.

## Engines

| Engine | Setting value | Transport | External app | Default |
|--------|---------------|-----------|--------------|---------|
| Embedded | `builtin` | in-process `librqbit` (pure Rust, Apache-2.0) | none | yes |
| uTorrent | `utorrent` | uTorrent WebUI API | uTorrent running | no |

Every transfer command resolves the active engine from persisted settings
(`torrent.engine`): start, poll, pause, resume, cancel, addon withdrawal, stop-all,
startup reconcile and import retry. Changing settings that affect the embedded engine
restarts it. Switching engines pauses active NEXO transfers on the previous engine (best
effort), shuts the embedded engine down, and reconciles registry rows against the new
engine: a NEXO-started torrent the new engine does not have is marked
`TORRENT_TRANSFER_NOT_IN_CLIENT`, while user-added torrents are never adopted, paused or
removed.

### Embedded engine (`builtin`)

- In-process session started lazily on first use and shut down on app exit.
- Settings are stored as non-secret rows in `app_settings` under the reserved `torrent.`
  prefix:
  - `torrent.builtin.downloadDir` — custom absolute download folder; empty uses
    `<app_data>/torrents`.
  - `torrent.builtin.listenPort` — `0` (default) uses an ephemeral listen port.
  - `torrent.builtin.dht` — `true` by default (needed for torrents without HTTP(S)
    trackers).
  - `torrent.builtin.lsd`, `torrent.builtin.upnp` — `false` by default.
  - `torrent.builtin.seedPolicy` — `stop-after-import` (default) or `keep-seeding`.
  - `torrent.builtin.downloadRateCapBps`, `torrent.builtin.uploadRateCapBps` —
    bytes/second, `0` means unlimited.
- Download storage: `<download_root>/<HASH>/`, where `HASH` is the uppercase 40-hex
  infoHash and `download_root` is the configured folder or `<app_data>/torrents`.
  Session and DHT persistence live under `<app_data>/torrents/session` only.
- Seed policy: `stop-after-import` (default) pauses the torrent after a successful import
  and marks the registry row paused; `keep-seeding` leaves it seeding. Neither policy
  removes a torrent or deletes downloaded data. Only an explicit cancel unloads the
  torrent, and it keeps the files (remove-keep-data).
- File priorities are binary include/exclude; file selection rules (fileIdx,
  fileMustInclude, epub/pdf/cbz preference) and path containment are shared with the
  existing import pipeline.
- Engine failures map to the existing typed codes (`TORRENT_CLIENT_DISK_FULL`,
  `TORRENT_CLIENT_TIMEOUT`, `TORRENT_CLIENT_API_ERROR`,
  `TORRENT_CLIENT_INVALID_CONFIG`, `TORRENT_CLIENT_UNREACHABLE`,
  `TORRENT_INVALID_INPUT`, and import codes) and feed the existing per-addon health
  tracking and poll backoff.

### uTorrent engine (`utorrent`)

Unchanged from the original integration: endpoint defaults to `127.0.0.1:8080/gui/`,
reached over loopback unless the user explicitly opts in to a LAN host; credentials stay
in the OS credential store and never in `app_settings` or DTOs; missing credentials fail
typed (`InvalidConfig`). The webview never calls uTorrent or any local torrent API.

## Consent and legal safeguards (unchanged)

- Torrent delivery is off by default: the master switch starts off, enabling it requires
  the legal acknowledgement, and the per-addon `torrent` consent starts off and is never
  implied by `stream` or `library_meta`.
- The legal warning stays visible in Settings regardless of the selected engine.
- Withdrawing per-addon consent or turning the master switch off removes torrent options
  and pauses or stops active NEXO-started torrents; direct-file and external options are
  unaffected.
- Magnet links are rebuilt in the native backend from validated fields only; the webview
  never fetches a magnet and addon strings are never passed to a torrent client.
- Addon hosts stay under the HTTPS and address guard; torrent delivery never relaxes it.
- Tests never use public swarms: embedded tests use synthetic local torrents and loopback
  peers, and uTorrent tests use a loopback mock server.

## Not covered

- Android has no torrent engine; torrent entries are classified for protocol parity and
  torrent options are omitted.
- Pre-completion streaming, a PEX toggle (the embedded engine exposes DHT, LSD, UPnP,
  listen port and rate caps, but no PEX switch), non-binary file priorities, and other
  external torrent clients are deferred.
- The manual Desktop GUI smoke with a legal public-domain/CC/OS-ISO torrent (task T12 in
  the feature ODD) requires a human running the app.
