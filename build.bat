@echo off
setlocal EnableDelayedExpansion
pushd "%~dp0"

set "MVN_CMD=mvn"
if defined MAVEN_HOME if exist "%MAVEN_HOME%\bin\mvn.cmd" (
    set "MVN_CMD=%MAVEN_HOME%\bin\mvn.cmd"
) else (
    for /d %%M in ("C:\Dev\Java\apache-maven-*") do (
        if exist "%%~fM\bin\mvn.cmd" set "MVN_CMD=%%~fM\bin\mvn.cmd"
    )
)

call "!MVN_CMD!" clean package
set "EXIT_CODE=%ERRORLEVEL%"
popd
exit /b %EXIT_CODE%
