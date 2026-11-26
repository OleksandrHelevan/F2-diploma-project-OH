param(
    [ValidateSet('distribution', 'hotshard', 'benchmark', 'reshard', 'all')]
    [string]$Experiment = 'all',
    [int]$Rows = 200000,
    [double]$HotShare = 0.8,
    [string]$Stages = '10,50,100',
    [int]$StageSeconds = 20
)

. "$PSScriptRoot\lab-k6.ps1"

$OutDir = 'lab7'
$ResultsDir = Join-Path $script:SrcDir "results\$OutDir"
New-Item -ItemType Directory -Force $ResultsDir | Out-Null

function Set-Shards([int]$Count, [string]$Key, [string]$Mapping) {
    $env:SHARD_COUNT = "$Count"
    $env:SHARD_KEY = $Key
    $env:SHARD_MAPPING = $Mapping
    $env:SHARD_POOL_SIZE = '20'
    $env:SITES_DB_CPUS = '0.5'
    $env:SITE_SERVICE_CPUS = '4'
    $env:LAB_ENDPOINTS = 'true'
    $env:USERS_CLIENT = 'benchmark'
    $env:OUTBOX_RELAY_ENABLED = 'false'
    Write-Host "  topology: shards=$Count key=$Key mapping=$Mapping (each shard 0.5 CPU, site-service 4 CPU)"
    Invoke-Compose up -d --no-deps --wait sites-db-a sites-db-b site-service | Out-Null
    Start-Sleep -Seconds 5
}

function Call-Site([string]$Method, [string]$Path, $Body) {
    for ($attempt = 1; $attempt -le 4; $attempt++) {
        try {
            $token = Get-LabToken 'superadmin' 'superadmin'
            $result = Invoke-Lab -Method $Method -Path $Path -Token $token -Body $Body
            if ($result.Status -eq 200) { return $result.Body }
            if ($attempt -eq 4) { throw "$Method $Path -> $($result.Status) $($result.Body)" }
        } catch {
            if ($attempt -eq 4) { throw }
        }
        Start-Sleep -Seconds 5
    }
}

function Reset-Data([int]$Count, [double]$Hot, [int]$Companies = 50) {
    Call-Site 'DELETE' '/api/v1/lab/sites' $null | Out-Null
    $generated = Call-Site 'POST' '/api/v1/lab/sites/generate' @{ count = $Count; companies = $Companies; hotCompanyShare = $Hot }
    Write-Host ("  generated {0} rows in {1} ms" -f $generated.generated, $generated.elapsedMs)
    Call-Site 'POST' '/api/v1/lab/sharding/reset-counters' $null | Out-Null
}

function Show-Distribution($Distribution, [string]$Title) {
    Write-Host "  $Title (key=$($Distribution.key), mapping=$($Distribution.mapping), shards=$($Distribution.shardCount))"
    Write-Host '    | Shard   |    Rows | Rows % | Writes | Writes % |'
    foreach ($shard in $Distribution.shards) {
        Write-Host ("    | {0,-7} | {1,7} | {2,6} | {3,6} | {4,8} |" -f $shard.shard, $shard.rows, $shard.rowsPct, $shard.writes, $shard.writesPct)
    }
}

function Save-Json($Object, [string]$Name) {
    $Object | ConvertTo-Json -Depth 8 | Set-Content -Path (Join-Path $ResultsDir $Name) -Encoding utf8
}

$k6Common = @{ TENANTS = 50 }
$stageArgs = @{ OutDir = $OutDir; Stages = $Stages; StageSeconds = $StageSeconds }

try {
    if ($Experiment -in 'distribution', 'all') {
        Write-Step 'Distribution: 2 shards, uniform tenants (50 tenants), key=company'
        Set-Shards 2 'company' 'consistent'
        Reset-Data $Rows 0
        $distribution = Call-Site 'GET' '/api/v1/lab/sharding' $null
        Show-Distribution $distribution 'uniform tenants (50)'
        Save-Json $distribution 'distribution-uniform.json'
        Reset-Data $Rows 0 500
        $distribution = Call-Site 'GET' '/api/v1/lab/sharding' $null
        Show-Distribution $distribution 'uniform tenants (500)'
        Save-Json $distribution 'distribution-uniform-500.json'
    }

    if ($Experiment -in 'hotshard', 'all') {
        foreach ($case in @(
                @{ Name = 'hot-company-key'; Key = 'company'; Label = "key=company, hot tenant $([int]($HotShare * 100))%" },
                @{ Name = 'hot-composite-key'; Key = 'composite'; Label = "key=composite, hot tenant $([int]($HotShare * 100))%" })) {
            Write-Step "Hot shard: $($case.Label)"
            Set-Shards 2 $case.Key 'consistent'
            Reset-Data $Rows $HotShare
            Invoke-K6Run -Name $case.Name -Script 'lab7-sites.js' -Label $case.Label @stageArgs `
                -Env ($k6Common + @{ MODE = 'write'; HOT_SHARE = $HotShare })
            $distribution = Call-Site 'GET' '/api/v1/lab/sharding' $null
            Show-Distribution $distribution $case.Label
            Save-Json $distribution "distribution-$($case.Name).json"
        }
    }

    if ($Experiment -in 'benchmark', 'all') {
        foreach ($topology in @(
                @{ Name = 'single'; Count = 1; Label = 'single database node' },
                @{ Name = 'sharded'; Count = 2; Label = '2 shards, key=company, consistent hashing' })) {
            Write-Step "Benchmark: $($topology.Label)"
            Set-Shards $topology.Count 'company' 'consistent'
            Reset-Data $Rows 0 500
            foreach ($mode in 'write', 'read-local', 'fanout') {
                Invoke-K6Run -Name "bench-$($topology.Name)-$mode" -Script 'lab7-sites.js' -Label "$($topology.Label), $mode" @stageArgs `
                    -Env (@{ TENANTS = 500; MODE = $mode; HOT_SHARE = 0 })
            }
            Save-Json (Call-Site 'GET' '/api/v1/lab/sharding' $null) "distribution-bench-$($topology.Name).json"
        }
    }

    if ($Experiment -in 'reshard', 'all') {
        Write-Step 'Resharding model: 2 -> 3 and 2 -> 4 shards on the actual data'
        Set-Shards 2 'composite' 'consistent'
        Reset-Data $Rows 0 500
        foreach ($target in 3, 4) {
            $plan = Call-Site 'GET' "/api/v1/lab/sharding/reshard-plan?toShards=$target" $null
            Save-Json $plan "reshard-2-to-$target.json"
            Write-Host ("  2 -> {0}: modulo moves {1}% of rows, consistent hashing moves {2}% of rows" -f $target, $plan.modulo.movedRowsPct, $plan.consistent.movedRowsPct)
        }
    }
} finally {
    Write-Step 'Restoring the default environment'
    foreach ($name in 'SHARD_COUNT', 'SHARD_KEY', 'SHARD_MAPPING', 'SHARD_POOL_SIZE', 'SITES_DB_CPUS', 'SITE_SERVICE_CPUS', 'LAB_ENDPOINTS', 'USERS_CLIENT', 'OUTBOX_RELAY_ENABLED') {
        Remove-Item "Env:$name" -ErrorAction SilentlyContinue
    }
    Invoke-Compose up -d --no-deps --wait sites-db-a sites-db-b site-service | Out-Null
}
