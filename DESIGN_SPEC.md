# VibeGauge — Android widget redline spec (v2.56)

Exact current-state dimensions and tokens, pulled directly from source
(`UsageGaugeWidget.kt`, `RingRenderer.kt`, `Format.kt`, and the tile/card
drawables). Use this alongside a screenshot of the live widget as the
"current state" reference when briefing a design model — it removes all
screen-measurement guesswork.

Pair with `DESIGN_PROMPT.md` for the creative brief / constraints; this file
is the measured ground truth to attach with it.

---

## 1. Providers shown

Claude, Codex (OpenAI/ChatGPT), **Droid** (Factory, incl. a "Droid Core"
fallback state), DeepSeek. Claude/Codex/Droid each show a 5-hour ring +
weekly bar; DeepSeek shows an account balance instead.

## 2. Rendering constraints (why dimensions are odd)

Jetpack Glance / RemoteViews — no live Canvas/Compose drawing on the
widget surface. Rings and the weekly bar are **pre-rendered to a Bitmap**
(`RingRenderer.kt`) and shown via `Image`; everything else (chips, text,
tile backgrounds) is composed from Row/Column/Box + `background(drawable)`.
Widget cells are also **snapped to one of a fixed set of buckets** at
render time (not free-form resizing) — see §7.

---

## 3. Outer card — WIDE bucket (300×140dp, the "cover screen" look)

| Property | Value |
|---|---|
| Size | 300dp × 140dp (fixed bucket) |
| Corner radius | 28dp |
| Border | 1dp, `#24FFFFFF` (white ~14%) |
| Fill | linear gradient, 270°, `#D814151A` → `#B80D0E11` |
| Outer padding | 14dp left/right (`sidePad`), 6dp top/bottom (`outerPad`) |

## 4. Header row (inside card, above the 3 tiles)

| Property | Value |
|---|---|
| "AI USAGE" tag | 9sp bold, muted color |
| Timestamp / spinner slot | 16dp fixed height, right-aligned |
| Page-dot pill padding | 16dp horizontal, 2dp vertical |
| Spacer below header | 4dp |

## 5. Provider tile (one of 3, in a Row)

| Property | Value |
|---|---|
| Gap between tiles (`colPad`) | 5dp |
| Inner width (derived) | `(300 − 2×14 − 2×5) / 3 − 2×4` ≈ **79dp** |
| Corner radius | 14dp |
| Border | 1dp, brand color @ ~18% alpha (e.g. `#2ED97757` Claude) |
| Fill | brand color @ ~10% alpha (e.g. `#1AD97757` Claude) |
| Inner padding | 4dp left/right, 2dp top, 2dp bottom |

## 6. Ring (hero element, dead-center in tile)

| Property | Value |
|---|---|
| Diameter | **76dp** (fixed for this bucket — do not change) |
| Stroke width | 10% of diameter = 7.6dp |
| Edge inset (bitmap padding) | `stroke/2 + 6%` ≈ 8.36dp |
| Sweep | 270°, starts at 135°, 90° gap at bottom |
| Cap | round |
| Track color | brand hue, low alpha (`brandTrack`) |
| Fill glow | shadow blur = stroke×0.55, y-offset = stroke×0.12, ~33% alpha |
| Threshold dots | at 70% / 90% on track, radius = stroke×0.20 |
| In-ring number | 29% of diameter ≈ 22sp, bold |
| "%" suffix | 40% of number size ≈ 9sp |
| "5-HOUR" tag | 6.5% of diameter ≈ 5sp (floor 6sp) |
| Reset-time label | 7.2% of diameter ≈ 5.5sp (floor 6sp), bold, full-opacity |

## 7. Chip (provider icon badge)

| Property | Value |
|---|---|
| Chip size | 16dp (3-tile view) |
| Glyph size | 10dp |
| Position | top-center, 6dp inset from tile top edge |

## 8. Weekly row + bar (pinned to tile bottom)

| Property | Value |
|---|---|
| Bottom inset | 6dp from tile bottom edge |
| Bar height | 4dp (compact/tight mode) |
| Bar horizontal inset | 4dp from tile edges |
| Bar corner radius | fully rounded (radius = height / 2) |
| Bar fill glow | shadow blur = height×0.35, ~33% alpha |
| Text row font size | 7sp (bar width < 70dp) or 8sp |
| Text hierarchy | label + reset = muted color; percent = full-opacity bold |

## 9. Small / single-card layout (≈2×2 cell, one provider + ◀▶ cycling)

| Property | Value |
|---|---|
| Card padding | 12dp horizontal, 6dp (tight, height ≤120dp) or 10dp vertical |
| Provider chip | 24dp (tight) / 28dp, glyph 15dp / 17dp |
| Ring diameter | 60dp (tight) / 78dp |
| Chevron button | 32dp box, 16dp icon, one pinned each screen edge |
| Page dots (cycling) | 7sp (tight) / 8sp, 3dp gap |
| Weekly bar width | full card width − 24dp |

