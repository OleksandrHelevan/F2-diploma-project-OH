param(
    [string]$Name = 'before',
    [int]$Vus = 100,
    [int]$Seconds = 60,
    [string]$Script = 'scenario-a-read.js'
)

. "$PSScriptRoot\..\src\scripts\lab-k6.ps1"

$Artifacts = Join-Path $PSScriptRoot "artifacts\$Name"
New-Item -ItemType Directory -Force $Artifacts | Out-Null

$env:USER_SERVICE_REPLICAS = '1'
$env:USER_SERVICE_CPUS = '1'
$env:CACHE_ENABLED = 'true'
$recordingSeconds = $Seconds + 130
$env:USER_JAVA_TOOL_OPTIONS = "-XX:StartFlightRecording=filename=/tmp/lab9.jfr,settings=profile,duration=${recordingSeconds}s -XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints"
try {
    Write-Step "Profiling run '$Name': 1 x user-service (1 CPU) with JFR, $Script at $Vus VUs for $Seconds s"
    Invoke-Compose rm -sf user-service | Out-Null
    Invoke-Compose up -d --no-deps --wait --scale 'user-service=1' user-service lb | Out-Null
    Wait-Healthy 'user-service'
    Start-Sleep -Seconds 10
    $container = @(Invoke-Compose ps -q user-service)[0].Trim()
    $before = & docker exec bricklayers-users-db psql -U users_service -d users_db -At -F '|' -c 'SELECT xact_commit, tup_returned, tup_fetched FROM pg_stat_database WHERE datname = current_database()'
    Invoke-K6Run -Name "profile-$Name" -Script $Script -OutDir 'lab9' -Label "profiling run $Name, 1 x user-service (1 CPU), JFR" `
        -Stages "$Vus" -StageSeconds $Seconds -WarmupSeconds 20 -WarmupVus 20
    $after = & docker exec bricklayers-users-db psql -U users_service -d users_db -At -F '|' -c 'SELECT xact_commit, tup_returned, tup_fetched FROM pg_stat_database WHERE datname = current_database()'
    Set-Content (Join-Path $Artifacts 'pg-counters.txt') -Value @("before: $before", "after: $after") -Encoding utf8
    $startedAt = [datetime]::Parse((& docker inspect --format '{{.State.StartedAt}}' $container)).ToUniversalTime()
    $endsAt = $startedAt.AddSeconds($recordingSeconds + 8)
    Write-Host "  waiting until the ${recordingSeconds}s JFR recording is finished ($endsAt UTC)"
    while ((Get-Date).ToUniversalTime() -lt $endsAt) { Start-Sleep -Seconds 3 }
    $ErrorActionPreference = 'Continue'
    & docker exec $container sh -c 'jfr assemble /tmp/20*_1 /tmp/assembled.jfr' 2>&1 | Out-Null
    & docker cp "${container}:/tmp/assembled.jfr" (Join-Path $Artifacts 'lab9.jfr')
    $ErrorActionPreference = 'Stop'
    $size = (Get-Item (Join-Path $Artifacts 'lab9.jfr')).Length
    Write-Host "  recording ($size bytes) saved to $Artifacts"
} finally {
    Remove-Item Env:USER_JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
    Remove-Item Env:USER_SERVICE_REPLICAS -ErrorAction SilentlyContinue
    Remove-Item Env:USER_SERVICE_CPUS -ErrorAction SilentlyContinue
    Remove-Item Env:CACHE_ENABLED -ErrorAction SilentlyContinue
    Invoke-Compose up -d --no-deps --wait user-service lb | Out-Null
}

& python (Join-Path $PSScriptRoot 'jfr_flamegraph.py') (Join-Path $Artifacts 'lab9.jfr') (Join-Path $Artifacts 'cpu') 'jdk.ExecutionSample' "CPU flame graph: $Name"
& python (Join-Path $PSScriptRoot 'jfr_flamegraph.py') (Join-Path $Artifacts 'lab9.jfr') (Join-Path $Artifacts 'alloc') 'jdk.ObjectAllocationSample' "Allocation flame graph: $Name"
