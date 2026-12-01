#!/bin/sh

##############################################################################
# Gradle start up script for UN*X
##############################################################################

APP_HOME=$( cd "${APP_HOME:-./}" && pwd -P ) || exit

if [ -f "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" ]; then
    exec java -Xmx64m -Xms64m \
        -Dorg.gradle.appname="gradlew" \
        -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \
        org.gradle.wrapper.GradleWrapperMain "$@"
elif command -v gradle >/dev/null 2>&1; then
    exec gradle "$@"
else
    echo "ERROR: gradle-wrapper.jar not found and 'gradle' is not in PATH."
    echo "Open the project in Android Studio or run 'gradle wrapper --gradle-version 8.5'."
    exit 1
fi
