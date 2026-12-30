# Reader visual preference / memory-pressure regression validation

Scope: correctness and lifecycle fix, not measured battery savings. Baseline identified on integration commit f040c2e137aa50c05476e8fea46d370c537593b6. Keep brightness, color/filter mode, grayscale/inversion, preloading, decoding, and user reading preferences unchanged.

## Automated
- ReaderVisualPreferenceObserverTest: five disable/enable cycles; exact observer count, no value updates while disabled, re-enable latest saved value; combined filter mask and mode update together, cancellation removes observers.
- ReaderMemoryPressureTest: ordinary UI_HIDDEN and RUNNING_MODERATE do not evict; actual running-low/critical and background/moderate/complete pressure still evict.

## Native emulator/physical QA
1. Open a local CBZ with a known static page. In reader settings, toggle custom brightness five times. Positive slider value adjusts window brightness; negative displays dark overlay at minimum hardware brightness. Turn off: window brightness must fall back to system and overlay disappear. Change the stored value, re-enable, verify latest value applies. Do not change device system brightness.
2. Toggle color filter five times. Change the filter mode with the filter off (where UI permits), verify no overlay appears; re-enable, verify correct saved mask and mode. Switch among normal/multiply/screen modes and check visual rendering on the same page. Rotate and leave/re-enter reader; state is preserved and no old observer applies stale value.
3. With reader open and page displayed, switch apps or Home and resume. Use a test-only counter/trace to confirm UI_HIDDEN does not clear Coil memory cache. Deliver actual pressure running-low/critical using supported emulator trim-memory simulation; confirm cache eviction still occurs. Do not claim page tiles and Coil share the same cache.
4. Verify pager and Webtoon image aspect, zoom, reader navigation, read progress, and user brightness/color preferences are unchanged.
5. For a battery/performance claim, use controlled physical devices, fixed brightness/refresh/thermal/network, production release builds, realistic local CBZ workflow and at least five alternating baseline/candidate runs. Capture repeatable CPU/render/cache counters plus power data; report median/range and limiter. Emulator/UI smoke validates behavior only, not battery percentages.

No benchmark number is claimed in this change. Forced filter hardware layers, speculative chapter retry gating, decoder work and preload policy remain measurement candidates rather than unverified changes.
