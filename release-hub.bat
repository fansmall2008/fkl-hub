@echo off
setlocal EnableExtensions
rem ============================================================
rem  fkl-hub GitHub Release script (Windows)
rem
rem  Usage: release-hub.bat ^<version^> [--skip-build] [--notes-file FILE] [--prerelease] [--draft]
rem  Example: release-hub.bat 0.2.0
rem           release-hub.bat v0.2.0 --notes-file docs\release-0.2.0.md --draft
rem
rem  Steps:
rem    1. Verify the version string is in sync across pom.xml, the three
rem       module poms, GuardianApp.java, HubInfo.java, build-hub.bat and build-hub.sh
rem    2. Build the self-contained package with build-hub.bat (unless --skip-build)
rem    3. Create the GitHub Release v<version> on fansmall2008/fkl-hub (or upload
rem       to it when it already exists) and attach fkl-hub-<version>-windows-x64.zip
rem       via the gh CLI; an existing asset with the same name is never overwritten
rem
rem  Prerequisites:
rem    - gh CLI installed and logged in (gh auth login)
rem    - local commits pushed to origin (the release tags the remote default branch)
rem ============================================================

set "ORIG_CWD=%CD%"
set "HUB_DIR=%~dp0"
pushd "%HUB_DIR%.." >nul
set "FK_ROOT=%CD%"
set "HUB_REPO=fansmall2008/fkl-hub"
set "APP_NAME=fkl-hub"
set "VERSION="
set "SKIP_BUILD="
set "NOTES_FILE="
set "EXTRA_FLAGS="
set "ARCHIVE="

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--skip-build" (
    set "SKIP_BUILD=1"
    shift
    goto :parse
)
if /i "%~1"=="--prerelease" (
    set "EXTRA_FLAGS=%EXTRA_FLAGS% --prerelease"
    shift
    goto :parse
)
if /i "%~1"=="--draft" (
    set "EXTRA_FLAGS=%EXTRA_FLAGS% --draft"
    shift
    goto :parse
)
if /i "%~1"=="--notes-file" (
    if "%~2"=="" (
        echo [ERROR] --notes-file requires a file path
        popd
        exit /b 1
    )
    set "NOTES_FILE=%~2"
    shift
    shift
    goto :parse
)
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="--help" goto :usage
if defined VERSION (
    echo [ERROR] Unexpected argument: %~1
    goto :usage_fail
)
set "VERSION=%~1"
shift
goto :parse

:parsed
if not defined VERSION (
    echo [ERROR] Missing version argument
    goto :usage_fail
)

