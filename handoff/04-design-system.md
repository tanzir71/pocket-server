# 04: Design system

The source of truth is the Figma page "Foundations": variables, text styles, icons and components. This file mirrors them for Android XML and for the visitor-web CSS.

## Idea

Pocket Server treats a phone like a small appliance. Its signature element is the **pass**: like the label on the back of a router, it carries the QR code, the address and the password. The pass is the one bold element in the design. Everything around it stays quiet.

## Colour tokens

These are Figma collection `PS Color`, with Light and Dark modes.

| Token | Light | Dark | Use |
|---|---|---|---|
| `bg` | `#EDF0EE` | `#0E1311` | screen background |
| `surface` | `#FFFFFF` | `#161D1A` | lists, cards, sheets |
| `surface-sunken` | `#E2E7E4` | `#1D2622` | tiles, segmented track, address rows |
| `line` | `#CBD3CF` | `#2A3631` | borders, dividers |
| `ink` | `#1B211F` | `#E6ECE9` | primary text and icons |
| `ink-muted` | `#5C6863` | `#9DAAA4` | secondary text |
| `primary` | `#1E5A48` | `#7FD6B0` | primary buttons, selection, links |
| `on-primary` | `#FFFFFF` | `#08231A` | text on primary |
| `primary-soft` | `#D6E7DF` | `#1F3A30` | selected choice, nav indicator, tags |
| `lamp` | `#2FD18B` | `#2FD18B` | **only** the Live LED (and its 28% halo) |
| `amber` | `#8A5A12` | `#F0B357` | warnings: heat, battery, media note |
| `amber-soft` | `#F6E7CF` | `#3A2C14` | warning backgrounds |
| `brick` | `#B8432F` | `#F08A75` | errors, destructive actions |
| `pass` | `#1E5A48` | `#1E5A48` | pass card background, in both modes |
| `on-pass` | `#F2F7F4` | `#F2F7F4` | text on the pass and on standby |
| `standby` | `#000000` | `#000000` | standby screen; true black for OLED |

Android: put these in `res/values/colors.xml` and `res/values-night/colors.xml` under the same names (`ps_bg`, `ps_surface`, and so on). Map them to Material roles in the theme:

| Material role | Token |
|---|---|
| `colorPrimary` | `primary` |
| `colorOnPrimary` | `on-primary` |
| `colorPrimaryContainer` | `primary-soft` |
| `colorSurface` | `surface` |
| `android:colorBackground` | `bg` |
| `colorOutline` | `line` |
| `colorError` | `brick` |

Base the theme on `Theme.Material3Expressive.DayNight.NoActionBar` from MDC 1.14. If that name isn't present in 1.14.0, use `Theme.Material3.DayNight.NoActionBar` and record it in `PROGRESS.md`.

Web: use CSS custom properties with the same names (`--ps-bg`, …), with dark values under `@media (prefers-color-scheme: dark)`.

## Type

The type should feel quiet and premium: regular and medium weights only, modest sizes, and slightly tight tracking on large text. Hierarchy comes from size, colour (ink against ink-muted) and space, not from weight. Nothing in the UI is bolder than Medium.

Two families, both SIL OFL, bundled with the app and the site:

- **Archivo** for all interface text. Use only Light (the standby clock), Regular and Medium.
- **JetBrains Mono** only for things people read character by character: addresses, passwords, checksums and tokens. Use Regular and Medium. It is never used for labels.

