@echo off
setlocal EnableExtensions
rem ============================================================
rem  fkl-hub packaging script (Windows)
rem  Tomcat-style universal package: the same folder runs on Windows
rem  (bin\fkl-hub.bat) and Linux (bin/fkl-hub.sh).
rem  Target needs Java 17+ unless built with --with-runtime.
rem  Output:
rem    <fk-root>\distribution\fkl-hub\fkl-hub-0.1.0-universal\
rem    <fk-root>\distribution\fkl-hub\fkl-hub-0.1.0-universal.zip
rem  Layout: bin\ app\ fk\ [runtime\<os>-<arch>\]
rem  Prerequisite: <fk-root>\target\webGamelistOper-2.1.jar exists
rem                (fk-root is the parent folder of this repository;
rem                 run "mvn clean package" there first)
rem  Usage: build-hub.bat [--skip-maven] [--with-runtime]
rem ============================================================

set "HUB_DIR=%~dp0"
pushd "%HUB_DIR%.." >nul
set "FK_ROOT=%CD%"

set "APP_NAME=fkl-hub"
set "APP_VERSION=0.1.0"
set "HUB_JAR=hub-app-%APP_VERSION%.jar"
set "FK_JAR=webGamelistOper-2.1.jar"
set "TARGET_DIR=%HUB_DIR%hub-app\target"
set "STAGE_ROOT=%HUB_DIR%target\universal"
set "STAGE_DIR=%STAGE_ROOT%\%APP_NAME%"
set "RUNTIME_DIR=%HUB_DIR%target\jlink-runtime"
set "DIST_DIR=%FK_ROOT%\distribution\fkl-hub"
set "PKG_NAME=%APP_NAME%-%APP_VERSION%-universal"
set "OUT_DIR=%DIST_DIR%\%PKG_NAME%"
set "ZIP_FILE=%DIST_DIR%\%PKG_NAME%.zip"
set "SKIP_MAVEN="
set "WITH_RUNTIME="

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--skip-maven" (
    set "SKIP_MAVEN=1"
    shift
    goto :parse
)
if /i "%~1"=="--with-runtime" (
    set "WITH_RUNTIME=1"
    shift
    goto :parse
)
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="--help" goto :usage
echo [ERROR] Unknown argument: %~1
goto :usage_fail
:parsed

rem ---- locate Maven ----
set "MVN_CMD=mvn"
where mvn >nul 2>nul
if errorlevel 1 if exist "C:\apache-maven-3.9.16\bin\mvn.cmd" set "MVN_CMD=C:\apache-maven-3.9.16\bin\mvn.cmd"

echo.
if defined SKIP_MAVEN (
    echo [1/5] Skip Maven build
) else (
    echo [1/5] Maven build fkl-hub...
    call "%MVN_CMD%" -q -DskipTests -f "%HUB_DIR%pom.xml" clean package
    if errorlevel 1 (
        echo [ERROR] Maven build failed
        goto :fail
    )
)

if not exist "%TARGET_DIR%\%HUB_JAR%" (
    echo [ERROR] Missing %TARGET_DIR%\%HUB_JAR%
    goto :fail
)
if not exist "%FK_ROOT%\target\%FK_JAR%" (
    echo [ERROR] Missing FK jar %FK_ROOT%\target\%FK_JAR%, run "mvn clean package" at FK root first
    goto :fail
)
if not exist "%HUB_DIR%bin\fkl-hub.bat" (
    echo [ERROR] Missing launcher %HUB_DIR%bin\fkl-hub.bat
    goto :fail
)
if not exist "%HUB_DIR%bin\fkl-hub.sh" (
    echo [ERROR] Missing launcher %HUB_DIR%bin\fkl-hub.sh
    goto :fail
)

