# Scalable i18n verification evidence

Verified on 2026-12-01 against the current `origin/main` base (website release 0.9.6.5).

## Results

- `node --test tests/*.test.cjs` — 142 passed, 0 failed.
- `node tools/marketing/check-site.mjs` — passed: 26 HTML pages, 56 JSON-LD blocks, 970 local links/assets/fragments, metadata and copy checks.
- `source tools/dev.sh && ./gradlew testDebugUnitTest --rerun-tasks --offline` — passed: 288 JVM tests, 0 failures.
- `source tools/dev.sh && ./gradlew compileDebugKotlin processDebugResources assembleDebug --offline` — `BUILD SUCCESSFUL`.
- `git diff --check` — passed.
- Installed the debug x86_64 APK on the clean `homedroid-i18n` AVD (Android 14 / API 34, Pixel 6 profile, 1080 × 2400). Cleared app data before first launch. The first screen was Portuguese; Settings → Idioma showed Português (Brasil) selected. Chose English in Settings → Language and verified the Settings and Overview screens switched to English.
- Opened the English homepage FAQ and PT-BR homepage and FAQ in the Browser. Expanded the header language selector on both FAQ routes; it exposes English and Português (Brasil). The locale paths and reciprocal route links are also checked by the site verifier and `tests/i18n.test.cjs`.
- Confirmed the language-specific availability FAQ question is absent from the English and Portuguese homepage/FAQ copy and FAQ JSON-LD.

## Emulator screenshots

PT-BR — fresh install, first-launch Overview:

![PT-BR Overview on Android emulator](emulator-app-pt-br.png)

PT-BR — Settings → Idioma, with Português (Brasil) selected:

![PT-BR Settings on Android emulator](emulator-settings-pt-br.png)

English — Overview after selecting English:

![English Overview on Android emulator](emulator-app-english.png)

English — Settings → Language after selecting English:

![English Settings on Android emulator](emulator-settings-english.png)

## Coverage boundary

The app’s Overview, Settings, app-lock screen, shared navigation and activity labels are localized. The public homepage and FAQ have English and PT-BR routes with a visible language selector. The dashboard, Dock, widgets, app library and remaining help pages stay English, so this is an extensible first phase rather than full product localization.

The Android visual check used an emulator, not a physical handset. The app server remained stopped; screenshots verify locale switching and UI copy only. Browser verification confirmed the website routes and selector behavior. Full-page visual review of the website was not performed.