| Style | Family / weight | Size / line height | Tracking |
|---|---|---|---|
| Landing/Hero | Archivo Regular | 60/64 (mobile 38/42) | −3% |
| Landing/H2 | Archivo Regular | 36/42 (mobile 28/34) | −2% |
| Landing/Lead | Archivo Regular | 18/28 (mobile 17/26) | −0.5% |
| Landing/Title | Archivo Medium | 18/24 | −0.5% |
| Landing/Body | Archivo Regular | 17/27 (mobile 16/25) | −0.2% |
| App/Display | Archivo Regular | 28/34 | −1.5% |
| App/Title L | Archivo Medium | 20/26 | −0.5% |
| App/Title M | Archivo Medium | 16/22 | −0.3% |
| App/Body | Archivo Regular | 15/22 | 0 |
| App/Body S | Archivo Regular | 13/19 | 0 |
| App/Label | Archivo Medium | 13/18 | 0 |
| App/Button | Archivo Medium | 14/20 | 0 |
| App/Caption | Archivo Regular | 12/16 | +1% |
| Code/Address | JetBrains Mono Regular | 13/20 | 0 |
| Code/Address L | JetBrains Mono Regular | 16/24 | 0 |
| Code/Secret | JetBrains Mono Medium | 18/26 | +6% |
| Clock (standby only) | Archivo Light | 56/60 in the app, 48/52 in the landing mock-up | −2% |

Landing styles are used only on the landing page. The visitor web pages use the App styles.

Android:
- Put the TTFs in `res/font/`: `archivo_light.ttf`, `archivo_regular.ttf`, `archivo_medium.ttf`, `jetbrains_mono_regular.ttf` and `jetbrains_mono_medium.ttf`.
- Define a `TextAppearance.PS.*` for each style.
- Never set `android:textStyle="bold"`. Use the Medium font file for emphasis instead.

Web:
- Self-host woff2 files in `docs/fonts/` for the landing site and in `/_ps/static/fonts/` for visitor pages.
- Subset them to Latin and use `font-display: swap`.
- Use `font-weight` 300, 400 and 500 only.
- There are no external font requests anywhere.

## Spacing, radii, elevation

- **Spacing scale:** 4, 8, 12, 16, 20, 24, 32, 48, 64, 96.
- **Screen padding:** 24 dp horizontal.
- **Section gaps:** 16–24.
- **Radii:**

  | Token | Value | Used for |
  |---|---|---|
  | `sm` | 8 | tags, segmented options, small tiles |
  | `md` | 14 | buttons, fields, address rows, choice rows, notes |
  | `lg` | 22 | lists, cards, the pass, reach strip |
  | `full` | 999 | switches, chips, LEDs, nav indicator |
  | sheet | 28 | top corners of bottom sheets |

- **Elevation** is used only on:
  - the floating "New share" button: shadow 0/6/18, colour `#0F241C` at 22%;
  - the web selection bar: 0/10/30 at 25%;
  - the pass on the landing page.

  Lists and cards use a 1 dp `line` border, not a shadow.

## Icons

Icons are Lucide-style outlines: 24 grid, 1.75 stroke, round caps and joins. The Figma component names are `icon/<name>`. There are 40 of them:

folder, inbox, website, wifi, devices, globe, copy, qr, battery, thermometer, chevron-right, plus, link, clock, sliders, pause, upload, download, search, lock, more, activity, x, check, arrow-left, shield, grid, list, image, video, file, moon, archive, trash, server, phone, key, refresh, zap, agent.

- **Android:** export as vector drawables (`ic_<name>.xml`) with `strokeColor="?attr/colorOnSurface"`, and tint per use.
- **Web:** use one inline SVG sprite at `/_ps/static/icons.svg`.
- **Licence:** Lucide is ISC; credit it in `THIRD_PARTY_NOTICES.md`.

## Components (Figma → Android)

