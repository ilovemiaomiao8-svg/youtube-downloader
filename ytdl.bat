@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul

set "PROJECT_DIR=%~dp0"
set "JAR_PATH=%PROJECT_DIR%target\youtube-downloader-1.1.0.jar"

set "JAVA_EXE="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (
    set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
)
if not defined JAVA_EXE (
    for /f "delims=" %%I in ('where java.exe 2^>nul') do (
        if not defined JAVA_EXE set "JAVA_EXE=%%I"
    )
)
if not defined JAVA_EXE (
    for /d %%D in ("C:\Dev\Java\jdk-21*" "C:\Program Files\Java\jdk-21*" "C:\Program Files\Eclipse Adoptium\jdk-21*" "%USERPROFILE%\.jdks\*21*") do (
        if not defined JAVA_EXE if exist "%%~fD\bin\java.exe" set "JAVA_EXE=%%~fD\bin\java.exe"
    )
)
if not defined JAVA_EXE (
    echo [ERROR] Could not locate java.exe ^(JDK 21+^).
    exit /b 1
)

if not exist "%JAR_PATH%" (
    echo [INFO] Executable JAR not found. Building with Maven...
    set "MVN_CMD=mvn"
    if defined MAVEN_HOME if exist "%MAVEN_HOME%\bin\mvn.cmd" (
        set "MVN_CMD=%MAVEN_HOME%\bin\mvn.cmd"
    ) else (
        for /d %%M in ("C:\Dev\Java\apache-maven-*") do (
            if exist "%%~fM\bin\mvn.cmd" set "MVN_CMD=%%~fM\bin\mvn.cmd"
        )
    )
    pushd "%PROJECT_DIR%"
    call "!MVN_CMD!" package -DskipTests
    if errorlevel 1 (
        popd
        echo [ERROR] Maven build failed. Please verify JDK 21 and Maven are installed.
        exit /b 1
    )
    popd
)

"%JAVA_EXE%" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar "%JAR_PATH%" %*
exit /b %ERRORLEVEL%
