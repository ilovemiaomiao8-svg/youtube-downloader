@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
pushd "%~dp0"

set "SKIP_BUILD=0"
if /i "%~1"=="--skip-build" set "SKIP_BUILD=1"

rem 1. Locate JDK 21+ (java, jlink, jpackage)
set "JDK_HOME="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jpackage.exe" (
    set "JDK_HOME=%JAVA_HOME%"
)
if not defined JDK_HOME (
    for /f "delims=" %%I in ('where jpackage.exe 2^>nul') do (
        if not defined JDK_HOME (
            for %%P in ("%%~dpI..") do set "JDK_HOME=%%~fP"
        )
    )
)
if not defined JDK_HOME (
    for /d %%D in ("C:\Dev\Java\jdk-21*" "C:\Program Files\Java\jdk-21*" "C:\Program Files\Eclipse Adoptium\jdk-21*" "%USERPROFILE%\.jdks\*21*") do (
        if not defined JDK_HOME if exist "%%~fD\bin\jpackage.exe" set "JDK_HOME=%%~fD"
    )
)
if not defined JDK_HOME (
    echo [ERROR] Could not locate JDK 21+ with jpackage.exe.
    popd
    exit /b 1
)

set "JLINK_EXE=%JDK_HOME%\bin\jlink.exe"
set "JPACKAGE_EXE=%JDK_HOME%\bin\jpackage.exe"

rem 2. Read project version from pom.xml
for /f "usebackq delims=" %%V in (`powershell -NoProfile -Command "[xml]$p = Get-Content 'pom.xml'; $p.project.version"`) do set "APP_VERSION=%%V"
if not defined APP_VERSION (
    echo [ERROR] Failed to read version from pom.xml.
    popd
    exit /b 1
)

echo ========================================================================
echo   Building Windows Portable Package: DownloadStudio v%APP_VERSION%
echo   JDK: %JDK_HOME%
echo ========================================================================

rem 3. Build Fat JAR (unless --skip-build)
if "%SKIP_BUILD%"=="0" (
    call build.bat
    if errorlevel 1 (
        echo [ERROR] Maven build failed.
        popd
        exit /b 1
    )
)

set "FAT_JAR=target\youtube-downloader-%APP_VERSION%.jar"
if not exist "%FAT_JAR%" (
    echo [ERROR] Fat JAR not found: %FAT_JAR%
    popd
    exit /b 1
)

rem 4. Prepare clean staging dirs
set "STAGE_INPUT=target\portable-input"
set "STAGE_RUNTIME=target\portable-runtime"
set "STAGE_LAUNCHER=target\portable-cli.properties"
set "OUT_DIR=dist"
set "APP_NAME=DownloadStudio"
set "ZIP_NAME=%APP_NAME%-%APP_VERSION%-windows-portable.zip"
set "ZIP_PATH=%OUT_DIR%\%ZIP_NAME%"

if exist "%STAGE_INPUT%" rmdir /s /q "%STAGE_INPUT%"
if exist "%STAGE_RUNTIME%" rmdir /s /q "%STAGE_RUNTIME%"
if exist "%OUT_DIR%\%APP_NAME%" rmdir /s /q "%OUT_DIR%\%APP_NAME%"
if exist "%ZIP_PATH%" del /f /q "%ZIP_PATH%"
if exist "%ZIP_PATH%.sha256" del /f /q "%ZIP_PATH%.sha256"

mkdir "%STAGE_INPUT%"
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"
copy /y "%FAT_JAR%" "%STAGE_INPUT%\" >nul

rem 5. Build trimmed embedded Java 21 runtime via jlink
echo [INFO] Creating trimmed Java 21 runtime image with jlink...
set "JLINK_MODULES=java.base,java.desktop,java.logging,java.management,java.naming,java.net.http,java.prefs,java.sql,java.xml,jdk.charsets,jdk.crypto.cryptoki,jdk.crypto.ec,jdk.httpserver,jdk.jfr,jdk.unsupported,jdk.zipfs"
"%JLINK_EXE%" ^
    --add-modules "%JLINK_MODULES%" ^
    --strip-debug ^
    --no-header-files ^
    --no-man-pages ^
    --compress=zip-6 ^
    --output "%STAGE_RUNTIME%"
if errorlevel 1 (
    echo [ERROR] jlink failed.
    popd
    exit /b 1
)

rem 6. Define optional console CLI launcher alongside GUI launcher
> "%STAGE_LAUNCHER%" echo win-console=true

rem 7. Assemble zero-dependency Windows portable app-image via jpackage
echo [INFO] Assembling portable app-image with jpackage...
"%JPACKAGE_EXE%" ^
    --type app-image ^
    --name "%APP_NAME%" ^
    --app-version "%APP_VERSION%" ^
    --vendor "Download Studio" ^
    --description "All-in-One Video, HTTP, BitTorrent & Synology NAS Downloader" ^
    --input "%STAGE_INPUT%" ^
    --main-jar "youtube-downloader-%APP_VERSION%.jar" ^
    --main-class "com.ytdl.Main" ^
    --runtime-image "%STAGE_RUNTIME%" ^
    --java-options "-Dfile.encoding=UTF-8" ^
    --java-options "-Djava.net.useSystemProxies=true" ^
    --add-launcher "ytdl-cli=%STAGE_LAUNCHER%" ^
    --dest "%OUT_DIR%"
if errorlevel 1 (
    echo [ERROR] jpackage failed.
    popd
    exit /b 1
)

rem Include concise README pointer in portable folder
> "%OUT_DIR%\%APP_NAME%\README-PORTABLE.txt" (
    echo Download Studio v%APP_VERSION% ^(Windows Portable^)
    echo ==================================================
    echo - Double-click DownloadStudio.exe to launch the Desktop GUI ^(no Java install needed^).
    echo - Use ytdl-cli.exe in PowerShell/CMD for CLI ^& interactive terminal mode.
    echo - Your settings, NAS credentials, and tasks are stored in %%USERPROFILE%%\.ytdl\
    echo   and are automatically preserved when upgrading to a newer portable ZIP.
)

rem 8. Compress portable folder to ZIP and generate SHA-256 checksum
echo [INFO] Compressing portable archive %ZIP_PATH% ...
powershell -NoProfile -Command "Compress-Archive -Path '%OUT_DIR%\%APP_NAME%' -DestinationPath '%ZIP_PATH%' -CompressionLevel Optimal -Force"
if errorlevel 1 (
    echo [ERROR] Failed to create portable ZIP archive.
    popd
    exit /b 1
)

powershell -NoProfile -Command "$h = (Get-FileHash -Algorithm SHA256 '%ZIP_PATH%').Hash.ToLowerInvariant(); \"$h  %ZIP_NAME%\" | Out-File -FilePath '%ZIP_PATH%.sha256' -Encoding ascii -NoNewline"

echo.
echo [OK] Portable build ready!
echo      Folder   : %OUT_DIR%\%APP_NAME%\DownloadStudio.exe
echo      Archive  : %ZIP_PATH%
echo      Checksum : %ZIP_PATH%.sha256
popd
exit /b 0
