@echo off
setlocal EnableDelayedExpansion
pushd "%~dp0"

set "MVN_CMD="
if defined MAVEN_HOME if exist "%MAVEN_HOME%\bin\mvn.cmd" (
    set "MVN_CMD=%MAVEN_HOME%\bin\mvn.cmd"
)
if not defined MVN_CMD if defined M2_HOME if exist "%M2_HOME%\bin\mvn.cmd" (
    set "MVN_CMD=%M2_HOME%\bin\mvn.cmd"
)
if not defined MVN_CMD (
    for /f "delims=" %%I in ('where mvn.cmd 2^>nul') do (
        if not defined MVN_CMD set "MVN_CMD=%%~fI"
    )
)
if not defined MVN_CMD (
    for /f "delims=" %%I in ('where mvn 2^>nul') do (
        if not defined MVN_CMD set "MVN_CMD=%%~fI"
    )
)
if not defined MVN_CMD (
    for /d %%M in ("C:\Dev\Java\apache-maven-*") do (
        if not defined MVN_CMD if exist "%%~fM\bin\mvn.cmd" set "MVN_CMD=%%~fM\bin\mvn.cmd"
    )
)
if not defined MVN_CMD (
    echo [ERROR] Could not locate Maven executable mvn or mvn.cmd.
    popd
    exit /b 1
)

echo [INFO] Using Maven: !MVN_CMD!
call "!MVN_CMD!" clean package
set "EXIT_CODE=!ERRORLEVEL!"
popd
exit /b !EXIT_CODE!
