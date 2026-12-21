# Working on Luna Calendar

Read [README.md](README.md) for the user model and [CONTRIBUTING.md](CONTRIBUTING.md) for build, licensing and release procedures. Keep changes focused and preserve unrelated working tree edits. Never use personal calendars, backups or signing credentials as development fixtures.

## Structure

- `:core` is Android-free Kotlin. It owns `Event`, recurrence and date windows, series and category edits, iCalendar, portable backups and the vault. Put deterministic calendar rules here and test them on the JVM.
- `:app` uses Kotlin, Compose and Material 3. `LunaApplication` owns the process-wide `AppGraph`. `MainActivity` handles Android entry points and foreground transitions. `LunaApp` connects activity results, permissions and screens.
- `model/` holds state and selection rules. `ui/CalendarViewModel` publishes `CalendarState` and coordinates asynchronous work. Keep Composables focused on presentation. Follow `CalendarTransfers`, `StorageMoves` and `ExportScheduleUi` for operations spanning prompts and document pickers.
- `storage/` owns provider access, SQLite stores and attachment files. `data/` joins those sources, schedules work and handles Android document and credential APIs. `widget/` owns RemoteViews, per-widget settings, cached projections and launcher actions.
- Run blocking operations off the main thread. Check cancellation and session ownership before publishing results. A callback after a lock, permission change, editor dismissal or activity recreation must never restore stale data.

## Storage and privacy

- Keep the app offline. Preserve the absence of internet permission and the exclusions from automatic backup and device transfer. Use Android’s document picker for user-selected files. Treat incoming intents, URIs, provider rows and imports as untrusted.
- System is the default. Positive calendar IDs refer to Android’s Calendar Provider. Only writable local calendars are destinations. Account calendars are read-only, including when the provider reports write access. Keep them out of exports, merges, conversion targets and app-managed alerts. Denied calendar access must leave Private, Encrypted and holidays usable.
- Private means app-only SQLite without vault encryption. IDs start at `PRIVATE_CALENDAR_ID` and decrease. Encrypted events have calendar ID zero. The optional `importId` groups them inside the vault. Unassigned drafts and built-in holidays use −1. Never create provider rows or placeholders for Private or Encrypted events.
- Keep provider-only details, holiday overrides and vault records separate. Preserve the provider ownership and expected-row assertions. A lost provider response can mean the write committed. Reconcile actual rows before retrying or cleaning up. Never delete an unrelated calendar or a file still referenced after an interrupted move.
- The vault owns its session. Lock on background and screen off, clear sensitive view state, cancel pending work and protect unfinished encrypted drafts. Widget authentication uses an independent reader. Preserve password wiping, authenticated writes, Android Keystore requirements and the API-specific biometric and credential flows.
- Keep secrets, event details, filenames and raw import contents out of logs, saved instance state, diagnostics and error strings. Use `PrivateInput` for sensitive text. Screenshot blocking is a user preference. Keep security explanations brief and accurate about who can see the data.
- Attachments use independent file keys. Their metadata and keys belong to the owning record. Use new keys when transferring files. Portable backups contain file bytes without device keys. Validate lengths, references and allocation limits before exposing imported data.

## Dates, reminders and widgets

