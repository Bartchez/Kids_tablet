@echo off
setlocal

set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.

if exist "%DIRNAME%gradle\wrapper\gradle-wrapper.jar" (
    java -Xmx64m -Xms64m -Dorg.gradle.appname="gradlew" -classpath "%DIRNAME%gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
    exit /b %ERRORLEVEL%
)

where gradle >nul 2>nul
if %ERRORLEVEL% EQU 0 (
    gradle %*
    exit /b %ERRORLEVEL%
)

echo ERROR: gradle-wrapper.jar not found and gradle is not in PATH.
echo Open this project in Android Studio or run: gradle wrapper --gradle-version 8.5
exit /b 1
