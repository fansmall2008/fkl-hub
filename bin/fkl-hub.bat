@echo off
setlocal EnableExtensions
rem ============================================================
rem  fkl-hub launcher (Windows)
rem  Works with the Tomcat-style universal package layout:
rem    bin\fkl-hub.bat   bin\fkl-hub.sh   app\hub-app-*.jar   fk\
rem    (optional) runtime\<os>-<arch>\bin\java.exe
rem  Requires Java 17+ unless a bundled runtime is present.
rem  Usage: fkl-hub.bat [--minimized] [--bigscreen] [--fk-dir=DIR]
rem                      [--home=DIR] [--check-updates] [--version]
rem ============================================================

set "BIN_DIR=%~dp0"
for %%I in ("%BIN_DIR%..") do set "BASE=%%~fI"
set "APP_DIR=%BASE%\app"

set "HUB_JAR="
for %%J in ("%APP_DIR%\hub-app-*.jar") do if exist "%%~fJ" set "HUB_JAR=%%~fJ"
if not defined HUB_JAR (
    echo [ERROR] Missing hub-app-*.jar under "%APP_DIR%".
    pause
    exit /b 1
)

rem ---- locate Java: bundled runtime > JAVA_HOME > PATH ----
set "JAVA_GUI="
set "JAVA_CONSOLE="
for /d %%R in ("%BASE%\runtime\*") do (
    if exist "%%~fR\bin\javaw.exe" set "JAVA_GUI=%%~fR\bin\javaw.exe"
    if exist "%%~fR\bin\java.exe" set "JAVA_CONSOLE=%%~fR\bin\java.exe"
)
if not defined JAVA_GUI if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javaw.exe" set "JAVA_GUI=%JAVA_HOME%\bin\javaw.exe"
if not defined JAVA_CONSOLE if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_CONSOLE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_GUI for /f "delims=" %%i in ('where javaw 2^>nul') do if not defined JAVA_GUI set "JAVA_GUI=%%~fi"
if not defined JAVA_CONSOLE for /f "delims=" %%i in ('where java 2^>nul') do if not defined JAVA_CONSOLE set "JAVA_CONSOLE=%%~fi"
if not defined JAVA_GUI set "JAVA_GUI=%JAVA_CONSOLE%"
if not defined JAVA_CONSOLE set "JAVA_CONSOLE=%JAVA_GUI%"
if not defined JAVA_CONSOLE (
    echo [ERROR] Java 17+ was not found.
    echo         Install a JDK/JRE 17+, set JAVA_HOME, or put a runtime in "%BASE%\runtime\win-x64".
    pause
    exit /b 1
)

rem ---- verify Java 17+ ----
set "VER_FILE=%TEMP%\fkl-hub-java-version-%RANDOM%%RANDOM%.txt"
if not defined TEMP set "VER_FILE=%BASE%\fkl-hub-java-version-%RANDOM%%RANDOM%.txt"
"%JAVA_CONSOLE%" -version > "%VER_FILE%" 2>&1
set "JAVA_VER="
for /f "tokens=3" %%a in ('findstr /i "version" "%VER_FILE%" 2^>nul') do if not defined JAVA_VER set "JAVA_VER=%%~a"
del "%VER_FILE%" >nul 2>nul
set "JAVA_MAJOR="
if defined JAVA_VER for /f "tokens=1 delims=.-_+" %%m in ("%JAVA_VER%") do set "JAVA_MAJOR=%%m"
rem non-digit major (e.g. weird vendor string) -> treat as undetected
if defined JAVA_MAJOR for /f "delims=0123456789" %%x in ("%JAVA_MAJOR%") do set "JAVA_MAJOR="
if not defined JAVA_MAJOR (
    echo [ERROR] Failed to detect the Java version of "%JAVA_CONSOLE%".
    pause
    exit /b 1
)
if "%JAVA_MAJOR%"=="1" set "JAVA_MAJOR=0"
if %JAVA_MAJOR% LSS 17 (
    echo [ERROR] Java 17+ is required, but found Java %JAVA_VER% ^("%JAVA_CONSOLE%"^).
    echo         Set JAVA_HOME to a JDK/JRE 17+ or put a runtime in "%BASE%\runtime\win-x64".
    pause
    exit /b 1
)

rem ---- help / console modes ----
if "%~1"=="--help" goto :usage
if "%~1"=="-h" goto :usage
if "%~1"=="/?" goto :usage
if "%~1"=="--version" goto :foreground
if "%~1"=="--check-updates" goto :foreground

rem ---- GUI mode: launch detached with javaw (no console window) ----
start "" /D "%BASE%" "%JAVA_GUI%" %JAVA_OPTS% -Dfile.encoding=UTF-8 -Dfkl.base="%BASE%" -Dguardian.home="%BASE%" -Dhub.home="%BASE%" -cp "%APP_DIR%\*" com.gamelist.guardian.GuardianApp --home="%BASE%" %*
exit /b 0

:foreground
pushd "%BASE%"
"%JAVA_CONSOLE%" %JAVA_OPTS% -Dfile.encoding=UTF-8 -Dfkl.base="%BASE%" -Dguardian.home="%BASE%" -Dhub.home="%BASE%" -cp "%APP_DIR%\*" com.gamelist.guardian.GuardianApp --home="%BASE%" %*
set "RC=%ERRORLEVEL%"
popd
exit /b %RC%

:usage
echo Usage: fkl-hub.bat [options]
echo   --minimized        start minimized to system tray
echo   --bigscreen        start directly into big-screen mode
echo   --fk-dir=DIR       override the FK directory
echo   --home=DIR         override the home directory (default: package root)
echo   --check-updates    check GitHub Releases for updates and exit
echo   --version          print version and exit
exit /b 0
