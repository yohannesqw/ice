# ICE 2.15.0 — Gradle repair notes

## Diagnosis

The supplied project uses Android Gradle Plugin (AGP) 8.5.2. Its GitHub Actions
workflow already builds with Gradle 8.7. The error log shows the IDE attempting
to retrieve Gradle 9.0.0 sources, then failing because DNS cannot resolve
`services.gradle.org` (`UnknownHostException`). This is a network/DNS failure,
not evidence of a Kotlin or application-source error.

Gradle 9.0.0 should not be used with this project's AGP 8.5.2 setup. Use
Gradle 8.7 and JDK 17 for this project.

## Android Studio

1. Open **Settings > Build, Execution, Deployment > Build Tools > Gradle**.
2. Set **Gradle JDK** to JDK 17.
3. Set the Gradle distribution/version to **Gradle 8.7** (or generate and use
   the Gradle 8.7 wrapper).
4. Re-sync the project.
5. If sync still fails, check DNS/network access to `services.gradle.org`,
   disable any broken VPN/proxy, or try another network.

## Generate a Gradle wrapper (once Gradle 8.7 is installed)

Run from the project root:

    gradle wrapper --gradle-version 8.7 --distribution-type bin

Then use:

    ./gradlew assembleDebug

On Windows:

    gradlew.bat assembleDebug

The original ZIP did not contain `gradlew`, `gradlew.bat`, or the wrapper JAR,
so the wrapper must be generated once as described above. The existing GitHub
Actions workflow already selects Gradle 8.7 and does not need a version change.

## About the Gradle sources download

The failed URL ends in `gradle-9.0.0-src.zip`. This is the Gradle source archive
requested by IDE/Kotlin DSL tooling for source navigation/model information.
It is distinct from the Gradle runtime distribution used to execute builds.
Once the project is configured for Gradle 8.7, the IDE may still try to fetch
source archives; if that happens, fix DNS/network access. Do not change app
dependencies or delete project source files to address this DNS error.

For Windows/Android Studio instructions, see `ANDROID_STUDIO_WINDOWS_REPAIR.md`.
The project now includes `gradle/wrapper/gradle-wrapper.properties` pinned to
Gradle 8.7. The original archive did not include wrapper scripts/JAR, so run
`gradle wrapper --gradle-version 8.7 --distribution-type bin` once after a
local Gradle 8.7 installation is available and network/DNS works.
