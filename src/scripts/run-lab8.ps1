param(
    [ValidateSet('stampede', 'avalanche', 'penetration', 'all')]
    [string]$Experiment = 'all',
    [int]$Burst = 500,
    [int]$LoaderDelayMs = 200
)

. "$PSScriptRoot\lab-k6.ps1"

$OutDir = 'lab8'
$ResultsDir = Join-Path $script:SrcDir "results\$OutDir"
New-Item -ItemType Directory -Force $ResultsDir | Out-Null

function Set-CacheEnvironment([hashtable]$Settings) {
    $env:LAB_ENDPOINTS = 'true'
    $env:USER_SERVICE_REPLICAS = '2'
    $env:USER_SERVICE_CPUS = '2'
    $env:REDIS_TIMEOUT = '1000ms'
    $env:CACHE_ENABLED = 'true'
    foreach ($key in $Settings.Keys) { Set-Item "Env:$key" ([string]$Settings[$key]) }
    Write-Host ('  cache settings: ' + (($Settings.Keys | Sort-Object | ForEach-Object { "$_=$($Settings[$_])" }) -join ' '))
    Invoke-Compose up -d --no-deps --wait --scale "user-service=2" user-service | Out-Null
    Wait-Healthy 'user-service'
    Start-Sleep -Seconds 8
}

function Get-ReplicaUrls {
    foreach ($id in @(Invoke-Compose ps -q user-service)) {
        if (-not $id) { continue }
        $port = (& docker port $id.Trim() 8081/tcp | Select-Object -First 1)
        "http://localhost:$(($port -split ':')[-1])"
    }
}

function Invoke-OnReplicas([string]$Method, [string]$Path) {
    $token = Get-LabToken 'superadmin' 'superadmin'
    foreach ($url in Get-ReplicaUrls) {
        Invoke-RestMethod -Method $Method -Uri "$url$Path" -Headers @{ Authorization = "Bearer $token" } -UseBasicParsing
    }
}

function Reset-CacheStats { Invoke-OnReplicas 'DELETE' '/api/v1/admin/lab/cache/stats' | Out-Null }

function Get-CacheCounters {
    $total = [ordered]@{}
    foreach ($stats in Invoke-OnReplicas 'GET' '/api/v1/admin/lab/cache/stats') {
        foreach ($property in $stats.counters.PSObject.Properties) {
            $total[$property.Name] = [long]$total[$property.Name] + [long]$property.Value
        }
    }
    $total
}

function Start-LoadSampler([string]$File) {
    $urls = @(Get-ReplicaUrls)
    $token = Get-LabToken 'superadmin' 'superadmin'
    Set-Content -Path $File -Value 'second,dbLoads' -Encoding utf8
    Start-Job -ArgumentList $File, $urls, $token -ScriptBlock {
        param($Target, $Urls, $Token)
        $started = Get-Date
        while ($true) {
            $sum = 0
            foreach ($url in $Urls) {
                try {
                    $stats = Invoke-RestMethod -Uri "$url/api/v1/admin/lab/cache/stats" -Headers @{ Authorization = "Bearer $Token" } -UseBasicParsing
                    $sum += [long]$stats.counters.dbLoads
                } catch { }
            }
            Add-Content -Path $Target -Value ("{0},{1}" -f ([math]::Round(((Get-Date) - $started).TotalSeconds, 1)).ToString([Globalization.CultureInfo]::InvariantCulture), $sum) -Encoding utf8
            Start-Sleep -Milliseconds 1000
        }
    }
}

