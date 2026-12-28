# BOS fork audit

## 1.5.53 — upstream PixelBoard 1.4.3 merge, Gboard 18.8.4 (2026-12-28)

Merged upstream 1.4.3 (one commit, 123 files) into BOS fork by three-way
merge against 1.4.2. Upstream changes: Gboard 18.8.4.1022711984 target
support across AI Writing Tools / Advanced Voice / Package Rename,
Rambler dictation/rotation/locale fixes, clipboard retention/sync fixes,
keyboard appearance/expressive-look fixes, AI writing tools handler-tag
and settings fixes, trackpad preference visibility. Tracker audit of the
diff: no new network endpoints (only a support.google.com help URL),
no analytics/ads/crash SDKs, no new permissions, no identifier/clipboard/
token collection. Rambler/AI writing still send voice/text to Google by
design when used. BOS changes preserved: approved keyboard look/settings,
Frosted/Rounded features, custom-themes exported=false with no file VIEW
filter, auto-update check off by default. Version 1.5.52 -> 1.5.53.
Not device-tested.

## 1.5.52 — PixelBoard must not appear in APK "Open with" chooser (2026-12-24)

Bos device screenshot: tapping an .apk offered PixelBoard next to Package
installer and SAI, and he kept hitting it accidentally. Root cause:
GboardCustomThemesActivity declared an external VIEW intent-filter with
scheme=content, mimeType=*/*, pathPattern=.*\.pack. Android ignores
pathPattern when no android:host is declared, so the filter matched every
file, not only Rboard .pack themes. Fix in GboardPatchesSettingsPatch:
activity exported=false, no VIEW filter created, any existing VIEW filter
on that activity removed. In-app theme import (Theme > Custom themes,
ACTION_OPEN_DOCUMENT picker) unchanged; only tap-a-.pack-in-files shortcut
removed. No other file VIEW/SEND handler in the patch (stock Gboard
https deeplink activity untouched; ACTION_SEND in settings provider is
outgoing share only). Keyboard look/settings/IME unchanged. Regression
guard: GboardCustomThemesNoFileViewFilterSourceTest fails if generic
file VIEW handling (package-archive or */* mime) returns. Manifest-only
change: no new permissions, network, trackers or data collection.

- Auto update check is OFF by default in this fork. No GitHub release check
  runs until it is explicitly enabled in settings. Manual check still works.
- Rambler and AI writing tools send voice/text to Google by design. That is
  the feature itself, not hidden telemetry. Do not use them for private text.
- 1.4.2 diff audit found no new network addresses, analytics or permissions.

## 1.4.5 — Frosted Glass settings entry fix (2026-12-17)

Device video on 1.4.4 showed Advanced settings ending at Frequently used
emojis with no Frosted Glass / Rounded Keyboard Panel entry, even with the
patches selected. Root cause: buildRootScreen() in
GboardPatchesSettingsActivity hardcoded Writing Tools / Rambler & Voice /
UI & Keyboard rows and never rendered the registered feature list, so the
two glass features were unreachable. Fix surfaces both as navigation rows
in UI & Keyboard when their feature markers are present. No network,
clipboard, identifier or permission change.

## 1.4.4 — Frosted Glass + Rounded Keyboard Panel (2026-12-17)

Ported from jasonwu1994/Gboard-patches (GPL-3.0, same Gboard
18.8.3.1022711984-release-arm64-v8a base): Frosted Glass (incl. seamless
navigation-bar strip) and Rounded Keyboard Panel only. No other feature
from that repo was taken (no GLYPHCHEMY, clipboard, FTP, web clipboard,
backup/restore, custom symbols/themes, etc.).

Audit of all ported code (12 extension files, 4 patch files, 1 shared
bytecode helper, settings-framework additions): local rendering and local
SharedPreferences only. No network, no clipboard access, no device/ad
identifiers, no token access, no dynamic code loading, no
Runtime.exec/loadLibrary/DexClassLoader, no analytics. Reflection is
limited to Android blur APIs (View/ViewRootImpl/BackgroundBlurDrawable,
RenderNode, WindowManager.LayoutParams blur fields, Xiaomi Mi blur flags)
and the app's own context/preferences lookup. Log lines contain only
geometry/state, never typed text.

