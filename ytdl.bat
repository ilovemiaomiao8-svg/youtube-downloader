@echo off
setlocal
chcp 65001 >nul

set "PROJECT_DIR=%~dp0"
set "JAR_PATH=%PROJECT_DIR%target\youtube-downloader-1.1.0.jar"

if not exist "%JAR_PATH%" (
    echo [INFO] Executable JAR not found. Building with Maven...
    pushd "%PROJECT_DIR%"
    call mvn package -DskipTests
    if errorlevel 1 (
        popd
        echo [ERROR] Maven build failed. Please verify JDK 8 and Maven are installed.
        exit /b 1
    )
    popd
)

java -Dfile.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar "%JAR_PATH%" %*
exit /b %ERRORLEVEL%