rem ---- strip leading v ----
if /i "%VERSION:~0,1%"=="v" set "VERSION=%VERSION:~1%"
echo(%VERSION%| findstr /R /C:"^[0-9][0-9A-Za-z._-]*$" >nul
if errorlevel 1 (
    echo [ERROR] Invalid version: %VERSION%
    popd
    exit /b 1
)

rem ---- resolve relative --notes-file against the caller's working directory ----
if not defined NOTES_FILE goto :notes_resolved
if "%NOTES_FILE:~1,1%"==":" goto :notes_resolved
set "NOTES_FILE=%ORIG_CWD%\%NOTES_FILE%"
:notes_resolved

rem ---- 1/4 version consistency ----
echo.
echo [1/4] Checking version consistency for %VERSION% ...
powershell -NoProfile -Command "$v=$env:VERSION; $hub=$env:HUB_DIR; $q=[char]34; $checks=@( @('pom.xml', ('<version>'+$v+'</version>')), @('hub-ui\pom.xml', ('<version>'+$v+'</version>')), @('hub-agent\pom.xml', ('<version>'+$v+'</version>')), @('hub-app\pom.xml', ('<version>'+$v+'</version>')), @('hub-app\src\main\java\com\gamelist\guardian\GuardianApp.java', ('VERSION = '+$q+$v+$q)), @('hub-agent\src\main\java\com\fkl\hub\agent\HubInfo.java', ('VERSION = '+$q+$v+$q)), @('build-hub.bat', ('set '+$q+'APP_VERSION='+$v+$q)), @('build-hub.sh', ('APP_VERSION='+$q+$v+$q)) ); $bad=@(); foreach($c in $checks){ $p=Join-Path $hub $c[0]; if((-not (Test-Path -LiteralPath $p)) -or (-not (Select-String -LiteralPath $p -SimpleMatch -Pattern $c[1] -Quiet))){ $bad += ,$c } }; if($bad.Count -gt 0){ Write-Host '[ERROR] Version mismatch. Update the version in these files first:'; foreach($c in $bad){ Write-Host ('  - ' + $c[0] + '  (expected to contain: ' + $c[1] + ')') }; exit 1 } else { Write-Host ('[OK] Version ' + $v + ' found in all 8 locations') }"
if errorlevel 1 (
    popd
    exit /b 1
)

rem ---- 2/4 build ----
echo.
if defined SKIP_BUILD (
    echo [2/4] Skipping build ^(--skip-build^)
) else (
    echo [2/4] Building package with build-hub.bat ...
    call "%HUB_DIR%build-hub.bat"
    if errorlevel 1 (
        echo [ERROR] build-hub.bat failed
        popd
        exit /b 1
    )
)

rem ---- 3/4 locate artifact and check gh ----
set "ARCHIVE=%FK_ROOT%\distribution\fkl-hub\%APP_NAME%-%VERSION%-windows-x64.zip"
if not exist "%ARCHIVE%" (
    echo [ERROR] Missing package: %ARCHIVE%
    echo         Run build-hub.bat first, or check that APP_VERSION in build-hub.bat matches %VERSION%
    popd
    exit /b 1
)

where gh >nul 2>nul
if errorlevel 1 (
    echo [ERROR] GitHub CLI ^(gh^) not found. Install from https://cli.github.com/
    popd
    exit /b 1
)
gh auth status >nul 2>nul
if errorlevel 1 (
    echo [ERROR] gh is not authenticated. Run: gh auth login
    popd
    exit /b 1
)

set "TAG=v%VERSION%"
gh release view "%TAG%" -R "%HUB_REPO%" >nul 2>nul
if not errorlevel 1 (
    echo.
    echo [4/4] Release %TAG% already exists on %HUB_REPO%, uploading package ...
    gh release upload "%TAG%" "%ARCHIVE%" -R "%HUB_REPO%"
    if errorlevel 1 (
        echo [ERROR] gh release upload failed ^(asset %APP_NAME%-%VERSION%-windows-x64.zip may already exist^)
        popd
        exit /b 1
    )
    goto :done
)

rem ---- 4/4 create release ----
echo.
echo [4/4] Creating GitHub Release %TAG% on %HUB_REPO% ...
if defined NOTES_FILE (
    if not exist "%NOTES_FILE%" (
        echo [ERROR] Notes file not found: %NOTES_FILE%
        popd
        exit /b 1
    )
    gh release create "%TAG%" "%ARCHIVE%" -R "%HUB_REPO%" --title "%APP_NAME% %VERSION%" --notes-file "%NOTES_FILE%"%EXTRA_FLAGS%
) else (
    gh release create "%TAG%" "%ARCHIVE%" -R "%HUB_REPO%" --title "%APP_NAME% %VERSION%" --generate-notes%EXTRA_FLAGS%
)
if errorlevel 1 (
    echo [ERROR] gh release create failed
    popd
    exit /b 1
)

:done
echo.
echo Release published:
echo   %HUB_REPO%  %TAG%
echo   https://github.com/%HUB_REPO%/releases/tag/%TAG%
popd
exit /b 0

:usage
echo Usage: release-hub.bat ^<version^> [--skip-build] [--notes-file FILE] [--prerelease] [--draft]
echo   version        Version to release, e.g. 0.2.0 or v0.2.0
echo   --skip-build   Skip build-hub.bat and use the existing package
echo   --notes-file   File with release notes (default: GitHub auto-generated notes)
echo   --prerelease   Mark the release as a pre-release
echo   --draft        Create the release as a draft
popd
exit /b 0

:usage_fail
echo Usage: release-hub.bat ^<version^> [--skip-build] [--notes-file FILE] [--prerelease] [--draft]
popd
exit /b 1