Privacy changes vs upstream:
- FAQ GitHub-issue links and rows stripped; new settings contain no URL.
- LSPosed HiddenApiBypass library not taken. Replaced with a small
  in-tree VMRuntime hidden-API exemption limited to Landroid/view/ and
  Landroid/graphics/ (upstream exempted everything). Failure keeps stock
  rendering.
- Both patches default OFF in Morphe Manager; in-app toggles default off;
  settings live in the BOS patches menu inside Gboard.
- Compatibility restricted to Gboard 18.8.3 (bindings are version-specific).

Settings framework audit: preferences are this app's private
device-protected storage; the only network code in settings/updater is
the manual update check against blazeaaa398-coder/PixelBoard releases,
with automatic check OFF by default. About/store links open only on tap.
AI Writing Tools / Advanced Voice Typing patches and settings remain
default OFF (1.4.3), forged consent stays removed, clipboard retention
stays 1h. Rambler/AI Writing Tools/Clipboard Translate still send
voice/text to Google when the user invokes them — that is the feature,
not hidden telemetry; do not use them for private text.

Honest limits: blur depends on ColorOS 17 cross-window blur support;
battery saver may disable it. Not device-tested by BOS.

## 1.4.6 Frosted Glass device fix (2026-12-17)
Device report: Frosted Glass enabled, blur strength 80, custom
transparency 79%, panel stayed fully opaque over Telegram. Root cause:
the in-tree exemption used direct reflection on dalvik.system.VMRuntime,
which hidden-API enforcement itself blocks on modern Android, so the
exemption never landed and every blur reflection failed silently into
stock rendering. Fix: resolve VMRuntime through meta-reflection
(Class.forName / Class.getDeclaredMethod), same narrow
Landroid/view/ + Landroid/graphics/ prefixes, and verify the exemption
by resolving View.getViewRootImpl before caching success. Second fix:
when compositor blur is unavailable but the user set custom
transparency, keep opacity-only glass instead of restoring the opaque
stock panel. No new network/clipboard/identifier code.

## 1.4.7 ColorOS tile glass chrome (2026-12-17)
Device feedback: Frosted Glass was only flat transparency, not the
ColorOS folder-tile / notification glass the user expected. Added a
local-rendering chrome over the panel (under the keys): bright top rim,
diagonal sheen, inner bevel and bottom depth gradient, in both the
local-blur path and the opacity-only fallback (so it shows even when
ColorOS keeps cross-window blur off). Restored on disable, theme swaps
adopted without stacking. No new network/clipboard/identifier code,
no new permissions. Not device-tested by BOS yet.

## 1.4.8 iPhone-style volumetric keys + clear-to-frosted blur (2026-12-17)
User rejected the ColorOS-tile look and asked for iPhone style instead:
volumetric keys, volumetric glass tray, blur adjustable from transparent
to frosted. Changes, all local rendering only:
- Key volume overlay (top highlight, specular band, bottom inner shadow,
  lit rim) on key/action keycaps via View overlay, so theme fills, state
  lists, labels and key-opacity logic are untouched; pruned on recycle,
  removed on disable, draw failures swallowed.
- Panel chrome retuned from ColorOS tile to iPhone tray (softer rim/sheen,
  22dp top radius) with a frost veil scaling with blur strength.
- Blur strength now 0-100: 0 = clear glass (radius 0, no veil), 100 =
  maximum frost; settings dialog accepts 0. Defaults for new installs:
  blur 55, background transparency 45%, key transparency 25%.
No new network/clipboard/identifier code, no new permissions.
Not device-tested by BOS yet.

## 1.4.9 Keys flattened (2026-12-17)
Device verdict on 1.4.8 volumetric keys: very bad, glossy pills.
Key overlay cut to near-flat: face gradient alphas 52/64 -> 10/10,
specular band removed, rim 185/96 -> 38/20 at 0.7dp, corner radius
reduced. Panel tray and 0-100 blur unchanged. Local rendering only,
no new network/clipboard/identifier code, no new permissions.

