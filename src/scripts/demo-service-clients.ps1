param(
    [string[]]$Transports = @('http', 'feign', 'grpc'),
    [string]$UserUrl = 'http://localhost:8080',
    [string]$SiteUrl = 'http://localhost:8080',
    [int]$MaxUnavailableMs = 4000
)

. "$PSScriptRoot\lab-common.ps1"

function Call([string]$Url, [string]$Method, [string]$Path, [string]$Token, $Body) {
    $previous = $script:BaseUrl
    $script:BaseUrl = $Url
    try { Invoke-Lab -Method $Method -Path $Path -Token $Token -Body $Body } finally { $script:BaseUrl = $previous }
}

function Wait-ServiceHealthy([string]$Service) {
    foreach ($id in @(Invoke-Compose ps -q $Service)) { if ($id) { Wait-ContainerHealthy $id.Trim() | Out-Null } }
}

$explicitSiteUrl = $PSBoundParameters.ContainsKey('SiteUrl')
function Get-SiteUrl() {
    if ($explicitSiteUrl) { return $SiteUrl }
    $id = @(Invoke-Compose ps -q site-service)[0].Trim()
    $port = (& docker port $id 8087/tcp 2>$null | Select-Object -First 1)
    if (-not $port) { return $SiteUrl }
    return "http://localhost:$(($port -split ':')[-1])"
}

$token = Get-LabToken 'foreman' 'foreman'
$colleagues = (Call $UserUrl 'GET' '/api/v1/users' $token $null).Body
$foreman2 = @($colleagues | Where-Object username -eq 'foreman2')[0]
$worker = @($colleagues | Where-Object username -eq 'worker')[0]
if (-not $foreman2) { throw 'foreman2 is not in user-service yet (the Keycloak sync runs about 10 s after start); try again' }

foreach ($transport in $Transports) {
    Write-Step "users.client=$transport"
    $env:USERS_CLIENT = $transport
    Invoke-Compose up -d --no-deps site-service | Out-Null
    Wait-ServiceHealthy 'site-service'
    $site = Get-SiteUrl
    $line = @(Invoke-Compose logs --since 2m site-service) | Where-Object { $_ -match 'is called through' } | Select-Object -Last 1
    Write-Host "  $($line.Trim())"

    $ok = Call $site 'POST' '/api/v1/sites' $token @{ name = "Client-$transport"; address = 'Kyiv'; foremanId = $foreman2.id }
    Write-Response $ok
    Assert-Lab ($ok.Status -eq 201) 'known foreman accepted (201)'
    Assert-Lab ($ok.Body.foremanEmail -eq 'foreman2@bricklayers.local' -and $ok.Body.foremanName -eq 'Andrii Prorab') 'name and e-mail came from user-service'

    $missing = Call $site 'POST' '/api/v1/sites' $token @{ name = 'Ghost'; address = 'Nowhere'; foremanId = [guid]::NewGuid().ToString() }
    Write-Response $missing
    Assert-Lab ($missing.Status -eq 422) 'unknown user -> NOT_FOUND / 404 in the client -> 422'

    $builder = Call $site 'POST' '/api/v1/sites' $token @{ name = 'Ghost'; address = 'Nowhere'; foremanId = $worker.id }
    Write-Response $builder
    Assert-Lab ($builder.Status -eq 422) 'a BUILDER is rejected (422)'

    $anonymous = Call $site 'POST' '/api/v1/sites' $null @{ name = 'x'; address = 'y'; foremanId = $foreman2.id }
    Assert-Lab ($anonymous.Status -eq 401) 'no token -> 401 from site-service'

    Invoke-Compose stop user-service | Out-Null
    try {
        $down = Call $site 'POST' '/api/v1/sites' $token @{ name = 'Down'; address = 'Nowhere'; foremanId = $foreman2.id }
        Write-Response $down
        Assert-Lab ($down.Status -eq 503) 'user-service stopped -> 503 from site-service'
        Assert-Lab ($down.Ms -lt $MaxUnavailableMs) "the failure is fast ($($down.Ms) ms < $MaxUnavailableMs ms), bounded by the 1 s / 2 s timeouts"
    } finally {
        Invoke-Compose start user-service | Out-Null
        Wait-ServiceHealthy 'user-service'
    }
}

Write-Host ''
Write-Host 'Lab 9 transports passed.' -ForegroundColor Green
