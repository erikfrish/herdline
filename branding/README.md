# Herdline brand

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="crook/banner-dark.svg">
  <img alt="Herdline: a shepherd's crook with a terminal prompt under its hook" src="crook/banner-light.svg">
</picture>

The Herdline mark is a shepherd's crook drawn as one round-capped line, with a
`>_` terminal prompt under its hook. The crook stands for leading a herd of
coding agents. It uses the app's own colours: teal for the crook, brass for the
prompt, on the app's slate or light page. The app's launcher icons, splash and
notification icon all use this mark, drawn from the same two paths.

![Brand kit overview](crook/preview.png)

The overview is a set of design renders (rsvg), not screenshots from a
device.

## Geometry

On the 108-unit adaptive icon grid, both paths have round caps and joins:

- Crook: `M42,80 V44 A12,12 0 0 1 66,44 V49`, stroke 7.
- Prompt: `M52,58 L60,64 L52,70 M64,70 H72`, stroke 5.

The whole mark spans x 38.5–74.5, y 28.5–83.5, inside the 66 dp keyline
circle (centre 54,54, radius 33), so every launcher mask shows the same mark.

## Colours

| Role | Dark (Default icon) | Light (Mono icon) |
|---|---|---|
| Tile or page | `#1B2230` tile, `#0C1017` page | `#F2F4F7` |
| Crook | `#7FD6D2` | `#00696A` |
| Prompt | `#F2B84B` | `#8A5A00` |
| Name | `#E3E6EB` | `#161B22` |

These are the app's own colours (TealLight / Teal 40, BrassLight / Brass 40,
Slate and the page backgrounds). One-colour uses: `#161B22` on light, or white
on black.

The launcher picker also includes the Ember (orange/charcoal), Signal
(orange/black), Pasture (green/cream), Meadow (mint/ink) and Dusk
(violet/stone) colourways. They reuse the same geometry with their own colours,
with no raster generation or effects.

## Files

| File | Use |
|---|---|
| [`crook/symbol.svg`](crook/symbol.svg), [`symbol-dark.svg`](crook/symbol-dark.svg), [`symbol-mono.svg`](crook/symbol-mono.svg) | the mark on the 108-unit adaptive icon grid, transparent: for light backgrounds, dark backgrounds, one colour |
| [`crook/herdline-light.svg`](crook/herdline-light.svg), [`herdline-dark.svg`](crook/herdline-dark.svg), [`herdline-light-transparent.svg`](crook/herdline-light-transparent.svg) | lockup: mark and name |
| [`crook/herdline-mono-black.svg`](crook/herdline-mono-black.svg), [`herdline-mono-white.svg`](crook/herdline-mono-white.svg) | one-colour lockup |
| [`crook/banner-light.svg`](crook/banner-light.svg), [`banner-dark.svg`](crook/banner-dark.svg) | README banner, 1280 × 320 |
| [`crook/social-preview.png`](crook/social-preview.png) | GitHub social preview, 1280 × 640 |
| [`crook/icon-512.png`](crook/icon-512.png), [`feature-graphic.png`](crook/feature-graphic.png) | store icon 512 × 512 (the Default tile), feature graphic 1024 × 500 |

The app resources live in `app/src/main/res`:

- `values/launcher_glyph.xml` holds the two path strings.
- `values/colors.xml` holds the default launcher colours; `values/colors_launcher_variants.xml` holds the other colourways.
- `drawable/ic_launcher_glyph*.xml` are the launcher foregrounds; `ic_launcher_glyph_light.xml` is the white one-colour form for Contrast and the themed (monochrome) layer.
- `mipmap-anydpi/ic_launcher*.xml` contains the adaptive Default, Mono, Contrast, Ember, Signal, Pasture, Meadow and Dusk icons.
- `drawable/ic_notification.xml` is the notification icon: the same strokes, cropped to the mark.
- The Android 12+ splash is set in `values{,-night}-v31/themes.xml`: the Default foreground on its slate tile, over the first screen's page colour.

The QA build (`app/src/qa/res`) is named "Herdline QA" and adds a coral dot to
every launcher icon, so it never passes for the release app.

## Icon identity in the app

The icon a person picks in Settings › Appearance is the app's identity on
the launcher entry (`IconVariants.apply`), the Recents task icon
(`MainActivity` supplies the selected resource on Android 13+, or the cached
bitmap before that) and in-app logos. `IconVariants.icon`/`currentIcon` draw
the adaptive art once and cache it.
Some launchers cache an existing Recents task: close that app card and reopen
it from its selected launcher entry to refresh the cached icon. Recognition-critical
semantic glyphs — terminal status glyphs,
badges, navigation icons, the notification small icon the status bar tints —
stay the mark's one-colour form or their own symbols, never the variant tile.

The installed package icon does not follow the pick: it is fixed at install
time from the manifest (`<application android:icon/roundIcon>`), and the
platform has no API to change it at runtime. It is the neutral Mono
(`@mipmap/ic_launcher_mono`), so Android Settings › App info, other system
package views and every notification card (the system or Samsung app icon;
Herdline adds no large icon) show one fixed, neutral identity. Each launcher
activity-alias, Default (`@mipmap/ic_launcher`) included, names its own
icon explicitly, so the launcher choice is independent of the package icon.
The Android 12+ splash follows the in-app Light/Dark choice (the app sets the
system's night mode for itself), and is otherwise static.

## Rules

- **Safe zone:** keep the whole mark inside the 66 dp keyline circle; nothing
  runs off the tile.
- **Keep the mark as it is:** two strokes, crook 7 and prompt 5 on the 108
  grid, round caps and joins; don't close the hook into a ring or fill the
  strokes.
- **No effects:** don't add shadows, gradients or glow.
- **Colour pairs:** use the dark set on dark tiles and pages, and the light set
  on light ones; never mix the two.
- **Lockup:** the name is set in Fira Sans Medium and the tagline in Fira Sans
  Regular, both converted to outlines in the SVGs. Minimum lockup height is 24 dp.

## Provenance and licence

The mark is drawn geometry: two stroked paths on the adaptive icon grid,
replacing an earlier traced crook. The text is outlined glyphs of Fira Sans
(SIL Open Font License 1.1). No font file is distributed. No third-party
artwork was used. Geometry copyright (c) 2026 erikfrish, Apache-2.0.

## Earlier explorations

[`concepts/`](concepts) holds earlier directions that were not chosen:

- [A — Lead line](concepts/a-lead-line.svg)
- [B — Pane bubble](concepts/b-pane-bubble.svg)
- [C — Converge](concepts/c-converge.svg)

They also include a [generated reference for C](concepts/c-converge-generated.png).
They are design history only, not app assets.
