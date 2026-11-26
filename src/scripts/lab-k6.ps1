. "$PSScriptRoot\lab-common.ps1"

function Start-StatsSampler([string]$File) {
    Set-Content -Path $File -Value 'timestamp,container,cpu_percent,memory' -Encoding utf8
    Start-Job -ArgumentList $File -ScriptBlock {
        param($Target)
        while ($true) {
            $now = Get-Date -Format o
            $lines = & docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' 2>$null
            foreach ($line in $lines) {
                if ($line -match '^bricklayers-') { Add-Content -Path $Target -Value "$now,$($line -replace '%', '')" -Encoding utf8 }
            }
            Start-Sleep -Milliseconds 500
        }
    }
}

function Stop-StatsSampler($Job) {
    Stop-Job $Job | Out-Null
    Remove-Job $Job -Force | Out-Null
}

function Get-CpuProfile([string]$File) {
    $rows = Import-Csv $File | Where-Object { $_.cpu_percent -match '^[0-9.]+$' }
    $rows | Group-Object container | ForEach-Object {
        $values = @($_.Group | ForEach-Object { [double]$_.cpu_percent } | Sort-Object)
        $p90 = $values[[math]::Min($values.Count - 1, [math]::Floor($values.Count * 0.9))]
        [ordered]@{ container = $_.Name; maxCpuPercent = [math]::Round($values[-1], 1); p90CpuPercent = [math]::Round($p90, 1) }
    } | Sort-Object { -$_.maxCpuPercent }
}

function Invoke-K6Run {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$Script,
        [Parameter(Mandatory)][string]$OutDir,
        [hashtable]$Env = @{},
        [string]$Label = '',
        [string]$Stages = '10,50,100',
        [int]$StageSeconds = 20,
        [int]$WarmupSeconds = 15,
        [int]$WarmupVus = 10
    )
    $resultsDir = Join-Path $script:SrcDir "results\$OutDir"
    New-Item -ItemType Directory -Force $resultsDir | Out-Null
    $statsFile = Join-Path $resultsDir "$Name-stats.csv"
    $sampler = Start-StatsSampler $statsFile
    $started = Get-Date
    $envArgs = @('-e', "RUN_NAME=$Name", '-e', "RESULTS_DIR=$OutDir", '-e', "ENV_LABEL=$Label", '-e', "RUN_SUFFIX=$Name",
        '-e', "STAGES=$Stages", '-e', "STAGE_SECONDS=$StageSeconds", '-e', "WARMUP_SECONDS=$WarmupSeconds", '-e', "WARMUP_VUS=$WarmupVus")
    foreach ($key in $Env.Keys) { $envArgs += @('-e', "$key=$($Env[$key])") }
    try {
        $output = Invoke-Compose run --rm --no-deps @envArgs --entrypoint k6 load run --quiet "/scripts/$Script"
    } finally {
        Stop-StatsSampler $sampler
    }
    $output | Where-Object { $_ -match '^\||^lab|^scenario|teardown' } | ForEach-Object { Write-Host "  $_" }
    $profile = @(Get-CpuProfile $statsFile)
    [ordered]@{
        run             = $Name
        label           = $Label
        startedAt       = $started.ToString('o')
        durationSeconds = [math]::Round(((Get-Date) - $started).TotalSeconds)
        stages          = $Stages
        stageSeconds    = $StageSeconds
        cpuProfile      = $profile
    } | ConvertTo-Json -Depth 5 | Set-Content -Path (Join-Path $resultsDir "$Name-env.json") -Encoding utf8
    Write-Host '  hottest containers (docker stats, 100% = one core):'
    $profile | Select-Object -First 5 | ForEach-Object {
        Write-Host ("    {0,-42} max {1,6}%  p90 {2,6}%" -f $_.container, $_.maxCpuPercent, $_.p90CpuPercent)
    }
}

function Wait-Healthy([string]$Service, [int]$TimeoutSeconds = 180) {
    foreach ($id in @(Invoke-Compose ps -q $Service)) {
        if ($id) { Wait-ContainerHealthy $id.Trim() $TimeoutSeconds | Out-Null }
    }
}
