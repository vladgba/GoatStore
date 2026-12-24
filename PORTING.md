# Obtainium port baseline

Features from these commits are integrated into GoatStore (Obtainium: 2026-12-24, forks: 2026-12-05). To find new work later, compare each repo from its commit to its current head.

- ImranR98/Obtainium (main): https://github.com/ImranR98/Obtainium/commit/6d104b8a485e03a9c6d9ef8b6986f55b5291cc2e
- bikram-agarwal/ObtainX (main): https://github.com/bikram-agarwal/ObtainX/commit/3e80e7157583011fae5cbd86b24f382fdad82aa4
- omeritzics/Updatium (main): https://github.com/omeritzics/Updatium/commit/210d6296dcff62cfa356dbe7f258633f482a2d95
- thejaustin/ObtainiumPlus (main): https://github.com/thejaustin/ObtainiumPlus/commit/11726d518133df9bc3a2afea60f262279055483b
- cygnusx-1-org/Discoverium (main): https://github.com/cygnusx-1-org/Discoverium/commit/c2d5047eb9d5c6d11b99fd54a7badb9a0f54b075
- HmnDev-Tech/Obtainmond (main): https://github.com/HmnDev-Tech/Obtainmond/commit/d2d172ad6da1b97a1f330b8666ebe79f939cb9ea

When upstream changes have been ported, record it with `git merge -s ours upstream/main`, which keeps our files and marks the commits as integrated.

## Differs from Obtainium on purpose

- Background updates of apps in use: GoatStore waits up to a minute and then tries again at the next check, instead of handing a long wait to Android.
- APK version reading does not support bundles whose manifest is compressed with Zstandard; those use the pseudo-version fallback.
- Not applicable here: the theme of the in-app web page (GoatStore opens pages in the browser), reproducible Flutter builds, Obtainium's test runner, version codes and developer guide.
