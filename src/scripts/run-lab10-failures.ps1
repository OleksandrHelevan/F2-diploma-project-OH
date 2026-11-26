param(
    [ValidateSet('backend-instance', 'redis', 'read-replica', 'all')]
    [string]$Scenario = 'all',
    [int]$Vus = 50,
    [int]$InjectAfterSeconds = 25,
    [int]$OutageSeconds = 25,
    [int]$TotalSeconds = 80
)

. "$PSScriptRoot\lab-k6.ps1"

$OutDir = 'lab10'
$ResultsDir = Join-Path $script:SrcDir "results\$OutDir"
New-Item -ItemType Directory -Force $ResultsDir | Out-Null

function Start-Probe([string]$File, [string]$Token) {
    Set-Content -Path $File -Value 'second,status,ms' -Encoding utf8
    Start-Job -ArgumentList $File, $Token -ScriptBlock {
        param($Target, $AccessToken)
        $started = Get-Date
        while ($true) {
            $watch = [Diagnostics.Stopwatch]::StartNew()
            $status = 0
            try {
                $response = Invoke-WebRequest -Uri 'http://localhost:8080/api/v1/me' -Headers @{ Authorization = "Bearer $AccessToken" } -UseBasicParsing -TimeoutSec 10
                $status = [int]$response.StatusCode
            } catch {
                if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode } else { $status = 0 }
            }
            Add-Content -Path $Target -Value ("{0},{1},{2}" -f ([math]::Round(((Get-Date) - $started).TotalSeconds, 1)).ToString([Globalization.CultureInfo]::InvariantCulture), $status, $watch.ElapsedMilliseconds) -Encoding utf8
            Start-Sleep -Milliseconds 200
        }
    }
}

function Get-WindowStats($Rows, [double]$From, [double]$To) {
    $window = @($Rows | Where-Object { [double]$_.second -ge $From -and [double]$_.second -lt $To })
    if ($window.Count -eq 0) { return $null }
    $sorted = @($window | ForEach-Object { [double]$_.ms } | Sort-Object)
    $errors = @($window | Where-Object { $_.status -ne '200' }).Count
    [ordered]@{
        from = $From; to = $To; requests = $window.Count
        errorPct = [math]::Round(100.0 * $errors / $window.Count, 1)
        p50Ms = $sorted[[math]::Floor($sorted.Count * 0.5)]
        p95Ms = $sorted[[math]::Min($sorted.Count - 1, [math]::Floor($sorted.Count * 0.95))]
        maxMs = $sorted[-1]
    }
}

function Invoke-FailureRun([string]$Name, [string]$Label, [scriptblock]$Inject, [scriptblock]$Restore) {
    Write-Step "$Name : $Label"
    Invoke-Compose up -d --wait user-service redis postgres-users postgres-users-replica lb | Out-Null
    Start-Sleep -Seconds 5
    $token = Get-LabToken 'worker' 'worker'
    $probeFile = Join-Path $ResultsDir "$Name-probe.csv"
    $probe = Start-Probe $probeFile $token
    $k6 = Start-Job -ArgumentList $script:SrcDir, $Vus, $TotalSeconds, $Name -ScriptBlock {
        param($Src, $VusCount, $Seconds, $RunName)
        Set-Location $Src
        & docker compose run --rm --no-deps -e "RUN_NAME=$RunName" -e "RESULTS_DIR=lab10" -e "STAGES=$VusCount" -e "STAGE_SECONDS=$Seconds" `
            -e 'WARMUP_SECONDS=10' -e 'WARMUP_VUS=10' -e "RUN_SUFFIX=$RunName" --entrypoint k6 load run --quiet /scripts/scenario-a-read.js 2>&1
    }
    $deadline = (Get-Date).AddSeconds(150)
    while ((Get-Date) -lt $deadline) {
        $cpu = (& docker stats --no-stream --format '{{.Name}},{{.CPUPerc}}' 2>$null | Where-Object { $_ -match '^bricklayers-user-service' } |
            ForEach-Object { [double](($_ -split ',')[1] -replace '%', '') } | Measure-Object -Sum).Sum
        if ($cpu -gt 40) { break }
    }
    Write-Host '  load detected, the 50-VU stage starts in about 12 s'
    Start-Sleep -Seconds ($InjectAfterSeconds + 12)
    $injectedAt = [double]((Import-Csv $probeFile)[-1].second)
    Write-Host "  injecting failure at probe second $injectedAt"
    & $Inject
    Start-Sleep -Seconds $OutageSeconds
    $restoredAt = [double]((Import-Csv $probeFile)[-1].second)
    Write-Host "  restoring at probe second $restoredAt"
    & $Restore
    Start-Sleep -Seconds 20
    $recoveredAt = [double]((Import-Csv $probeFile)[-1].second)
    Stop-Job $probe | Out-Null
    Remove-Job $probe -Force | Out-Null
    Wait-Job $k6 -Timeout 120 | Out-Null
    $k6Output = Receive-Job $k6
    Remove-Job $k6 -Force | Out-Null
    $k6Output | Where-Object { $_ -match '^\||scenario-' } | ForEach-Object { Write-Host "  $_" }
    $rows = Import-Csv $probeFile
    $summary = [ordered]@{
        run = $Name; label = $Label; injectedAtSecond = $injectedAt; restoredAtSecond = $restoredAt
        before = Get-WindowStats $rows ($injectedAt - 15) $injectedAt
        during = Get-WindowStats $rows $injectedAt $restoredAt
        after  = Get-WindowStats $rows ($restoredAt + 5) $recoveredAt
    }
    $summary | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $ResultsDir "$Name-summary.json") -Encoding utf8
    foreach ($phase in 'before', 'during', 'after') {
        $w = $summary[$phase]
        if ($w) { Write-Host ("  {0,-7} requests {1,4}  errors {2,5}%  p50 {3,5} ms  p95 {4,6} ms  max {5,6} ms" -f $phase, $w.requests, $w.errorPct, $w.p50Ms, $w.p95Ms, $w.maxMs) }
    }
}

try {
    if ($Scenario -in 'backend-instance', 'all') {
        Invoke-FailureRun 'failure-backend-instance' 'one of two user-service instances is stopped' `
            { $id = @(Invoke-Compose ps -q user-service)[0].Trim(); & docker stop $id | Out-Null } `
            { Invoke-Compose up -d --wait user-service | Out-Null }
    }
    if ($Scenario -in 'redis', 'all') {
        Invoke-FailureRun 'failure-redis' 'Redis is stopped (cache and pub/sub unavailable)' `
            { Invoke-Compose stop redis | Out-Null } `
            { Invoke-Compose up -d --wait redis | Out-Null }
    }
    if ($Scenario -in 'read-replica', 'all') {
        Invoke-FailureRun 'failure-read-replica' 'the PostgreSQL read replica is stopped' `
            { Invoke-Compose stop postgres-users-replica | Out-Null } `
            { Invoke-Compose up -d --wait postgres-users-replica | Out-Null }
    }
} finally {
    Invoke-Compose up -d --wait user-service redis postgres-users postgres-users-replica lb | Out-Null
}
