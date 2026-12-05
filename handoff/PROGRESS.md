# Progress ledger

Update this at the end of every milestone, and commit it in the same commit as the milestone.

| Milestone | Status | Commit | Notes |
|---|---|---|---|
| M0 One public repo | not started | | |
| M1 New HTTP core | not started | | |
| M2 Visitor web and file features | not started | | |
| M3 Data model and new app UI | not started | | |
| M4 Reach | not started | | |
| M5 Health | not started | | |
| M5b Website hosting | not started | | |
| M6 Release and landing | not started | | |
| M7 Extras (optional) | not started | | |
| M8 Functions (optional) | not started | | |

Use these status values:

- `not started`
- `in progress`
- `done`
- `done with blockers`
- `BLOCKED`

## Blockers

Use one line per blocker, in this format: what it is, what you tried, and what the owner needs to do.

-

## Needs a device

List anything that can only be confirmed on a real phone, with what to check and the expected result.

- Does loopback traffic from cloudflared to the local server need the Nearby devices permission on Android 17? Expected: public routes work with the permission denied. If they don't, the Reach screen should say so.
- Charge-limit inference on a Pixel with "Limit to 80%" and on a Samsung with "Protect battery".
- Standby screen brightness and the drift on an OLED phone.
- Upload resume across a Wi-Fi drop on a real phone, through the public route.
- Does Cloudflare forward the original `Host` header through the tunnel to the single website listener? Expected: `/_ps/health` echoes the public hostname.
- Does the free-plan Cache Rule make HTML cacheable (`CF-Cache-Status: HIT` on the second request), or is the Page Rule fallback needed?
- What does Cloudflare serve for a cached website while the tunnel is down (error 1033 or stale content)?

## Decisions taken without the owner

Record any choice you made where this handoff left room, for example a theme name fallback or which Cloudflare token link format you used.

-

## Owner decisions still open

- Register `io.github.tanzir71.pocketserver` for Android developer verification ($25 and government ID) before the January 2027 global rollout, or rely on ADB and the 24-hour advanced flow.
- Keep the name "Pocket Server", which is also used by other Wi-Fi file-server apps on Google Play, or change the display name.
- Keep or drop the "Quick address" feature, which Cloudflare describes as being for testing.
- Licence: Apache-2.0 unless the owner says otherwise.
