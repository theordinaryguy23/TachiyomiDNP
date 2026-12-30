# Paper & Ink — Phase 0 visual concepts

These are concept mockups for TachiyomiDNP 2.0.0, **not screenshots of the Android build** and not a before/after benchmark. All six phone frames use a 390 × 844 dp reference viewport. Sample titles, author, chapter counts, source names, and state values are fictional. The illustrations (including the four-panel comic sample) are drawn deterministically by the included Python source; no external manga art or third-party logo appears.

![Reading journey concept — Library, manga details, reader](paper-ink-reading.png)

![Daily use concept — Activity, Browse, dark Library](paper-ink-activity.png)

## Handoff

- Library: category tabs retain the existing category model. Continue Reading uses real non-incognito progress and disappears when unavailable. One Resume CTA, with progress text; compact list/grid choice remains. Smart shelves are four transient filters, not stored categories. On selection show a clear filter/reset affordance. Covers show full aspect and don't acquire extra decorative gradient overlays; textual unread status stays below the title.
- Details: content-first cover plus title/author/status/source, primary Resume action, explicit bookmark/download alternatives, expandable synopsis and chapter rows with real status. Long titles must wrap; the mockup is not a fixed-pixel layout specification.
- Reader: the panels illustrate page canvas and visible-controls state only. Hide chrome in immersive mode. Use existing image rendering, chapter list and quick settings. No forced crop, color, decoding, or content changes. Preserve page/scroll gestures and access alternatives.
- Activity: Updates, History and Downloads are peer sections; actual running downloads have progress and pause controls. Keep all existing entry points and states.
- Browse: genuine source identities and favorites in native implementation, with health/extension/migration access. The concept's sample source labels do not imply installed or checked external sites.
- Dark variant: use semantic theme roles. Existing themes, AMOLED, dynamic colors and accessibility preference behavior remain available.
- All controls use at least 48 dp hit regions, independent of visual glyph size; filter chip visuals may be 32 dp with sufficient nonoverlapping 48 dp touch regions. All screen content scrolls above system navigation and adapts to available width and font scaling. Mockups intentionally show part of the next scroll row; this is not a clipped fixed layout implementation.
- See the root DESIGN.md for theme colors, contrast examples, adaptive layout, Android navigation, locale, reduced motion, accessibility, state, data-preservation and acceptance contract.

## Generate

Run `python docs/design/render_concepts.py` with Pillow installed. Set `PAPER_INK_OUT` if desired. The concept uses Roboto and Playfair Display from the local font installation (not bundled or redistributed); set `PAPER_INK_FONTS` to a directory containing subfolders `roboto` and `playfair-display` with the filenames listed in the generator. DejaVu falls back if those faces are not found; that fallback changes visual metrics. Same Pillow version and fonts yield the same content; the artwork uses a fixed random seed. The original full resolution sheets are 3954 × 3120 pixels, each 3× design viewport scale.

Final raster SHA-256:
- `paper-ink-reading.png`: `e2bd345135e14379ba6b556f668ec9ebace3e6feac367dda3e9df550c42fe620`
- `paper-ink-activity.png`: `521800c6d2e563ac7df1feb91c1afb8e0b510fb938ab866e1bbf694dd84d4831`

The author reviewed the renders visually. Native baseline/after render evidence, TalkBack semantics, state journeys, responsive widths, font scaling, APK performance, OTA, and device behavior must be tested after implementation; concept art alone is not proof. 
