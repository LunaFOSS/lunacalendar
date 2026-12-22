# Luna Calendar

An offline calendar for Android 8.0 and later. View Android calendars, keep events in Luna Calendar, or protect selected events with a password. All three appear together in the same views.

[Download an APK](https://github.com/LunaFOSS/lunacalendar/releases) · [Build and verify](#build-and-verify) · [Contributing](CONTRIBUTING.md) · [Report an issue](https://github.com/LunaFOSS/lunacalendar/issues)

<p>
  <img src=".github/images/month.png" width="30%" alt="Month with the selected day’s agenda">
  <img src=".github/images/full-month.png" width="30%" alt="Full month with event titles and a multi-day event">
  <img src=".github/images/editor.png" width="30%" alt="Event editor with storage, time zone and repeat controls">
</p>

## Get started

Install `LunaCalendar-<version>.apk` from [GitHub Releases](https://github.com/LunaFOSS/lunacalendar/releases). Each release includes a SHA-256 checksum and signing certificate report. You can also [build the app](#build-and-verify).

Grant calendar access to use Android calendars. You can use Private and Encrypted events and built-in holidays without that permission. Allow notifications if you want reminders.

- Tap **+** or hold a date to create an event. Choose a calendar and adjust its suggested reminders. Set a time zone, repeat rule, color, categories, notes, location, URL or attachments as needed.
- Switch between **Month**, **Full month**, **Week**, **Day** and **Agenda**. Tap the month and year to jump to a date. Open the filter to narrow the view without changing reminders.
- Use **More → Settings → Calendars** to change visibility and defaults, import or merge calendars, or choose offline holidays by region, category and date. Open a holiday to add plans for that particular day.

## Where events are stored

| Choice | Who can read the event | Reminders |
| --- | --- | --- |
| **System** (default) | Apps with access to Android’s [Calendar Provider](https://developer.android.com/identity/providers/calendar-provider). Luna writes to local calendars. | Show the title. Other calendar apps can also send alerts. |
| **Private** | Anyone who opens Luna Calendar. These events stay in the app without vault encryption. | Show the title even while the vault is locked. |
| **Encrypted** | Unlock the vault to view, search or edit. The first event prompts for a password and offers device authentication. | Show “Encrypted event.” Alert times are kept outside the vault so reminders can fire while locked. |

The vault locks when the app goes into the background or the screen turns off. Keep your password even if you enable device authentication. **Delete encrypted vault** permanently removes the contents without recovering the password. To move events, use **Change storage** on a calendar, event or part of a series. Encryption cannot recall copies already made.

Account calendars exposed by Android are read-only in Luna Calendar. Their apps handle sync and reminders. Turn off **Show account calendars** to hide them. Luna Calendar has no internet permission, analytics or sync service. A file provider you choose for attachments or exports may sync files independently.

For System events, Luna keeps added categories, URLs and attachment copies in the app. Personal details on built-in holidays stay in the app outside the vault. See **Settings → Calendars → Event storage** for details.

## Home screen widgets

<p>
  <img src=".github/images/widget-month.png" width="40%" alt="Month widget with event markers and details for the selected day">
  <img src=".github/images/widget-agenda.png" width="40%" alt="Agenda widget showing upcoming events grouped by date">
</p>

Add **Month** or **Agenda** from your launcher’s widget picker. Use the sliders on each widget to choose calendars, markers and title wrapping. Agenda covers two weeks by default.

Widgets include local System calendars by default. Choose account and Private calendars separately. Encrypted events start hidden. If you opt in, the selected details can remain visible while the vault is locked. **Temporary reveal** can show more detail after authentication. The launcher can read anything displayed.

## Back up and restore

Use **Settings → Calendars → Export calendar** to select calendars and personalized holiday details. Selections include hidden events. Account calendars are excluded.

- **Encrypted backup** protects everything selected with a separate backup password, including System and Private events. **Plaintext backup** is readable by anyone with the file. Both use `.lunacal` and can include attachments.
- **.ics** creates a readable calendar without attachments. You can also export one saved event from its editor.
- **Import calendar** opens either file type. For backups, **Merge matching calendars** reuses a Luna calendar with the same name and storage type, keeps its settings and skips identical events. Turn it off to import copies.
- **Scheduled exports** save to a folder you choose. Exports containing Encrypted events wait for the vault to be unlocked.
- **Export settings** and **Import settings** transfer preferences separately as readable JSON. They exclude events, passwords, widgets and scheduled exports.

**Before uninstalling or changing signing keys**, save a backup with attachments and your settings outside the app, then check that both open for review. Keep the backup password separately. Uninstalling removes app-local data. Android requires a matching [signing identity](https://developer.android.com/studio/publish/app-signing) for an in-place update.

## Build and verify

Use the Gradle wrapper with JDK 25, Android SDK platform 37.0, Build Tools 36.0.0 and platform tools. Set `ANDROID_HOME` or add `sdk.dir=/path/to/Android/Sdk` to an untracked `local.properties`. On Windows, use `gradlew.bat`.

```sh
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

This runs source checks, JVM and Robolectric tests, release lint and APK checks. Install the debug APK from `app/build/outputs/apk/debug/app-debug.apk` on a test device. The optimized release APK is unsigned by default. See [device tests](CONTRIBUTING.md#device-tests) and [release signing](CONTRIBUTING.md#release-signing).

## License

Luna Calendar is free software under the [GNU General Public License, version 3 only](LICENSE) (`GPL-3.0-only`). It comes without warranty. See [third-party notices](THIRD_PARTY_NOTICES.md) for library, artwork and holiday data licenses. OpenAI Codex contributed to the code, tests and documentation.
