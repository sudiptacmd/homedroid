# PT-BR i18n verification evidence

Verified on 2026-12-01 against the current `origin/main` base (website release 0.9.6.5).

## Results

- `node --test tests/*.test.cjs` — 141 passed, 0 failed.
- `node tools/marketing/check-site.mjs` — passed: 24 HTML pages, 54 JSON-LD blocks, 917 local links/assets/fragments, metadata and copy checks.
- `source tools/dev.sh && ./gradlew testDebugUnitTest --rerun-tasks --offline` — passed: 288 JVM tests, 0 failures.
- `source tools/dev.sh && ./gradlew compileDebugKotlin processDebugResources --offline` — `BUILD SUCCESSFUL`.
- `git diff --check` — passed.
- Reviewed the local homepage and `/faq/` in the browser. Both show the English default and the current Portuguese coverage boundary; screenshots below capture the rendered answers.

## Screenshots

![Homepage language FAQ](site-home-language-faq.png)

![Full FAQ language coverage](site-faq-language-coverage.png)

## Verification boundary

No physical Android device was connected for this run. The locale selection and English default are covered by JVM/resource checks and compilation, but first-launch behavior, live language switching, and visual layout on a device were not exercised. The website was checked statically across all pages and visually on the homepage FAQ and full FAQ page; other pages were not individually screenshot-reviewed.
