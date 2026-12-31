# ICE 2.15.0 — Android Studio on Windows build repair

## What was repaired

- Pinned the project to Gradle 8.7, matching the existing GitHub Actions build.
- Kept Android Gradle Plugin 8.5.2, Kotlin 2.0.20, KSP 2.0.20-1.0.25, Java 17, and the existing app dependencies unchanged.
- Added `gradle/wrapper/gradle-wrapper.properties` so the project no longer requests Gradle 9.0.0.

## Important limitation

The uploaded source archive did not contain `gradlew`, `gradlew.bat`, or `gradle-wrapper.jar`. This repair package adds the correct wrapper configuration, but cannot honestly claim to contain a runnable wrapper until the wrapper JAR/scripts are generated. Also, the reported `UnknownHostException` is a DNS/network problem: no project edit can make a machine build if it cannot reach the required repositories and has not cached the dependencies.

## Recommended Windows setup

1. Install/use JDK 17 (not just a newer JDK).
2. In Android Studio open **File → Settings → Build, Execution, Deployment → Build Tools → Gradle**.
3. Set **Gradle JDK** to JDK 17.
4. If Android Studio offers the Gradle distribution setting, select the project wrapper. The wrapper properties now specify Gradle 8.7.
5. Make sure Windows can resolve the Gradle host. Open PowerShell and run:

   ```powershell
   Resolve-DnsName services.gradle.org
   Test-NetConnection services.gradle.org -Port 443
   ```

   If DNS resolution fails, try another network or fix the configured DNS/VPN/proxy. You can temporarily set Windows DNS to `1.1.1.1` or `8.8.8.8` in the active network adapter, then retry. Do not hard-code an IP for `services.gradle.org` because it can change.

6. After network access works, generate the missing wrapper once from the project root using a locally installed Gradle 8.7:

   ```powershell
   gradle wrapper --gradle-version 8.7 --distribution-type bin
   .\gradlew.bat --version
   .\gradlew.bat clean assembleDebug
   .\gradlew.bat testDebugUnitTest
   ```

7. In Android Studio select **File → Sync Project with Gradle Files**, then **Build → Make Project**.

## If Android Studio still shows the Gradle source ZIP warning

The failing `gradle-9.0.0-src.zip` request in the original log is a Gradle source archive requested by IDE/Kotlin DSL tooling. It is separate from the Gradle runtime ZIP. Once the project uses Gradle 8.7, the IDE may request `gradle-8.7-src.zip` for navigation. A DNS failure can still prevent that optional source download. Fix DNS/network access; do not change ICE application code to address it.

## Build verification status

This archive has not been compiled in this environment. A successful build cannot be guaranteed until Gradle and Maven dependencies are reachable and the project is built on the target Windows/Android Studio setup. The existing GitHub Actions workflow already selects Gradle 8.7 and JDK 17.
