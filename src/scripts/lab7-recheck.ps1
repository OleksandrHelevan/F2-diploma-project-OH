param([string]$Mode = 'read-local', [int]$Repeats = 2, [string]$Stages = '50,100', [int]$StageSeconds = 20)

. "$PSScriptRoot\lab-k6.ps1"
$env:LAB_ENDPOINTS = 'true'; $env:USERS_CLIENT = 'benchmark'; $env:OUTBOX_RELAY_ENABLED = 'false'
$env:SHARD_POOL_SIZE = '20'; $env:SITES_DB_CPUS = '0.5'; $env:SITE_SERVICE_CPUS = '4'

function Call-Site([string]$Method, [string]$Path, $Body) {
    $result = Invoke-Lab -Method $Method -Path $Path -Token (Get-LabToken 'superadmin' 'superadmin') -Body $Body
    $result.Body
}

foreach ($round in 1..$Repeats) {
    foreach ($count in 1, 2) {
        $env:SHARD_COUNT = "$count"
        $env:SHARD_KEY = 'company'
        $env:SHARD_MAPPING = 'consistent'
        Invoke-Compose up -d --no-deps --wait sites-db-a sites-db-b site-service | Out-Null
        Start-Sleep -Seconds 5
        Call-Site 'DELETE' '/api/v1/lab/sites' $null | Out-Null
        Call-Site 'POST' '/api/v1/lab/sites/generate' @{ count = 200000; companies = 500; hotCompanyShare = 0 } | Out-Null
        Write-Host "round $round shards=$count mode=$Mode"
        Invoke-K6Run -Name "recheck-$Mode-$count-$round" -Script 'lab7-sites.js' -OutDir 'lab7-recheck' -Stages $Stages -StageSeconds $StageSeconds `
            -Env @{ TENANTS = 500; MODE = $Mode; HOT_SHARE = 0 }
    }
}
