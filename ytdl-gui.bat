@echo off
setlocal EnableDelayedExpansion

set "PROJECT_DIR=%~dp0"
set "JAR_PATH=%PROJECT_DIR%target\youtube-downloader-1.1.0.jar"

rem Resolve javaw.exe: 1) JAVA_HOME  2) PATH  3) common JDK 21 install locations
set "JAVAW_EXE="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javaw.exe" (
    set "JAVAW_EXE=%JAVA_HOME%\bin\javaw.exe"
)
if not defined JAVAW_EXE (
    for /f "delims=" %%I in ('where javaw.exe 2^>nul') do (
        if not defined JAVAW_EXE set "JAVAW_EXE=%%I"
    )
)
if not defined JAVAW_EXE (
    for /d %%D in ("C:\Dev\Java\jdk-21*" "C:\Program Files\Java\jdk-21*" "C:\Program Files\Eclipse Adoptium\jdk-21*" "%USERPROFILE%\.jdks\*21*") do (
        if not defined JAVAW_EXE if exist "%%~fD\bin\javaw.exe" set "JAVAW_EXE=%%~fD\bin\javaw.exe"
    )
)

if not defined JAVAW_EXE (
    echo [ERROR] Could not locate javaw.exe ^(JDK 21+^).
    echo Please set JAVA_HOME to your JDK 21 directory or add %%JAVA_HOME%%\bin to PATH.
    pause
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
        pause
        exit /b 1
    )
    popd
)

start "" "%JAVAW_EXE%" -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar "%JAR_PATH%" --gui %*
exit /b 0
