# الماتش

Web app + Android wrapper for الماتش (Arabic football scores).

- `index.html` — the whole web app, served by GitHub Pages at https://ahme2345670-design.github.io/matach/
- `data/` — data files the page reads (news, TV listings, Egyptian lineups)
- `scripts/` — the scheduled jobs that write those files
- `android/` — the Android wrapper (WebView)
- `download.html`, `landing.html` — the download and about pages

## The Android app

The wrapper loads the live site (`https://ahme2345670-design.github.io/matach/`), so a web deploy
reaches the app with no new APK. The copy of the page bundled in `assets/` is used only as the
offline fallback, and `FavBridge` / `ShareBridge` / `MatchWatch` still provide favourites,
sharing and goal notifications.

### Building

The APK is built **only** by `.github/workflows/apk.yml` on GitHub Actions. It runs on every push
to `main` that touches `android/`, `index.html`, `data/` or the workflow, and on demand from the
Actions tab.

```bash
bash scripts/build_apk.sh   # what the workflow runs; needs ANDROID_HOME, a JDK 17 and the secrets below
```

It needs these repository secrets (Settings → Secrets and variables → Actions):

| Secret | What it is |
| --- | --- |
| `KEYSTORE_B64` | the release keystore, base64 (`base64 -w0 release.jks`) |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_PASSWORD` | key password |
| `KEY_ALIAS` | key alias inside the keystore |

**Keep the key.** Every build is signed with this one key, which is what lets a new APK install
over the previous app. If the secrets are lost or replaced, the next APK has a different
signature and every user has to uninstall first. Back the keystore file up somewhere safe.

### Releasing a new version

1. Bump `android:versionCode` (always up) and `android:versionName` in `android/AndroidManifest.xml`.
2. Push to `main`. The workflow builds, signs, uploads the artifact and publishes
   `https://github.com/ahme2345670-design/matach/releases/download/v<version>/matach.apk`.
3. Point `download.html` / `landing.html` at the new tag if the version changed.

The package name is `com.ahmed.matach`. Changing it makes the app a different app on the phone.

## Scheduled jobs

| Workflow | Schedule | Writes |
| --- | --- | --- |
| `extras.yml` | every 10 minutes | `data/tv.json`, `data/articles.json` |
| `lineups.yml` | every 10 minutes | `data/lineups-eg.json` (Egyptian XIs from yallakora.com) |

The app only trusts an Egyptian lineup that comes from `data/lineups-eg.json` and is under 90
minutes old; otherwise it hides the lineup tab rather than show a guessed XI.
