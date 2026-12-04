# Orqen branding guide

## Name

**Orqen** — capital O, lowercase `rqen`. Never `ORQEN`, `OrqEn` or `Orgen`.

The GitHub organisation is spelled `EnJirad` and the repository is `Orgen`, but the
**product** is always written `Orqen`. Repository paths are a hosting detail; the
brand is the product name.

## Brand assets

Source pack: `.ai/orqen-brand-assets.zip` (kept intact, never modified).
Working copy: [`assets/brand/`](../../assets/brand).

```
assets/brand/
├── svg/     vector masters: mark, wordmark, horizontal/vertical lockups, app icons
├── png/     logo (mark 256–2048, lockups), app-icon (1024, 512 Play Store), social
├── android/ res-ready mipmaps + adaptive XML (already installed in the app)
├── ios/     AppIcon.appiconset + legacy sizes
├── web/     favicons, maskable icons, OG image, site.webmanifest
└── macos/   orqen.icns
```

## Where each asset is used

| Surface | Asset |
| --- | --- |
| Launcher icon | `android/res/mipmap-*dpi/ic_launcher.png`, `ic_launcher_round.png` → installed under `app/src/main/res/` |
| Adaptive icon | `mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_foreground.png` + `ic_launcher_monochrome.png` |
| Adaptive background | `values/ic_launcher_background.xml` (`#141414`) |
| Android 12+ splash | `values-v31/themes.xml`: `windowSplashScreenBackground` + `windowSplashScreenAnimatedIcon` |
| Notification icon | Kept as the existing monochrome glyph (`drawable/ic_notification`); it must be a flat single-colour icon, so the coloured brand mark is not used there |
| README header | `png/logo/orqen-lockup-horizontal-on-dark-1700.png` |
| About screen | App name + version text; the mark is provided by the launcher icon |

## Colour

Straight from the brand pack:

| Token | Hex | Role |
| --- | --- | --- |
| `OrqenInk` / brand dark | `#141414` | Primary dark surface, adaptive icon background, splash |
| Brand light | `#F4F4F1` | Light theme background |
| White | `#FFFFFF` | Light surface |
| `OrqenEmerald` | `#10B981` | Primary accent: actions, focus, selection |
| `OrqenMint` | `#6EE7B7` | Secondary accent: highlights, progress |
| `OrqenTeal` | `#2DD4BF` | Tertiary: charts and secondary emphasis |

Neutral surfaces in the dark theme: background `#0D0F0F`, surface `#141818`,
surface variant `#1C2121`, outline `#2A3131`.

These live in `ui/theme/Theme.kt` as `Orqen*` tokens and are consumed through
`MaterialTheme.colorScheme`. Screens should not hardcode colours.

## Typography and spacing

- System font stack; no bundled fonts, which keeps the APK small and avoids a
  licensing surface.
- Type scale follows Material 3 defaults. Headings stay at or below 24 sp; body is
  14–16 sp; captions 11–12 sp.
- 4 dp spacing grid; 16 dp screen padding; 12 dp card radius; 24 dp for sheets.
- Thai text needs more vertical room than Latin: avoid fixed-height text containers,
  and let labels wrap (see the localization guide).

## Iconography

Material Symbols (the `material-icons-extended` set) only. **No emoji as UI icons.**
Emoji appear only if a user types them into a message.

## Visual direction

Premium, minimal, futuristic — restrained.

**Do**
- One accent colour per screen, used for the single most important action.
- Generous whitespace, flat surfaces, hairline dividers.
- Short, calm transitions (150–200 ms).
- Native icons and clear labels.

**Don't**
- Gradients as backgrounds or heavy shaders.
- More than 5 items in primary navigation.
- Oversized cards or double-nested cards.
- Decorative animation on scroll or on every state change.

## Voice

Direct, technical, calm. Prefer "Provider unreachable" over "Oops! Something went
wrong 😅". Thai copy follows the same register — see
[`docs/localization/THAI_LOCALIZATION.md`](../localization/THAI_LOCALIZATION.md).

## Legacy branding removal

The following were renamed or removed:

| Legacy | Orqen |
| --- | --- |
| `Mobile Harness` (user-facing strings) | `Orqen` |
| `PocketDev*` composables, theme names, preference files, Keystore alias | `Orqen*` |
| `com.jarves.mh` | `com.orqen.harness` |
| `mobile-harness-update.json` | `orqen-update.json` |
| Upstream screenshots in `assets/readme/` | Removed; README uses the brand lockup |

Verification: `grep -ri "mobile harness\|pocketdev" app/src/main/res/` returns
nothing, and the upstream repository URL no longer appears in any runtime download,
update, or user-facing link.

## Trademark note

The brand pack's own README advises running a trademark search (for example with
Thailand's DIP) for "Orqen" and the mark before public launch. That search has **not**
been performed as part of this work.