## 1.5.0 Keys reverted, ColorOS frosted board, thinner rim (2026-12-17)
Device verdict: iPhone volumetric keys very bad. Key overlay removed
entirely, keys are flat stock again as before 1.4.8. Panel chrome back
to ColorOS 17 folder-tile/notification frosted look: milky veil always
present (26 + 0.45*blurStrength alpha, never plain transparency),
sheen/top band restored, rim thinned 1.5dp -> 0.8dp, bevel 1dp -> 0.6dp,
top radius 22dp -> 14dp. Key transparency default back to 20%.
Local rendering only, no new network/clipboard/identifier code, no new
permissions. Not device-tested by BOS yet.

## 1.5.1 Telegram bar board style (2026-12-17)
User asked for the board like Telegram's floating tab bar (dark and light
screenshots) instead of the ColorOS tile. Chrome renamed TelegramGlassChrome:
tinted frosted fill (deep blue-grey gradient in dark theme, milky white in
light, chosen by system night mode), soft top sheen, thinner/softer rim,
26dp pill-like top radius, bottom depth. Keys remain flat stock, untouched.
Local rendering only; no new network/clipboard/identifier code or permissions.

## 1.5.2 Light board contrast + bottom strip (2026-12-17)
Device verdict on 1.5.1: dark board good; in light theme the flat white
keys merged into the milky-white board and a white band showed below the
keyboard. Light board gradient is now Apple-style grey-blue
(244,247,250 -> 230,237,244 -> 216,226,235) with denser fill and softer
top sheen, so white stock keys separate; keys themselves untouched, no
volume/shine overlay. The seamless nav strip now takes the board's bottom
color (light 216,226,235 / dark 26,38,52) at panel alpha instead of the
stock theme color, so it merges with the board. Local rendering only; no
new network/clipboard/identifier code or permissions. Not device-tested.

## 1.5.3 Matte white board + edge refraction + strip fix (2026-12-18)
Device verdict on 1.5.2: dark board good, light board too transparent to
read as glass, white band below the keyboard stayed white no matter what.
Root cause of the band: on Android 17 / API 37 the visible strip is the
InputView nav-padding overlay (NavigationSurface), which took the stock
theme color; the 1.5.2 window-strip color never reached it. Changes,
local rendering only:
- Light board is now matte: dense milky-white fill (alpha 178 + 0.62*blur,
  capped 238) plus a white matte veil, gradient 252,253,255 ->
  242,246,250 -> 224,232,240, so white stock keys still separate at the
  grey-blue bottom. Dark fill denser too (96 + 0.62*blur).
- Edge refraction chrome on the board rim in both themes: cool/warm
  chromatic fringes on the sides, bright bend band inside the top rim,
  darker bend line inside it, chromatic split lines around the rim.
  Honest limit: the board is a cross-window blur, the backdrop cannot be
  sampled in the chrome, so this is a lens-edge imitation, not true
  backdrop refraction like the Instagram pill.
- Nav strip (overlay and window paths) painted the matte board bottom
  color at matte alpha (light 224,232,240 / dark 26,38,52), never stock
  white. Keys remain flat stock, untouched.
No new network/clipboard/identifier code or permissions. Not device-tested.

Device verdict on 1.5.3: no glass effect visible, double rim. Root cause:
fill was nearly opaque (light alpha ~209 at blur 50) hiding the blur, and
five stacked outline strokes (bend line, rim, cool line, warm line, bevel).
1.5.4: fill see-through again (dark 34+0.55*blur, light 78+0.55*blur,
cap 150), veil reduced, all outline strokes removed except one 1dp rim,
edge light as wide soft gradients only. Local rendering only, no new
network/clipboard/identifier code. Not device-tested.

Device verdict on 1.5.4: still flat, no glass. 1.5.5 Telegram-bar redo
per Bos video reference: dark deep blue-grey translucent body
(58+0.55*blur, cap 135), light milky matte (118+0.55*blur, cap 185,
veil 42); wide 36dp coloured edge light (violet-blue left, warm pink
right), bright top bend band, corner glints, soft blurred glow hugging
the single 1.2dp rim. Gradients only, no extra outline lines. Nav strip
colours synced to board bottom. Honest limit unchanged: cross-window
blur backdrop cannot be sampled, edge light imitates refraction; screen
capture would be needed for true refraction and is not acceptable.
Local rendering only, no new network/clipboard/identifier code or
permissions. Not device-tested.

