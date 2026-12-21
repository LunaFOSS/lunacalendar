# Third-party notices

Luna Calendar is licensed under the [GNU General Public License, version 3 only](LICENSE) (`GPL-3.0-only`). The APK includes the [app license](app/src/main/assets/luna-license.txt), [third-party notices](app/src/main/assets/third-party-notices.txt) and [license texts](app/src/main/assets/licenses/). Read them offline in **Settings → About → Open source licenses**.

## Libraries and artwork

The [release inventory](app/src/main/assets/third-party-notices.txt) lists the exact Maven coordinates of direct and transitive dependencies, including platform metadata. R8 can remove unused code. These libraries use the [Apache License 2.0](app/src/main/assets/licenses/Apache-2.0.txt), with additional notices for parts of Kotlin.

| Component | Source |
| --- | --- |
| AndroidX, including Jetpack Compose, Material 3, Biometric, Emoji2 and Graphics Path | [AndroidX](https://android.googlesource.com/platform/frameworks/support/) |
| Material icons supplied by Compose | [Google Material Design Icons](https://github.com/google/material-design-icons) |
| Kotlin standard library and annotations | [Kotlin](https://github.com/JetBrains/kotlin), [JetBrains annotations](https://github.com/JetBrains/java-annotations) |
| Kotlin coroutines and serialization | [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines), [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) |
| ListenableFuture and JSpecify annotations | [Guava](https://github.com/google/guava), [JSpecify](https://github.com/jspecify/jspecify) |

The [Kotlin standard library](https://github.com/JetBrains/kotlin/blob/v2.2.10/license/README.md) includes code from GWT and Guava under Apache-2.0, ThreeTen Backport under [BSD-3-Clause](app/src/main/assets/licenses/ThreeTenBP-BSD-3-Clause.txt) and Boost under [BSL-1.0](app/src/main/assets/licenses/Boost-1.0.txt).

Luna Calendar adapts theme and text input protections from Luna Explorer, copyright © 2026 Luna Explorer contributors, under GPL-3.0-only. The app uses system fonts. The Gradle wrapper is distributed under Apache-2.0 and includes its license in the wrapper JAR.

## Holiday data

The [holiday generator](tools/generate_holidays.py) groups dates, names and categories from [Python Holidays](https://github.com/vacanza/holidays) by region. The [index](app/src/main/assets/holidays/index.tsv) records the year range and source version. The APK includes the upstream [MIT license and copyright notices](app/src/main/assets/licenses/Holidays-MIT.txt).

## Updating the inventory

After changing dependencies, run `./gradlew :app:assembleRelease`. Compare `app/build/outputs/sdk-dependencies/release/sdkDependencies.txt` with the packaged inventory. Check the resolved artifacts and their upstream notices for changes, including code bundled within libraries, and update the license assets. After regenerating holiday data, check the source version in the inventory and the MIT license copied by the generator.