echo.
echo [2/5] Assemble universal package folder ^(app + bin + fk^)...
if exist "%STAGE_ROOT%" rmdir /s /q "%STAGE_ROOT%"
mkdir "%STAGE_DIR%\app" "%STAGE_DIR%\bin" "%STAGE_DIR%\fk\data\database" "%STAGE_DIR%\fk\data\rom-db\metadat" "%STAGE_DIR%\fk\data\rom-db\rdb" "%STAGE_DIR%\fk\data\input" "%STAGE_DIR%\fk\data\work" "%STAGE_DIR%\fk\logs"
copy /y "%TARGET_DIR%\%HUB_JAR%" "%STAGE_DIR%\app\" >nul
copy /y "%HUB_DIR%bin\fkl-hub.bat" "%STAGE_DIR%\bin\" >nul
copy /y "%HUB_DIR%bin\fkl-hub.sh" "%STAGE_DIR%\bin\" >nul
copy /y "%FK_ROOT%\target\%FK_JAR%" "%STAGE_DIR%\fk\" >nul
if exist "%FK_ROOT%\data\rules" xcopy "%FK_ROOT%\data\rules\*" "%STAGE_DIR%\fk\data\rules\" /E /I /Y /Q >nul
if exist "%FK_ROOT%\data\themes" xcopy "%FK_ROOT%\data\themes\*" "%STAGE_DIR%\fk\data\themes\" /E /I /Y /Q >nul
if exist "%HUB_DIR%README.md" copy /y "%HUB_DIR%README.md" "%STAGE_DIR%\" >nul
if exist "%HUB_DIR%LICENSE" copy /y "%HUB_DIR%LICENSE" "%STAGE_DIR%\" >nul
rem Make sure the packaged shell launcher keeps LF line endings
powershell -NoProfile -Command "$p='%STAGE_DIR%\bin\fkl-hub.sh'; $t=[IO.File]::ReadAllText($p); if($t.Contains([char]13)){ [IO.File]::WriteAllText($p, $t.Replace([char]13, ''), (New-Object Text.UTF8Encoding($false))) }"
if errorlevel 1 (
    echo [ERROR] Failed to normalize fkl-hub.sh line endings
    goto :fail
)

echo.
if not defined WITH_RUNTIME goto :skip_runtime
echo [3/5] jlink runtime ^(bundled JRE for win-x64^)...
call :locate_jdk
if errorlevel 1 (
    echo [ERROR] JDK 17 not found ^(jlink required^), please set JAVA_HOME
    goto :fail
)
if exist "%RUNTIME_DIR%" rmdir /s /q "%RUNTIME_DIR%"
"%JAVA_BIN%\jlink.exe" --add-modules ALL-MODULE-PATH --strip-debug --no-header-files --no-man-pages --compress=2 --output "%RUNTIME_DIR%"
if errorlevel 1 (
    echo [ERROR] jlink failed
    goto :fail
)
if not exist "%STAGE_DIR%\runtime" mkdir "%STAGE_DIR%\runtime"
move "%RUNTIME_DIR%" "%STAGE_DIR%\runtime\win-x64" >nul
if errorlevel 1 (
    echo [ERROR] Failed to move runtime into stage folder
    goto :fail
)
goto :step4
:skip_runtime
echo [3/5] Skip bundled runtime ^(target needs Java 17+; add --with-runtime to bundle win-x64^)
:step4

echo.
echo [4/5] Publish folder to distribution...
if exist "%OUT_DIR%" rmdir /s /q "%OUT_DIR%"
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
xcopy "%STAGE_DIR%" "%OUT_DIR%\" /E /I /Y /Q >nul
if errorlevel 1 (
    echo [ERROR] Failed to copy package folder
    goto :fail
)

echo.
echo [5/5] Create zip...
if exist "%ZIP_FILE%" del /f /q "%ZIP_FILE%"
powershell -NoProfile -Command "Compress-Archive -Path '%OUT_DIR%' -DestinationPath '%ZIP_FILE%' -Force"
if errorlevel 1 (
    echo [ERROR] zip failed
    goto :fail
)

echo.
echo Build complete:
echo   Folder: %OUT_DIR%
echo   Zip:    %ZIP_FILE%
echo   Windows: bin\fkl-hub.bat  ^(Java 17+ required unless built with --with-runtime^)
echo   Linux:   sh bin/fkl-hub.sh  ^(needs Java 17+ or runtime\linux-^<arch^>^)
popd
exit /b 0

:locate_jdk
set "JAVA_BIN="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jlink.exe" set "JAVA_BIN=%JAVA_HOME%\bin"
if not defined JAVA_BIN if exist "C:\Program Files\Java\jdk-17\bin\jlink.exe" set "JAVA_BIN=C:\Program Files\Java\jdk-17\bin"
if not defined JAVA_BIN (
    for /f "tokens=2 delims==" %%a in ('java -XshowSettings:properties -version 2^>^&1 ^| findstr /i "java.home"') do (
        for /f "tokens=* delims= " %%b in ("%%a") do if exist "%%b\bin\jlink.exe" set "JAVA_BIN=%%b\bin"
    )
)
if not defined JAVA_BIN (
    for /f "delims=" %%i in ('where jlink 2^>nul') do if not defined JAVA_BIN set "JAVA_BIN=%%~dpi"
)
if not defined JAVA_BIN exit /b 1
exit /b 0

:usage
echo Usage: build-hub.bat [--skip-maven] [--with-runtime]
echo   --skip-maven    skip mvn clean package and reuse the existing hub-app jar
echo   --with-runtime  bundle a jlink JRE for Windows x64 under runtime\win-x64
popd
exit /b 0

:usage_fail
echo Usage: build-hub.bat [--skip-maven] [--with-runtime]
popd
exit /b 1

:fail
popd
exit /b 1
