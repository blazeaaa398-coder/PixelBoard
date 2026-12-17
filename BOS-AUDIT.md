# BOS fork audit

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
