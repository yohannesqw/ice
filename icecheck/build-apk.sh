#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="$HOME/workspace/toolchain/jdk"
export ANDROID_HOME="$HOME/workspace/toolchain/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="$HOME/workspace/.gradle-home"
# Match the JVM options Gradle would use for its daemon so --no-daemon runs
# the build in this process (the sandbox blocks Java loopback TCP sockets),
# and resolve dependencies from ../local-maven (see fetch-dependencies.py)
# because Java processes also cannot reach the network directly here.
export GRADLE_OPTS='--add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.prefs/java.util.prefs=ALL-UNNAMED --add-opens=java.base/java.nio.charset=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED -Xmx2048m -Dfile.encoding=UTF-8 -Duser.country=US -Duser.language=en -Duser.variant'
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY
exec "$HOME/workspace/toolchain/gradle-8.7/bin/gradle" --no-daemon --offline "$@"