- Event ends and date window upper bounds are exclusive. All-day provider dates use UTC midnight. Timed series follow their original zone. Test DST, overnight boundaries, month ends, exclusions and counted series when editing recurrence.
- Calendar defaults prefill reminders on new drafts and calendar changes. Saved lists, including an empty list, belong to the event. All-day offsets are minutes before local midnight and can be negative. Use the shared reminder limit and preserve provider limits. Never register both provider and local alerts for the same set.
- Temporary filters affect the view. Persistent visibility, notification scheduling, export selection and widget selection have independent rules. Keep trigger times for encrypted alerts in device-protected storage and their content generic. Preserve reboot, time change and permission handling.
- A launcher can keep a copy of any RemoteViews it receives. Encrypted details are hidden by default. Persist only fields allowed by the selected privacy level. Temporary reveals belong in memory. Clear stale rows after expiry, errors, deletion and privacy changes, including on collection-service hosts below API 31. Account calendars need explicit per-widget selection.
- Export master records including hidden selections. Use the same approval, category and event choices during preview and import. Plaintext files can expose events from every storage type. Encrypted backups protect the entire selection. Keep settings independent of calendar data and credentials. A scheduled export containing vault entries waits for unlock. Reject ambiguous scopes and preserve the explicit folder grant.
- The holiday index points into independently compressed records. Keep `.hdb` uncompressed in the APK for random access. Personal details are keyed separately by country, date and title. See [catalog regeneration](CONTRIBUTING.md#holiday-catalog).

## Changes and tests

Preserve Android 8.0 (API 26) and later. Keep platform fallbacks where the supported APIs require them. Avoid speculative compatibility paths for development builds. Validate current formats strictly. Assess the impact on released data and backups before changing a persisted format.

Prefer small Kotlin functions and existing module boundaries. Keep UI wording factual and sparse. Use the shared theme, settings components, marker and accessibility conventions. Event colors are user data. Storage indicators must work independently of color. Check narrow screens, larger text, keyboard focus, rapid paging and rotation.

Comments and documentation describe **how the app works today**. Explain a constraint, invariant or non-obvious reason where the code needs it. Remove restatements, historical comparisons, descriptions of removed behavior and development diaries. Keep change history in Git and release notes. Update user instructions and packaged notices when the behavior or dependencies change.

Keep tests that exercise meaningful behavior, failure paths or regressions. Prefer deterministic dates, explicit time zones and synthetic data. Assert results a caller or user can observe. Avoid implementation mirrors, arbitrary sleeps and screenshot-only tests. Development utilities must be explicitly opt-in and leave no generated files in source control.

## Verification

```sh
./gradlew :checkSourceHygiene :core:test
./gradlew :app:testDebugUnitTest --tests '*ProviderConversionTest'
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash .github/scripts/test-ci.sh
```

The full command runs both JVM suites and Android release lint, builds the device test APK and verifies the R8-optimized release with `:app:checkReleaseApk`. Keep required Android entry points and the reflective ViewModel constructor available to R8. Inspect the release manifest, licenses, asset compression and mapping after packaging changes. Run the affected checks again after fixing failures. Report what was skipped.

### Device checks

Run `./gradlew :app:connectedDebugAndroidTest` on a dedicated device with a secure lock and Calendar Provider. Check the affected flows on the oldest supported and a recent Android version.

- Deny and grant calendar and notification access. Check a local calendar edited from another app and an account calendar in read-only mode.
- Lock during an edit, a file picker and authentication. Check biometrics, device credential, cancellation, password fallback, rotation and screen off.
- Resize both widgets and verify selection, scrolling, marker styles, temporary reveal expiry and recovery after launcher or process restart.
- Reboot with pending alerts. Check encrypted alerts before the first device unlock and other local alerts afterwards. Test exact alarm restrictions and a time zone change.
- Round-trip mixed storage, series exceptions, holiday details and file attachments. Test an expired folder grant and a scheduled export waiting for vault unlock.

## Release boundaries

Follow [release signing](CONTRIBUTING.md#release-signing) and [GitHub releases](CONTRIBUTING.md#github-releases). Keep `com.lunacalendar.app`, increment `versionCode` and match the version tag to `versionName`. Pin actions by complete commit SHA. Update runtime hashes with the corresponding test dependencies. Ordinary CI must verify unsigned outputs without release credentials.

Only the trusted tag job may sign a verified artifact from the same repository and commit. Keep key material outside the checkout, use the dedicated Calendar signing identity and limit secrets to the signing step. Verify metadata, alignment, signature and certificate. Preserve draft-only creation, refusal to overwrite and manual publication. Never commit, tag, push, publish, change repository settings or handle real signing credentials without explicit authorization.
