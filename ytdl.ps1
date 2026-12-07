[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$JarPath = Join-Path $ProjectDir "target\youtube-downloader-1.1.0.jar"

if (-not (Test-Path $JarPath)) {
    Write-Host "[INFO] Executable JAR not found. Building with Maven..."
    Push-Location $ProjectDir
    try {
        & mvn package -DskipTests
        if ($LASTEXITCODE -ne 0) {
            Write-Error "Maven build failed. Please verify JDK 8 and Maven are installed."
            exit $LASTEXITCODE
        }
    } finally {
        Pop-Location
    }
}

& java "-Dfile.encoding=UTF-8" "-Dsun.stdout.encoding=UTF-8" "-Dsun.stderr.encoding=UTF-8" "-Djava.net.useSystemProxies=true" -jar $JarPath @args
exit $LASTEXITCODE
