# Pocket Server 2: handoff for Gemini Neon

You are building Pocket Server 2 with no help from the owner. The owner does not review work between milestones. Everything you need is in this folder and in the Figma file. If something here conflicts with the Figma file, this folder wins, because some Figma copy is illustrative.

Figma file: https://www.figma.com/design/aCSkmAjz8NFgcckzAQG1MY/Pocket-Server

## What Pocket Server is

Pocket Server is an Android app that turns a spare phone into a small, always-on server that does three jobs:

- **Website**: hosts a site on the owner's own domain, with releases, rollback, deploys from any device, and contact forms stored in SQLite on the phone.
- **Folder**: visitors browse, stream and download.
- **Drop box**: visitors can only upload.

Lead with all three everywhere: the landing page, the README and the app. Photo sharing is one example, not the headline.

Each share has a reach:

- **This Wi-Fi**: the local network.
- **My devices**: Tailscale.
- **Anyone with the link**: Cloudflare, either the owner's domain or a temporary quick address.

Each share also gets a **pass**: a card with a QR code, the address and the password.

Version 1.1 exists and works. Version 2 keeps the same package name and signing key, so it installs as an update over 1.1.

## Where you are

You are on the owner's **Windows PC**, in `D:\claude-upgrade-26\pocket-server`. Run every command in **Git Bash**. This handoff sits in `handoff/` there, next to local clones of the two current repos. `02-repo-consolidation.md` explains the layout.

## Read in this order

| File | What it covers |
|---|---|
| `01-current-state.md` | What exists today in both repos, with the defects to fix |
| `02-repo-consolidation.md` | Milestone 0: merge both repos into one public repo |
| `03-product-spec.md` | Concepts, every screen, every state, all copy |
| `04-design-system.md` | Tokens, type, icons, components and visual rules |
| `05-server-spec.md` | The HTTP server rewrite: routes, auth, Range, uploads, zip |
| `06-android-spec.md` | App architecture, data model, service, battery guard |
| `07-landing-spec.md` | The GitHub Pages site in `/docs` |
| `08-milestones.md` | Ordered milestones with acceptance checks |
| `09-website-hosting.md` | The Website job: host-routed public listener, releases, deploy routes, serving rules, forms in SQLite, Cloudflare cache and purge |
| `PROGRESS.md` | Your ledger. Update it at the end of every milestone |

## Hard rules

1. **You own the repo from the command line.** Milestone 0 creates `tanzir71/pocket-server` with `gh repo create --source . --push`. After that, commit directly to `main` with `git` and push with the `gh` login. No branches, no pull requests, and no force-push to `main`.
2. **Work in milestones.** Finish each milestone in `08-milestones.md` in order. End each one by updating `PROGRESS.md` and running `scripts/ship-milestone.sh M<n> "<title>"`. The script runs the checks, commits, tags `m<n>`, pushes, and confirms that GitHub has the commit. Never push a milestone whose checks fail.
3. **No GitHub Actions.** Do not add any file under `.github/workflows/`. The old Pages workflow is not carried over in milestone 0. Build releases locally and upload them with `gh release`.
4. **No testing that needs the owner.** Every check must run unattended: Gradle builds, JVM unit tests, lint, `curl` against a server you start yourself, and static checks. Do not ask for a device, a screenshot or a sign-in. If a feature can only be verified on a real phone, write the code, cover the logic with JVM tests, and list it under "Needs a device" in `PROGRESS.md`.
5. **Never create a new signing key.** Release APKs must be signed with the existing key so they install over 1.1. If the key is not available, build debug and unsigned release APKs, mark the release step BLOCKED in `PROGRESS.md`, and continue with the other work. Details are in `02-repo-consolidation.md`.
6. **Never commit secrets.** That includes keystores, `keystore.properties`, Cloudflare tokens, and any `.env` file. Run the secret scan in milestone 0 before the repo is made public.
7. **Never overwrite or delete the owner's files on their phone.** The server must never overwrite an existing file on upload. Delete and rename stay behind a per-share setting that is off by default.
8. **Keep the stack.** Use Java 17, Android Views, and Material Components 1.14 with its Expressive theme. Do not migrate to Kotlin or Compose. The reasons are in `06-android-spec.md`.
9. **Keep it small.** A per-ABI release APK should stay under 15 MB. Add a dependency only if this folder names it.
10. **When blocked, write it down and move on.** Record the blocker in `PROGRESS.md` with what you tried. Skip only the blocked task and continue with the rest of the milestone.

## Owner decisions already made

- **One public repo:** a fresh public `tanzir71/pocket-server` holds the app source, the landing page, the releases and this handoff. Its history is small and new.
  - The old site repo is renamed to `pocket-server-site-legacy`.
  - Both old repos are archived and kept private, so their history survives.
  - Nothing is deleted.
- **Licence:** Apache-2.0 for Pocket Server's own code, which matches `cloudflared`'s licence. The owner can change this before milestone 0 starts.
- **Name:** keep the name "Pocket Server" and the package `io.github.tanzir71.pocketserver`.
- **Website hosting scope:**
  - Static sites with releases, plus built-in forms in SQLite.
  - Optional later: Workers-style JavaScript functions on QuickJS-ng.
  - No PHP, Node or MySQL, and no builds on the phone.
- **Distribution:**
  - GitHub Releases with per-ABI APKs.
  - An Obtainium badge on the site.
  - An IzzyOnDroid submission later.
  - No Google Play.

## Owner decisions still open

These don't block you. Do not act on them. They are listed so the owner sees them in `PROGRESS.md`.

- **Developer verification.** From January 2027, Google begins requiring developer verification for apps installed from any source on certified devices. To keep one-tap installs working, the owner needs to register the package name and signing certificate with a $25 account and government ID. Without that, users need ADB or a one-time 24-hour wait.
- **Name clash.** At least two Wi-Fi file-server apps on Google Play are also called "Pocket Server". This matters only if the app ever goes to Play, or if search confusion becomes a problem. If the name changes, change only the display name. The package name can stay.
- **Quick address wording.** Cloudflare describes Quick Tunnels as being for testing and development. The app labels them "For testing" and limits them to one share. The owner may decide to remove the feature.
