#!/usr/bin/env sh
##############################################################################
##
##  Gradle start up script for UN*X
##
##############################################################################

APP_HOME=$(cd "${0%/*}" && pwd -P)
JAVA_EXE=${JAVA_HOME:+$JAVA_HOME/bin/java}
if [ -z "$JAVA_EXE" ]; then JAVA_EXE=java; fi
exec "$JAVA_EXE" -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"