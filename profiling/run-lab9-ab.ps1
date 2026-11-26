param(
    [int]$Vus = 100,
    [int]$Seconds = 45,
    [int]$Repeats = 2
)

. "$PSScriptRoot\..\src\scripts\lab-k6.ps1"

$OutDir = 'lab9'
$ResultsDir = Join-Path $script:SrcDir "results\$OutDir"
New-Item -ItemType Directory -Force $ResultsDir | Out-Null

function Invoke-AbRun([string]$Name, [hashtable]$Settings, [string]$Label) {
    Write-Step "$Name ($Label)"
    $env:USER_SERVICE_REPLICAS = '1'
    $env:USER_SERVICE_CPUS = '1'
    $env:CACHE_ENABLED = 'true'
    $env:LAB_ENDPOINTS = 'true'
    foreach ($key in $Settings.Keys) { Set-Item "Env:$key" ([string]$Settings[$key]) }
    Invoke-Compose rm -sf user-service | Out-Null
    Invoke-Compose up -d --no-deps --wait --scale 'user-service=1' user-service lb | Out-Null
    Wait-Healthy 'user-service'
    Start-Sleep -Seconds 10
    $container = @(Invoke-Compose ps -q user-service)[0].Trim()
    $url = "http://localhost:$(((& docker port $container 8081/tcp | Select-Object -First 1) -split ':')[-1])"
    foreach ($attempt in 1..$Repeats) {
        $runName = "ab-$Name-r$attempt"
        $token = Get-LabToken 'superadmin' 'superadmin'
        Invoke-RestMethod -Method Delete -Uri "$url/api/v1/admin/lab/cache/stats" -Headers @{ Authorization = "Bearer $token" } | Out-Null
        Invoke-K6Run -Name $runName -Script 'scenario-a-read.js' -OutDir $OutDir -Label $Label -Stages "$Vus" -StageSeconds $Seconds -WarmupSeconds 20 -WarmupVus 20
        $token = Get-LabToken 'superadmin' 'superadmin'
        $counters = (Invoke-RestMethod -Uri "$url/api/v1/admin/lab/cache/stats" -Headers @{ Authorization = "Bearer $token" }).counters
        $report = Get-Content (Join-Path $ResultsDir "$runName.json") -Raw | ConvertFrom-Json
        $report | Add-Member -NotePropertyName cacheCounters -NotePropertyValue $counters -Force
        $report | Add-Member -NotePropertyName settings -NotePropertyValue $Settings -Force
        $report | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $ResultsDir "$runName.json") -Encoding utf8
        Write-Host ('  cache counters: ' + (($counters.PSObject.Properties | Where-Object { $_.Value -gt 0 } | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join ' '))
    }
}

try {
    Invoke-AbRun 'baseline' @{ REDIS_TIMEOUT = '200ms'; CACHE_BREAKER_THRESHOLD = 1 } 'Redis timeout 200 ms, breaker opens after 1 failure (as in Lab 5)'
    Invoke-AbRun 'timeout-only' @{ REDIS_TIMEOUT = '1000ms'; CACHE_BREAKER_THRESHOLD = 1 } 'Redis timeout 1000 ms, breaker threshold 1'
    Invoke-AbRun 'breaker-only' @{ REDIS_TIMEOUT = '200ms'; CACHE_BREAKER_THRESHOLD = 5 } 'Redis timeout 200 ms, breaker opens after 5 consecutive failures'
    Invoke-AbRun 'final' @{ REDIS_TIMEOUT = '1000ms'; CACHE_BREAKER_THRESHOLD = 5 } 'Redis timeout 1000 ms, breaker opens after 5 consecutive failures'
} finally {
    foreach ($name in 'USER_SERVICE_REPLICAS', 'USER_SERVICE_CPUS', 'CACHE_ENABLED', 'LAB_ENDPOINTS', 'REDIS_TIMEOUT', 'CACHE_BREAKER_THRESHOLD') {
        Remove-Item "Env:$name" -ErrorAction SilentlyContinue
    }
    Invoke-Compose up -d --no-deps --wait user-service lb | Out-Null
}
