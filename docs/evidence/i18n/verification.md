# Scalable i18n verification evidence

Verified on 2026-12-01 on the English-default i18n branch (website release 0.9.6.5).

## Results

- `node --test tests/*.test.cjs` — 142 passed, 0 failed.
- `node tools/marketing/check-site.mjs` — passed: 26 HTML pages, 56 JSON-LD blocks, 970 local links/assets/fragments, metadata and copy checks.
- `source tools/dev.sh && ./gradlew testDebugUnitTest lintDebug assembleDebug` — `BUILD SUCCESSFUL`; 288 JVM tests passed, lint passed, debug APK assembled.
- `git diff --check` — passed.
- Installed the freshly assembled debug x86_64 APK on the clean `homedroid-i18n` AVD (Android 14 / API 34, Pixel 6 profile, 1080 × 2400). Cleared app data before first launch. The first Overview was English. Settings → Language showed English selected and exposed System default, English and Português (Brasil). Chose Português (Brasil) and verified the Settings and Overview screens switched to Portuguese.
- The deployed English homepage loaded in the Browser. The deployed `/pt-br/` route returned the site's 404 because this PR branch is not deployed. In the branch, `node tools/marketing/check-site.mjs` and `tests/i18n.test.cjs` validate the English/PT-BR homepage and FAQ routes, selector entries and reciprocal route links.
- Confirmed the language-specific availability FAQ question is absent from the English and Portuguese homepage/FAQ copy and FAQ JSON-LD.

## Emulator screenshots

English — fresh install, first-launch Overview:

![English Overview on Android emulator](emulator-app-english.png)

English — Settings → Language, with English selected:

![English Settings on Android emulator](emulator-settings-english.png)

Português (Brasil) — Overview after selecting PT-BR:

![Português (Brasil) Overview on Android emulator](emulator-app-pt-br.png)

Português (Brasil) — Settings → Idioma, with Português (Brasil) selected:

![Português (Brasil) Settings on Android emulator](emulator-settings-pt-br.png)

## Coverage boundary

The app’s Overview, Settings, app-lock screen, shared navigation and activity labels are localized. The Dock and status widget labels/descriptions have locale resources, but widget-generated content remains English. The public homepage and FAQ have English and PT-BR routes with a visible language selector. The dashboard, app library and remaining help pages stay English, so this is an extensible first phase rather than full product localization.

The Android visual check used an emulator, not a physical handset. The app server remained stopped; screenshots verify locale switching and UI copy only. The branch is not deployed, so the PT-BR production route is not live yet; full-page visual review of the branch website was not possible in the browser.