## 10. Color tokens

Both platforms ship a dark theme (default) and a full light theme (device
follows system light/dark; not just a dimmed dark theme — surface, text, and
even brand hues are separately tuned per theme for contrast).

### 10.1 Android — dark theme (default)
| Token | Value |
|---|---|
| Surface top / base | `#16181C` / `#0D0E11` |
| Hairline | `#1AFFFFFF` (white 10%) |
| Track | `#14FFFFFF` (white 8%) |
| Text | `#F5F6F7` |
| Muted text | `#D3D6DB` (opaque, hierarchy via size/weight not alpha) |
| Threshold dot | `#57FFFFFF` (white ~34%) |
| Card surface (`card_surface.xml`) | gradient 270°, `#D814151A` → `#B80D0E11`, 1dp `#24FFFFFF` border |
| Pager pill / chevron bg | `#1FFFFFFF` / `#14FFFFFF` |

### 10.2 Android — light theme
| Token | Value |
|---|---|
| Text | `#181B20` |
| Muted text | `#3C424B` |
| Track | `#17000000` (black ~9%) |
| Hairline | `#14000000` (black ~8%) |
| Threshold dot | `#57181B20` |
| Card surface (`card_surface_light.xml`) | gradient 270°, `#D8FFFFFF` → `#B0FFFFFF`, 1dp `#B3FFFFFF` border |
| Pager pill / chevron bg | `#14000000` / `#0D000000` |
| In-ring % number | same brand/severity hue darkened ×0.8 (`Palette.numColor`) — raw hues read washed-out as text on a light card |

**Android brand hues are NOT the same hex in both themes** — light theme uses
a separately deepened hue per provider (not a formula, hand-picked per
provider), used for the icon glyph fill *and* the chip fill color:
| Provider | Dark hue | Light hue |
|---|---|---|
| Claude | `#D97757` | `#C15C3B` |
| Codex | `#1BC79C` | `#0E9E7C` |
| Droid | `#9A7CF7` | `#7C5CF0` |
| DeepSeek | `#7C93FF` | `#4D6BFE` |

Chip fill = brand hue (theme-correct one above) at low alpha: `#26` (dark) or
`#24` (light), except DeepSeek/Droid light chips use a slightly higher `#24`
alpha against the deepened hue. Provider tile background/border (`tile_*.xml`)
is the one thing that stays **identical across both themes** — same dark-hue
fill/border alpha regardless of light/dark.

### 10.3 Web — CSS custom properties (`:root` vs `@media (prefers-color-scheme: light)`)
| Token | Dark | Light |
|---|---|---|
| `--bg` | `#0d0e11` | `#f2f3f5` |
| `--surface` (card) | `#16181c` | `#ffffff` |
| `--hair` (card border) | `rgba(255,255,255,.10)` | `rgba(0,0,0,.08)` |
| `--track` | `rgba(255,255,255,.08)` | `rgba(0,0,0,.08)` |
| `--text` | `#f5f6f7` | `#14161a` |
| `--muted` | `rgba(255,255,255,.68)` | `rgba(0,0,0,.62)` |
| `--green` | `#34d399` | `#059669` |
| `--amber` | `#f6b33f` | `#b45309` |
| `--red` | `#f5615c` | `#dc2626` |
| `--ring-empty` | `rgba(255,255,255,.15)` | `rgba(0,0,0,.15)` |
| `--text-shadow` | `0 1px 3px rgba(0,0,0,.5)` | `0 1px 2px rgba(255,255,255,.6)` |

Web keeps the same brand hex per provider in both themes (no deepening like
Android) since `--text-shadow` already handles light-surface legibility.

### 10.4 Severity thresholds (percent USED — fixed, don't change)
| Tier | Android dark | Android light | Web dark | Web light |
|---|---|---|---|---|
| < 70% | provider brand hue (dark) | provider brand hue (light) | brand hex | brand hex |
| 70–89% | `#F6B33F` | `#E39A21` | `#f6b33f` | `#b45309` |
| ≥ 90% | `#F5615C` | `#E4483F` | `#f5615c` | `#dc2626` |

## 11. Responsive buckets (widget host snaps to nearest)

| Bucket | Size | Layout |
|---|---|---|
| SMALL | 110×110dp | single-card, chevron-cycled |
| MEDIUM | 200×96dp | single-card (too short for 3-tile) |
| MEDIUM_TALL | 200×128dp | 3-tile (minimum height that fits it) |
| WIDE | 300×140dp | 3-tile, ring 76dp (this is the approved look) |
| Fold-ladder | 255–280dp × 128–148dp | 3-tile, ring scales `(h−68)` capped to tile width, 56–78dp |

---

*Generated from source, not measured from a screenshot — treat as exact.
If the shipped widget ever visibly diverges from this doc, the code is the
source of truth; re-generate from `UsageGaugeWidget.kt` / `RingRenderer.kt`.*
