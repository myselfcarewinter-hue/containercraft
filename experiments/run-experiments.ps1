# ContainerCraft: ResilienceLab - controlled experiments (spec section 25), Phase 8.
#
# Runs every experiment with fixed seeds and writes reports (JSON + CSV), console outputs (.txt)
# and charts (SVG) to experiments\results\. Everything is simulated (virtual time); no operating-system
# process is started. Run from the project folder after building the jar:
#
#   powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
#   powershell -ExecutionPolicy Bypass -File .\experiments\run-experiments.ps1
#
# The results folder must not exist yet (results are never overwritten or mixed): delete or rename it
# to run again. Same jar + same script = the same numbers (except the measured scheduling latency).

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'target\containercraft-0.1.0-SNAPSHOT.jar'
$out = Join-Path $PSScriptRoot 'results'
if (-not (Test-Path $jar)) { throw "jar not found: $jar (build it first)" }
if (Test-Path $out) { throw "$out already exists; delete or rename it to run the experiments again" }
New-Item -ItemType Directory -Force $out | Out-Null

$runs = 10
$strategies = @('always:delay=1s', 'backoff:initial=1s,max=30s,attempts=5', 'circuit-breaker:threshold=3,window=60s,cooldown=30s')
$compare = @()
foreach ($s in $strategies) { $compare += @('--compare', $s) }

function Invoke-CC([string]$name, [string[]]$arguments) {
    Write-Host "== $name : java -jar containercraft.jar $($arguments -join ' ')"
    $text = & java -jar $jar @arguments 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { $text | Write-Host; throw "$name failed with exit code $LASTEXITCODE" }
    # UTF-8 without BOM (Out-File -Encoding utf8 in Windows PowerShell 5.1 would add one).
    [System.IO.File]::WriteAllLines((Join-Path $out "$name.txt"), [string[]]$text)
}

# E1: a transient crash loop (8 kills of one instance) plus random crashes and background failures.
Invoke-CC 'E1-transient-crash-loop' (@('compare', '--workloads', '3', '--instances', '2', '--duration', '30m',
    '--startup', '2s', '--failure', 'random:mttf=10m',
    '--scenario', 'repeated-failure:target=svc-1-1,times=8,every=5s,at=2m',
    '--scenario', 'random-crash:p=0.005,every=10s',
    '--runs', "$runs", '--seed', '1000', '--report-dir', $out, '--id', 'E1-transient-crash-loop') + $compare)

# E2: frequent independent crashes only (each run fails after an exponential time, mean 2 min).
Invoke-CC 'E2-random-failures' (@('compare', '--workloads', '3', '--instances', '2', '--duration', '30m',
    '--startup', '2s', '--failure', 'random:mttf=2m',
    '--runs', "$runs", '--seed', '2000', '--report-dir', $out, '--id', 'E2-random-failures') + $compare)

# E3: every instance crash-loops for the first 5 minutes (crashes 3 s after each start), then the fault ends.
Invoke-CC 'E3-five-minute-fault' (@('compare', '--workloads', '2', '--instances', '2', '--duration', '20m',
    '--startup', '2s', '--failure', 'crash-loop:after=3s,until=5m',
    '--runs', "$runs", '--seed', '3000', '--report-dir', $out, '--id', 'E3-five-minute-fault') + $compare)

# Recommendations for the three experiments (balanced weights, and lowest downtime).
foreach ($e in @('E1-transient-crash-loop', 'E2-random-failures', 'E3-five-minute-fault')) {
    Invoke-CC "$e-recommend-balanced" @('recommend', '--report', (Join-Path $out "$e.json"))
    Invoke-CC "$e-recommend-fewest-restarts" @('recommend', '--report', (Join-Path $out "$e.json"), '--weights', 'fewest-restarts')
}

# S1-S3: the three schedulers at light, medium and heavy load (4 nodes, 12000m CPU / 24576 MB in total).
Invoke-CC 'S1-schedulers-8-requests' @('compare-schedulers', '--requests', '8', '--runs', "$runs", '--seed', '4000',
    '--report-dir', $out, '--id', 'S1-schedulers-8-requests')
Invoke-CC 'S2-schedulers-12-requests' @('compare-schedulers', '--requests', '12', '--runs', "$runs", '--seed', '4000',
    '--report-dir', $out, '--id', 'S2-schedulers-12-requests')
Invoke-CC 'S3-schedulers-16-requests' @('compare-schedulers', '--requests', '16', '--runs', "$runs", '--seed', '4000',
    '--report-dir', $out, '--id', 'S3-schedulers-16-requests')

# Charts from every report.
Get-ChildItem $out -Filter '*.json' | ForEach-Object {
    & java -jar $jar chart $_.FullName --out (Join-Path $out 'charts') | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "chart failed for $($_.Name)" }
}

# 'java -version' prints to stderr; Windows PowerShell 5.1 would treat that as an error under 'Stop'.
$ErrorActionPreference = 'Continue'
$java = (& java -version 2>&1 | ForEach-Object { "$_" } | Select-Object -First 1)
$ErrorActionPreference = 'Stop'
@"
ContainerCraft experiments
created: $((Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ'))
java: $java
jar: $jar
runs per strategy/scheduler: $runs
strategies: $($strategies -join ' | ')
"@ | ForEach-Object { [System.IO.File]::WriteAllText((Join-Path $out 'RUN-INFO.txt'), $_ + "`n") }
Write-Host "done: results in $out"