| Figma component | Node | Android implementation |
|---|---|---|
| Button (Primary / Secondary / Quiet) | `5:17` | `MaterialButton` styles `Widget.PS.Button.Primary` (filled), `.Secondary` (outlined, surface fill, 1 dp line stroke), `.Quiet` (text). Height 48, radius 14, icon 20, icon padding 8 |
| Status LED (Live / Idle / Warn / Error) | `5:27` | Custom `StatusLedView`: 8 dp dot, plus a 16 dp halo at 28% for Live only. Colours: lamp / ink-muted / amber / brick |
| Switch | `5:32` | `MaterialSwitch` tinted to the tokens |
| Tag (Neutral / Primary / Amber) | `5:39` | `TextView` with a rounded 8 dp background; Caption style |
| Share row | `6:8` | `item_share.xml`: 44 dp sunken kind tile (radius 14) with a 22 dp icon, name (Title M) and meta (Body S muted) truncated with an ellipsis, LED, chevron. Padding 16/14. Divider between rows |
| Address row | `6:20` | `item_address.xml`: sunken background, route icon, route label (Caption), address (Code/Address), copy icon button (48 dp touch target) |
| Toggle row | `6:32` | `item_toggle.xml`: title (Body), helper (Body S muted) and `MaterialSwitch` |
| Field | `6:38` | `TextInputLayout`, outlined, radius 14, 1.5 dp line stroke, label above (Label style, not floating), helper (Caption) |
| Choice row (Selected true/false) | `6:62` | `item_choice.xml`: card radius 14; selected = primary-soft fill and 2 dp primary stroke; unselected = surface and a 1 dp line. Icon 24, title (Title M), description (Body S), radio at the end. The whole row is the touch target |
| App bar | `6:63` | `MaterialToolbar`, 64 dp, title Title L, back and overflow |
| Nav bar (Shares / Reach / Health) | `6:74`, `6:92`, `6:110` | `BottomNavigationView`, 80 dp, active indicator 56×32 primary-soft pill, labels always visible |
| Web/Button (Primary / Secondary / Quiet) | `21:65`, `21:71`, `21:77` | Visitor web and landing only: 36 px high, radius 8, App/Button, 16 px icon, 14 px side padding (10 for Quiet). Quiet is ink text, not primary |
| Web/Checkbox | `21:84`, `21:87` | 16 px, radius 4, 1.25 px line border; checked state has a primary fill and a white 12 px check |
| Web/File row | `21:89`, `21:97` | Visitor table row (see W1 in `03-product-spec.md`) |
| Pass | `6:129` | `PassView` (custom `ViewGroup` from `view_pass.xml`), radius 22, pass background, QR on a white 10 dp-padded tile. Rendered to a bitmap for sharing and printing. Properties: Name, Summary, Address, Password, State, Instructions, and Has password. With Has password off, the password block is hidden; open websites use this |

## Visitor web specifics

| Item | Value |
|---|---|
| Page | `surface` (white in light mode) |
| Text style | Web/Row: Archivo Regular 14/20 for table cells and inline meta |
| Radii | 8 for controls and inputs, 6 for toggle squares, 4 for thumbnails and checkboxes |
| Control heights | 36 px on desktop, 44 px for primary form controls on mobile |
| Structure | Hairline dividers (`line`) instead of cards. No shadows, except the floating upload panel (0/8/24 at 10%) |
| Viewer | Uses the dark token values, whatever the visitor's theme |

## Visual rules (must follow)

1. **Nothing heavier than Medium.** No SemiBold, Bold or ExtraBold, in the app or on the web.
2. **The lamp green appears only in LEDs.** It is never used for buttons, text or charts.
3. **No italics anywhere.** This is the owner's standing rule.
4. **No ALL-CAPS labels**, and no tracked-out eyebrow text above headings.
5. **Joining text.** Do not join meta strings with middle dots ("A · B · C"). Use a sentence or a comma instead, for example "My devices. 3 new files today".
6. **No arrows** appended to button or link text.
7. **Mono only where it is needed:** addresses, passwords, hashes and tokens. Never for labels.
8. **One primary button per screen.** Floating "New share" counts as the primary on the Shares tab.
9. **Numbered markers only for real sequences.** That means the domain set-up steps and the landing install steps.
10. **Do not overuse any element.** Don't make every block a card. Lists sit in one bordered surface with dividers. The pass is the only coloured card.
11. **Accessibility:**
    - Touch targets are at least 48 dp.
    - Text contrast is at least 4.5:1. `ink-muted` on `bg` passes; check new pairs.
    - Every icon-only button has a `contentDescription`.
    - Font scaling up to 200% must not clip. Rows grow in height.
    - Respect "remove animations". The standby drift becomes a jump with no fade.
