# Builds the Windows installer of the ContainerCraft desktop app with jpackage (JDK 21+).
#
#   powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1               # .msi (needs WiX)
#   powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1 -Type app-image  # folder with ContainerCraft.exe, no WiX
#   add -SkipBuild to reuse target\containercraft-0.1.0-SNAPSHOT.jar
#
# The result goes to dist\ (not target, so mvn clean does not delete it). The installed app:
#   - starts the desktop app (the launcher passes "gui");
#   - brings its own Java runtime (only the modules the app needs, found with jdeps);
#   - keeps its data in %USERPROFILE%\ContainerCraft\data (the install folder is read-only);
#   - has the samples (ticker.py, flaky.py, Hello.java) in <install>\app\samples for "Use an example".
# The .msi installs for the current user (no administrator rights), adds a Start menu entry and a
# desktop shortcut, and lets the user choose the folder. A .msi needs the WiX Toolset: jpackage of
# JDK 21-23 uses WiX 3 (candle.exe/light.exe on PATH), JDK 24+ also accepts WiX 4/5 ("wix" on PATH).

param(
    [ValidateSet('msi', 'exe', 'app-image')]
    [string]$Type = 'msi',
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$version = '0.1.2'                                   # jpackage needs a numeric version
$jarName = 'containercraft-0.1.0-SNAPSHOT.jar'
# Fixed id so a newer .msi upgrades an installed older one instead of installing twice.
$upgradeUuid = '6b1f3c2e-8d4a-4f0e-9a51-3c7d2e9b8a10'
$modules = 'java.base,java.desktop,java.logging,java.prefs,java.sql,jdk.jfr,jdk.unsupported'

# --- find jpackage: JAVA_HOME, then PATH, then the JDK this project uses
$jpackage = $null
if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\jpackage.exe'))) {
    $jpackage = Join-Path $env:JAVA_HOME 'bin\jpackage.exe'
} elseif (Get-Command jpackage -ErrorAction SilentlyContinue) {
    $jpackage = (Get-Command jpackage).Source
} elseif (Test-Path 'C:\Program Files\Java\jdk-25\bin\jpackage.exe') {
    $jpackage = 'C:\Program Files\Java\jdk-25\bin\jpackage.exe'
}
if (-not $jpackage) { throw 'jpackage not found: install a JDK 21+ and set JAVA_HOME.' }
Write-Host "[installer] jpackage: $jpackage"

if ($Type -ne 'app-image') {
    # WiX 3 unpacked from the official binaries zip (no installer, no admin rights) is used if present;
    # it is added to PATH for this script only.
    $localWix = Join-Path $env:USERPROFILE '.wix\wix314'
    if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue) -and (Test-Path (Join-Path $localWix 'candle.exe'))) {
        $env:PATH = "$localWix;$env:PATH"
        Write-Host "[installer] WiX: $localWix"
    }
    $wix3 = Get-Command candle.exe -ErrorAction SilentlyContinue
    $wix4 = Get-Command wix.exe -ErrorAction SilentlyContinue
    if (-not $wix3 -and -not $wix4) {
        throw ('The WiX Toolset was not found on PATH (needed for a .' + $Type + '). Install it, open a new ' +
               'terminal and run this script again; or use -Type app-image (no WiX needed).')
    }
}

# --- build the jar (tests included) unless told not to
if (-not $SkipBuild) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $root 'mvn-local.ps1') -q clean package
    if ($LASTEXITCODE -ne 0) { throw 'Maven build failed.' }
}
$jar = Join-Path $root "target\$jarName"
if (-not (Test-Path $jar)) { throw "missing $jar (run without -SkipBuild)" }

# --- stage the input folder: the jar and the samples
$staging = Join-Path $root 'target\installer-input'
$dest = Join-Path $root 'dist'                      # outside target: mvn clean never touches it
if (Test-Path $staging) { Remove-Item -Recurse -Force $staging }
New-Item -ItemType Directory -Force $staging | Out-Null
New-Item -ItemType Directory -Force (Join-Path $staging 'samples') | Out-Null
Copy-Item $jar $staging
Copy-Item (Join-Path $root 'samples\*') (Join-Path $staging 'samples') -Include *.py, *.java, *.c
if ($Type -eq 'app-image' -and (Test-Path (Join-Path $dest 'ContainerCraft'))) {
    Remove-Item -Recurse -Force (Join-Path $dest 'ContainerCraft')
}
New-Item -ItemType Directory -Force $dest | Out-Null

$jpArgs = @(
    '--type', $Type,
    '--name', 'ContainerCraft',
    '--app-version', $version,
    '--vendor', 'ContainerCraft',
    '--description', 'Container Craft: a process supervisor with restart strategies, chaos tests and incident replay',
    '--input', $staging,
    '--main-jar', $jarName,
    '--main-class', 'com.containercraft.ContainerCraft',
    '--arguments', 'gui',
    '--add-modules', $modules,
    '--java-options', '-Dfile.encoding=UTF-8',
    '--java-options', '--enable-native-access=ALL-UNNAMED',
    '--icon', (Join-Path $PSScriptRoot 'containercraft.ico'),
    '--dest', $dest
)
if ($Type -ne 'app-image') {
    $jpArgs += @('--win-menu', '--win-menu-group', 'Container Craft', '--win-shortcut', '--win-dir-chooser',
               '--win-per-user-install', '--win-upgrade-uuid', $upgradeUuid)
}

Write-Host "[installer] building $Type in $dest ..."
& $jpackage @jpArgs
if ($LASTEXITCODE -ne 0) { throw "jpackage failed (exit code $LASTEXITCODE)." }
Get-ChildItem $dest | ForEach-Object { Write-Host ("[installer] " + $_.FullName) }
