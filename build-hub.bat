@echo off
setlocal
rem ============================================================
rem  fkl-hub packaging script (Windows)
rem  Output (bundled JDK runtime, no Java required on target):
rem    <fk-root>\distribution\fkl-hub\fkl-hub\                    ready-to-run folder
rem    <fk-root>\distribution\fkl-hub\fkl-hub-0.1.0-windows-x64.zip
rem  Prerequisite: <fk-root>\target\webGamelistOper-2.1.jar exists
rem                (fk-root is the parent folder of this repository;
rem                 run "mvn clean package" there first)
rem  Usage: build-hub.bat [--skip-maven]
rem ============================================================

set "HUB_DIR=%~dp0"
pushd "%HUB_DIR%.." >nul
set "FK_ROOT=%CD%"

set "APP_NAME=fkl-hub"
set "APP_VERSION=0.1.0"
set "HUB_JAR=hub-app-%APP_VERSION%.jar"
set "FK_JAR=webGamelistOper-2.1.jar"
set "TARGET_DIR=%HUB_DIR%hub-app\target"
set "RUNTIME_DIR=%HUB_DIR%target\jlink-runtime"
set "JPACKAGE_INPUT=%HUB_DIR%target\jpackage-input"
set "DIST_DIR=%FK_ROOT%\distribution\fkl-hub"
set "OUT_DIR=%DIST_DIR%\%APP_NAME%"

rem ---- locate JDK 17 (jpackage / jlink) ----
set "JAVA_BIN="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jpackage.exe" set "JAVA_BIN=%JAVA_HOME%\bin"
if not defined JAVA_BIN if exist "C:\Program Files\Java\jdk-17\bin\jpackage.exe" set "JAVA_BIN=C:\Program Files\Java\jdk-17\bin"
if not defined JAVA_BIN (
    for /f "tokens=2 delims==" %%a in ('java -XshowSettings:properties -version 2^>^&1 ^| findstr /i "java.home"') do (
        for /f "tokens=* delims= " %%b in ("%%a") do if exist "%%b\bin\jpackage.exe" set "JAVA_BIN=%%b\bin"
    )
)
if not defined JAVA_BIN (
    for /f "delims=" %%i in ('where jpackage 2^>nul') do if not defined JAVA_BIN set "JAVA_BIN=%%~dpi"
)
if not defined JAVA_BIN (
    echo [ERROR] JDK 17 not found ^(jpackage/jlink required^), please set JAVA_HOME
    popd
    exit /b 1
)
echo [INFO] JDK: %JAVA_BIN%

rem ---- locate Maven ----
set "MVN_CMD=mvn"
where mvn >nul 2>nul
if errorlevel 1 if exist "C:\apache-maven-3.9.16\bin\mvn.cmd" set "MVN_CMD=C:\apache-maven-3.9.16\bin\mvn.cmd"

echo.
if /i "%~1"=="--skip-maven" (
    echo [1/5] Skip Maven build
) else (
    echo [1/5] Maven build fkl-hub...
    call "%MVN_CMD%" -q -DskipTests -f "%HUB_DIR%pom.xml" clean package
    if errorlevel 1 (
        echo [ERROR] Maven build failed
        popd
        exit /b 1
    )
)
if not exist "%TARGET_DIR%\%HUB_JAR%" (
    echo [ERROR] Missing %TARGET_DIR%\%HUB_JAR%
    popd
    exit /b 1
)
if not exist "%FK_ROOT%\target\%FK_JAR%" (
    echo [ERROR] Missing FK jar %FK_ROOT%\target\%FK_JAR%, run "mvn clean package" at FK root first
    popd
    exit /b 1
)

echo.
echo [2/5] jlink runtime ^(bundled JRE with java launcher, shared by hub and FK^)...
if exist "%RUNTIME_DIR%" rmdir /s /q "%RUNTIME_DIR%"
"%JAVA_BIN%\jlink.exe" --add-modules ALL-MODULE-PATH --strip-debug --no-header-files --no-man-pages --compress=2 --output "%RUNTIME_DIR%"
if errorlevel 1 (
    echo [ERROR] jlink failed
    popd
    exit /b 1
)

echo.
echo [3/5] jpackage app-image...
if exist "%OUT_DIR%" rmdir /s /q "%OUT_DIR%"
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
if exist "%JPACKAGE_INPUT%" rmdir /s /q "%JPACKAGE_INPUT%"
mkdir "%JPACKAGE_INPUT%"
copy /y "%TARGET_DIR%\%HUB_JAR%" "%JPACKAGE_INPUT%\" >nul
"%JAVA_BIN%\jpackage.exe" --type app-image --name "%APP_NAME%" --app-version "%APP_VERSION%" --vendor "Frontend-Killer" --input "%JPACKAGE_INPUT%" --main-jar "%HUB_JAR%" --main-class com.gamelist.guardian.GuardianApp --runtime-image "%RUNTIME_DIR%" --icon "%HUB_DIR%hub-app\packaging\guardian.ico" --java-options "-Dfile.encoding=UTF-8" --dest "%DIST_DIR%"
if errorlevel 1 (
    echo [ERROR] jpackage failed
    popd
    exit /b 1
)

echo.
echo [4/5] Assemble fk folder ^(FK jar + default rules/themes + empty data skeleton^)...
set "FK_DIR=%OUT_DIR%\fk"
mkdir "%FK_DIR%"
copy /y "%FK_ROOT%\target\%FK_JAR%" "%FK_DIR%\" >nul
if exist "%FK_ROOT%\data\rules" xcopy "%FK_ROOT%\data\rules\*" "%FK_DIR%\data\rules\" /E /I /Y >nul
if exist "%FK_ROOT%\data\themes" xcopy "%FK_ROOT%\data\themes\*" "%FK_DIR%\data\themes\" /E /I /Y >nul
mkdir "%FK_DIR%\data\database" 2>nul
mkdir "%FK_DIR%\data\rom-db\metadat" 2>nul
mkdir "%FK_DIR%\data\rom-db\rdb" 2>nul
mkdir "%FK_DIR%\data\input" 2>nul
mkdir "%FK_DIR%\data\work" 2>nul
mkdir "%FK_DIR%\logs" 2>nul

echo.
echo [5/5] Create zip...
powershell -NoProfile -Command "Compress-Archive -Path '%OUT_DIR%' -DestinationPath '%DIST_DIR%\%APP_NAME%-%APP_VERSION%-windows-x64.zip' -Force"
if errorlevel 1 (
    echo [ERROR] zip failed
    popd
    exit /b 1
)

echo.
echo Build complete:
echo   Folder: %OUT_DIR%
echo   Zip:    %DIST_DIR%\%APP_NAME%-%APP_VERSION%-windows-x64.zip
popd
exit /b 0
