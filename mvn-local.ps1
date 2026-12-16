# mvn-local.ps1 - runs Maven for this project without installing it system-wide.
# First run downloads Apache Maven 3.9.11 from Maven Central into %USERPROFILE%\.m2\maven (about 9 MB).
# Usage (from the containercraft folder):
#   powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
#   powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
$ErrorActionPreference = "Stop"
$version  = "3.9.11"
$baseDir  = Join-Path $env:USERPROFILE ".m2\maven"
$mavenDir = Join-Path $baseDir "apache-maven-$version"
$mvnCmd   = Join-Path $mavenDir "bin\mvn.cmd"

if (-not (Test-Path $mvnCmd)) {
    New-Item -ItemType Directory -Force -Path $baseDir | Out-Null
    $zip = Join-Path $baseDir "apache-maven-$version-bin.zip"
    $url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip"
    Write-Host "Downloading Maven $version from $url"
    Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $baseDir -Force
    Remove-Item $zip
}

if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem "C:\Program Files\Java" -Directory -Filter "jdk-*" -ErrorAction SilentlyContinue |
           Sort-Object Name -Descending | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName; Write-Host "JAVA_HOME set to $env:JAVA_HOME for this run" }
    else { Write-Error "No JDK found. Install JDK 21+ and set JAVA_HOME." }
}

& $mvnCmd @args
exit $LASTEXITCODE
