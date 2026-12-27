# Contributing to Luna Calendar

Start with the [build instructions](README.md#build-and-verify) and [project conventions](AGENTS.md). Explain the problem, keep the change focused and describe how you verified it. For a bug, include a small reproducible example and the expected result. Use fictional data. Never post real calendars, backups, credentials or identifying logs in an issue.

## Development

The `:core` Kotlin module handles dates, recurrence, file formats and vault operations. The `:app` module integrates Android storage, reminders, widgets and Compose. Keep the app usable offline and respect the [storage distinctions](README.md#where-events-are-stored) in every view, export and background operation.

Run the checks for your change, then the full verification before submitting.

```sh
./gradlew :core:test
./gradlew :app:testDebugUnitTest --tests '*CalendarImportViewModelTest'
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

The first build downloads dependencies. The [CI workflow](.github/workflows/ci.yml) runs on pushes, pull requests and manual dispatches. It caches dependencies and checks the pinned [Robolectric hashes](.github/scripts/robolectric.sha256). The CI wrapper retries transient dependency failures against another Maven Central endpoint. To exercise the CI path locally, use Bash with curl, jq and GNU coreutils.

```sh
bash .github/scripts/test-ci.sh
export LUNA_ROBOLECTRIC_DIR="$(mktemp -d)"
bash .github/scripts/prepare-robolectric.sh "$LUNA_ROBOLECTRIC_DIR"
bash .github/scripts/ci-gradle.sh :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

### Device tests

Run `./gradlew :app:connectedDebugAndroidTest` on a dedicated test device or emulator with a Calendar Provider. The tests grant calendar permissions and create temporary local records and Keystore entries. Configure a secure lock so the authentication-bound key test can run. Check the result for skipped tests.

For changes to alarms, authentication, widgets or the provider, include the Android version and the scenarios tested. Check the [device checklist](AGENTS.md#device-checks) on an optimized build as well. Debug, preview and official builds use the same application ID. Back up data before switching signing identities.

### Holiday catalog

The catalog ships in the APK. Ordinary builds need no Python environment. To regenerate it, review [the generator](tools/generate_holidays.py), the pinned packages and their licenses, then run these commands from the repository root.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r tools/holidays-requirements.txt
.venv/bin/python tools/generate_holidays.py
./gradlew :app:testDebugUnitTest --tests '*HolidayDatabaseTest' :app:assembleRelease
```

Review changes to the regional index, compressed records, version in the packaged notices and upstream license together.

## Release signing

Ordinary verification needs no release credentials. The optimized output is `app/build/outputs/apk/release/app-release-unsigned.apk`. To install an optimized preview on a test device, use `./gradlew :app:assembleRelease -PsignReleaseWithDebugKey=true`. Never distribute previews as official releases.

For a local release build, use [build-release.sh](build-release.sh) from a trusted checkout. It prompts for passwords without echoing them.

```sh
./build-release.sh "$HOME/LunaSigning/lunacalendar/release.jks" lunacalendar
```

For noninteractive local signing, supply `LUNA_KEYSTORE_FILE`, `LUNA_KEYSTORE_PASSWORD`, `LUNA_KEY_ALIAS` and `LUNA_KEY_PASSWORD` only to that invocation. Keep the signed `app/build/outputs/apk/release/app-release.apk` with its matching `app/build/outputs/mapping/release/mapping.txt`. This helper builds locally and has no GitHub step.

## GitHub releases

### Maintainer setup

1. Enable Actions for `LunaFOSS/lunacalendar` and allow the actions pinned in the workflows. Restrict release tags and workflow changes to trusted maintainers. Review workflow changes before they can use repository secrets.
2. Use a dedicated Calendar key at `~/LunaSigning/lunacalendar/release.jks` with alias `lunacalendar`. The Luna maintainer setup script, `~/LunaSigning/setup-signing.sh`, runs outside the repository. Use **Luna Calendar** as the display name and confirm the repository name. The certificate subject will be public.
3. Save a secure backup of the keystore, alias and passwords. Record its SHA-256 certificate fingerprint separately using `keytool -list -v -keystore "$HOME/LunaSigning/lunacalendar/release.jks" -alias lunacalendar`. Preserve that signing identity for updates. See [Android app signing](https://developer.android.com/studio/publish/app-signing).
4. Use the setup script’s optional upload or configure these [repository secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets) under **Settings → Secrets and variables → Actions**.

| Secret | Value |
| --- | --- |
| `LUNA_KEYSTORE_BASE64` | Complete binary keystore encoded as Base64. Treat it as private key material. |
| `LUNA_KEYSTORE_PASSWORD` | Keystore password |
| `LUNA_KEY_ALIAS` | `lunacalendar` |
| `LUNA_KEY_PASSWORD` | Key password, even if it matches the keystore password |

Optionally set the Actions repository variable `LUNA_CERT_SHA256` to the independently recorded SHA-256 fingerprint of this app’s signing certificate. Use hex digits with or without colons. When set, the job stops before signing if the certificate differs.

### Prepare a draft

Increase `versionCode` and set a three-part `versionName` in [app/build.gradle.kts](app/build.gradle.kts). Check the package, release notes, dependency inventory and licenses. Have **Build and test → Verify** pass on the reviewed commit. When ready for a public tag, push a new annotated `v<versionName>` tag for that commit. The tag is visible independently of the draft.

Verification may reuse an unexpired artifact from a successful push or manual verification in the same repository at the same commit. Pull request artifacts are ineligible. If no eligible artifact remains, CI rebuilds and verifies the source.

The [release workflow](.github/workflows/release.yml) runs only for newly pushed version tags in the official repository. It checks the source commit, unsigned APK, package, versions and alignment before signing the verified artifact. It verifies the resulting signature against the supplied certificate, removes the temporary key and checks the tag again before creating a **draft**. It refuses to create a draft for a moved tag or replace an existing draft or release.

| Draft asset | Purpose |
| --- | --- |
| `LunaCalendar-<version>.apk` | Signed installer |
| `LunaCalendar-<version>.apk.sha256` | SHA-256 checksum |
| `LunaCalendar-<version>-signing-certificate.txt` | Signature verification and certificate fingerprints |
| `LunaCalendar-<version>-mapping.txt` | R8 mapping for decoding crash reports |

### Before publication

Download all four files. In the download folder, set `version` to the version name without the leading `v` and run these commands.

```sh
sha256sum -c "LunaCalendar-$version.apk.sha256"
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "LunaCalendar-$version.apk"
```

Compare the certificate fingerprint with your independent record. Install and test the signed APK. Check the draft notes, prerelease flag, matching source links and known limitations, then publish manually. If an upload was interrupted, inspect the unfinished draft and the `signed-release-v<versionName>` Actions artifact. Never replace a published build with a different file under the same version.

## Licensing

Contributions are licensed under [GPL-3.0-only](LICENSE). Preserve upstream notices and update [third-party notices](THIRD_PARTY_NOTICES.md) and packaged license assets when dependencies or artwork change. The release build checks the inventory against the resolved runtime classpath. Provide access to the matching corresponding source alongside each distributed APK, including build scripts and required dependency sources. See [GPL section 6](LICENSE#L93).

<!-- luna-tools begin -->
## Shared maintenance

This checkout builds independently. You can propose changes here without a second checkout.
The LunaFOSS maintainers sync the Gradle and Robolectric CI helpers, their download tests,
the APK checker and the Dependabot configuration from `luna-tools`. Run
`bash .github/scripts/test-ci.sh` after editing the scripts.

When updating dependencies, review licenses, notices and the final APK permissions.
After building the unsigned release with `ANDROID_HOME` set, run
`python3 .github/scripts/check-apk.py app/build/outputs/apk/release/app-release-unsigned.apk`.
Explain any permission change in the pull request and update `.github/apk-policy.json`
only after verifying why the installed app needs it.
<!-- luna-tools end -->
