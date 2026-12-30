# Paper & Ink shell / theme contract (Phase 4)

- Added **Paper Light / Ink Dark** as `PAPER_INK`, a named theme using explicit day/night roles in `paper_ink_colors.xml`. New or unset theme preferences use Paper & Ink. Existing stored names (including DEFAULT, MONET and all custom themes) remain valid; legacy alias repair only touches the invalid key. Pure black remains an overlay and now also blacks out M3 surface containers. Reader background choice remains independent. No preference/schema migration.
- The theme is shared by Views and existing XML-theme adapters; legacy colors/attributes remain in other themes. Theme typography uses platform fonts, sp sizes, 56sp app bar height for larger font scale; selected navigation keeps native icon+label indicator. Theme previews disclose their selected state.
- Existing `nav_library`, `nav_recents`, and `nav_browse` IDs, starting tab, long-press actions, submenus, badges, back and search remain intact. Activity/Aktivitas is a label, not a new route. The existing `w720dp` adaptive rail uses actual window width by default, with prior explicit side-navigation override retained. Search shell is flatter and tighter; status/navigation insets remain preserved, and the compact bottom inset shield is restored on navigation back. Motion-disabled shell transitions settle immediately.
- Settings are grouped into Personalize, Reading & library, Sources & tracking, Data & privacy and App & tools; all original routes and searchable settings remain. Compact lists, brief bilingual descriptions, and theme preview semantics establish hierarchy without cards for each row.

## Automated / static evidence
- Resource XML parsed with a strict ElementTree read: 14 changed XML files, no duplicate declarations; color role sets match day/night; EN/ID key sets equal; all three top-level nav IDs preserved.
- Contrast checks on 19 semantic pairs in each mode (38 pairs). All text pairs exceed WCAG AA 4.5:1; outline exceeds 3:1.
  - Paper: onSurface/surface 14.78; onSurfaceVariant/surface 6.48; primary/surface 6.07; onPrimary/primary 6.61; onSecondaryContainer/secondaryContainer 7.85; onSurfaceVariant/surfaceContainerHighest 5.01.
  - Ink: onSurface/surface 15.37; onSurfaceVariant/surface 9.08; primary/surface 10.25; onPrimary/primary 7.81; onSecondaryContainer/secondaryContainer 9.00; onSurfaceVariant/surfaceContainerHighest 5.92.
- Confirmed M3 color/navigation attributes against Material Components Android 1.14.0-alpha02 resources, the version already pinned by the app. No new platform dependencies.
- Added `ThemeChoicePolicyTest` (JUnit, three tests: explicit current names, legacy aliases, missing/invalid names). Must run in integrated Android CI.
- Native screenshot, Android resource compilation, real accessibility/IME, motion setting, rotation and theme-picker app interaction verification are pending integrated Phase 5 CI; this phase did not claim on-device validation. No SDK/Gradle on the cloud shell for direct build. 