function Invoke-CacheRun([string]$Name, [string]$Mode, [hashtable]$Settings, [hashtable]$K6Env, [string]$Label, [switch]$Sample, [int]$Repeat = 1) {
    Write-Step "$Name ($Label)"
    Set-CacheEnvironment $Settings
    foreach ($attempt in 1..$Repeat) {
        $runName = if ($Repeat -gt 1) { "$Name-r$attempt" } else { $Name }
        Reset-CacheStats
        $sampleFile = Join-Path $ResultsDir "$runName-dbloads.csv"
        $sampler = if ($Sample) { Start-LoadSampler $sampleFile } else { $null }
        try {
            Invoke-K6Run -Name $runName -Script 'lab8-cache.js' -OutDir $OutDir -Label $Label -Stages '1' -StageSeconds 1 -WarmupSeconds 1 -WarmupVus 1 `
                -Env ($K6Env + @{ MODE = $Mode })
        } finally {
            if ($sampler) { Stop-StatsSampler $sampler }
        }
        $counters = Get-CacheCounters
        $report = Get-Content (Join-Path $ResultsDir "$runName.json") -Raw | ConvertFrom-Json
        $report | Add-Member -NotePropertyName counters -NotePropertyValue $counters -Force
        $report | Add-Member -NotePropertyName settings -NotePropertyValue $Settings -Force
        $report | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $ResultsDir "$runName.json") -Encoding utf8
        Write-Host ('  cache counters: ' + (($counters.Keys | Where-Object { $counters[$_] -gt 0 } | ForEach-Object { "$_=$($counters[$_])" }) -join ' '))
    }
}

try {
    if ($Experiment -in 'stampede', 'all') {
        foreach ($protection in 'none', 'single-flight', 'lock', 'swr') {
            $settings = @{ CACHE_PROTECTION = $protection; CACHE_LOADER_DELAY_MS = $LoaderDelayMs; CACHE_TTL_SECONDS = 300; CACHE_NEGATIVE_TTL_SECONDS = 0 }
            Invoke-CacheRun "stampede-$protection" 'stampede' $settings @{ VUS = $Burst; ITERATIONS = $Burst } "$Burst concurrent requests to one cold key, protection=$protection, simulated DB cost $LoaderDelayMs ms" -Repeat 3
        }
    }
    if ($Experiment -in 'avalanche', 'all') {
        foreach ($case in @(@{ Name = 'avalanche-no-jitter'; Jitter = 0 }, @{ Name = 'avalanche-jitter-50'; Jitter = 50 })) {
            $settings = @{ CACHE_PROTECTION = 'none'; CACHE_LOADER_DELAY_MS = 100; CACHE_TTL_SECONDS = 20; CACHE_JITTER_PERCENT = $case.Jitter; CACHE_NEGATIVE_TTL_SECONDS = 0 }
            Invoke-CacheRun $case.Name 'avalanche' $settings @{ KEY_COUNT = 100; RATE = 150; DURATION = '60s' } "100 keys with TTL 20 s, jitter $($case.Jitter)%, 150 req/s for 60 s" -Sample
        }
    }
    if ($Experiment -in 'penetration', 'all') {
        foreach ($case in @(@{ Name = 'penetration-unprotected'; Negative = 0 }, @{ Name = 'penetration-negative-cache'; Negative = 15 })) {
            $settings = @{ CACHE_PROTECTION = 'single-flight'; CACHE_LOADER_DELAY_MS = 20; CACHE_TTL_SECONDS = 300; CACHE_NEGATIVE_TTL_SECONDS = $case.Negative }
            Invoke-CacheRun $case.Name 'penetration' $settings @{ VUS = 100; DURATION = '20s'; BOGUS = 200 } "100 VUs requesting 200 non-existent ids for 20 s, negative TTL $($case.Negative) s"
        }
    }
} finally {
    Write-Step 'Restoring the default environment'
    foreach ($name in 'LAB_ENDPOINTS', 'USER_SERVICE_REPLICAS', 'USER_SERVICE_CPUS', 'REDIS_TIMEOUT', 'CACHE_ENABLED', 'CACHE_PROTECTION', 'CACHE_LOADER_DELAY_MS', 'CACHE_TTL_SECONDS', 'CACHE_NEGATIVE_TTL_SECONDS', 'CACHE_JITTER_PERCENT') {
        Remove-Item "Env:$name" -ErrorAction SilentlyContinue
    }
    Invoke-Compose up -d --no-deps --wait user-service | Out-Null
}