Device verdict on 1.5.5: still flat, nothing changed. Root cause found
in code: on the local-blur path the chrome was a layer of the root
BACKGROUND, under the keyboard body surface (alpha ~178 at his settings),
so rim/edge light were covered. 1.5.6: edge light (top bend band, lens
shadow, coloured side gradients, corner glints, single 1.5dp rim) drawn
as root FOREGROUND above the surfaces, fill stays in background; original
foreground saved/restored on disable. Local rendering only, no new
network/clipboard/identifier code or permissions. Not device-tested.

Device verdict on 1.5.6: worse (strong coloured foreground rim). Bos asked
to revert to the version after the first change he called good. 1.5.7:
GboardFrostedGlassRuntime.java and GboardSeamlessNavBarRuntime.java restored
byte-for-byte from v1.5.1 (Telegram-bar style board, dark/light; the build
he called good on 2026-12-17 evening). All 1.5.2-1.5.6 board changes
(light grey-blue, matte white, edge refraction imitation, see-through
redo, coloured edge light, foreground rim) removed. Keys flat stock,
untouched. Local rendering only, no new network/clipboard/identifier code
or permissions. Not device-tested.

Device verdict on 1.5.7: good, with one old flaw Bos named on
2026-12-18: a sharp white rectangle in the centre of the panel, the
inset keyboard body area painted at full surface alpha on top of the
root glass, stacking a second milky layer. 1.5.8 changes only that:
the .keyboard-body-area surface is painted at 18% of the surface alpha
(custom opacity or theme original), so the root glass underneath is
the panel and the rectangle edge disappears into it. Everything else
is the device-approved 1.5.7 board byte-for-byte in behaviour: same
keys flat stock, same bar, same panel shape; 1.5.2-1.5.6 variants not
revived. Original body alpha is saved and restored on disable like
every other surface. Local rendering only, no new
network/clipboard/identifier code or permissions; the keyboard sees
all input and nothing new reads or sends it. Not device-tested; Bos
will install and try it.

Device verdict on 1.5.8 (2026-12-18): the 18% body-area alpha made the
area under the header toolbar (clipboard/settings) more transparent than
the header itself; the panel blended into the background. Bos asked for
the body exactly like the header, changing evenly with the setting.
1.5.9 removes the 0.18f multiplier only: header and body surfaces share
the one applySurfaceOpacity alpha formula from Custom transparency.
Keys, bar, panel shape and system navigation unchanged; 1.5.2-1.5.6
variants not revived. Local rendering only, no new
network/clipboard/identifier code or permissions. Not device-tested.

Device verdict on 1.5.9 (2026-12-18): rectangle still visible. Root
cause: equal alphas still stack — inset body/header surfaces paint a
second layer over the root, so their area differs from the root-only
margin and the inset edge shows. 1.5.10 paints the panel once, on the
root, at the combined alpha of the old two-layer stack
(panelAlpha = 255-(255-a)^2/255 from Custom transparency); inset
header/body/candidate surfaces go transparent in custom mode when the
root drawable has a fill (otherwise old behaviour). Same density as
the old header, no inset edge, setting changes the whole panel evenly.
Navigation strip tint follows the root; one-handed margin tint off in
this mode (root already paints the margin). Local rendering only, no
new network/clipboard/identifier code or permissions. Not
device-tested.

Device verdict on 1.5.10 (2026-12-18): rectangle still faintly visible.
Root cause: TelegramGlassChrome drew over the single panel layer with a
top sheen (whitening the emoji strip), a lit rim and an inner bevel
outlining the panel, plus a vertical fill gradient and bottom depth.
1.5.11: in custom-transparency mode the chrome is flat - same frosted
fill density (gradient middle stop), no sheen/rim/bevel/depth/gradient,
so nothing outlines a rectangle and the top strip matches the body.
Theme mode keeps the approved 1.5.7 chrome unchanged. Local rendering
only, no new network/clipboard/identifier code or permissions.
Not device-tested.
