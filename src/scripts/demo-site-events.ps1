param(
    [string]$SiteUrl = 'http://localhost:8080',
    [string]$UserUrl = 'http://localhost:8080',
    [string]$MailpitUrl = 'http://localhost:8025',
    [string]$RabbitUiUrl = 'http://localhost:15672',
    [string]$RabbitUser = 'bricklayers',
    [string]$RabbitPassword = 'bricklayers'
)

. "$PSScriptRoot\lab-common.ps1"

function Call([string]$Url, [string]$Method, [string]$Path, [string]$Token, $Body) {
    $previous = $script:BaseUrl
    $script:BaseUrl = $Url
    try { Invoke-Lab -Method $Method -Path $Path -Token $Token -Body $Body } finally { $script:BaseUrl = $previous }
}

function Get-Mails([string]$Recipient) {
    $query = [uri]::EscapeDataString("to:$Recipient")
    @((Invoke-RestMethod -Uri "$MailpitUrl/api/v1/search?query=$query" -UseBasicParsing).messages)
}

function Wait-Mail([string]$Recipient, [string]$Subject, [int]$TimeoutSeconds = 30) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $mail = Get-Mails $Recipient | Where-Object Subject -eq $Subject | Select-Object -First 1
        if ($mail) { return $mail }
        Start-Sleep -Milliseconds 300
    }
    throw "No e-mail '$Subject' for $Recipient within $TimeoutSeconds s"
}

$SiteShards = @('sites-db-a', 'sites-db-b')
function Get-OutboxCount() {
    ($SiteShards | ForEach-Object { [int](@(Invoke-ServiceDb $_ 'SELECT count(*) FROM outbox_event')[0]) } | Measure-Object -Sum).Sum
}
function Get-NotificationCount([string]$SiteName) {
    [int](@(Invoke-NotificationsDb "SELECT count(*) FROM notification_outbox WHERE subject LIKE '%$SiteName%'")[0])
}

function Wait-QueueDepth([int]$Expected, [int]$TimeoutSeconds = 30) {
    $pair = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${RabbitUser}:${RabbitPassword}"))
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $queue = Invoke-RestMethod -Uri "$RabbitUiUrl/api/queues/%2F/notification.site-events" -Headers @{ Authorization = "Basic $pair" } -UseBasicParsing
        if ([int]$queue.messages -eq $Expected) { return $queue }
        Start-Sleep -Milliseconds 500
    }
    throw "Queue notification.site-events did not reach $Expected message(s)"
}

$foremanToken = Get-LabToken 'foreman' 'foreman'
$colleagues = (Call $UserUrl 'GET' '/api/v1/users' $foremanToken $null).Body
$second = @($colleagues | Where-Object username -eq 'foreman2')[0]
if (-not $second) { throw 'foreman2 is not in user-service yet (the Keycloak sync runs about 10 s after start); try again' }
$me = (Call $UserUrl 'GET' '/api/v1/me' $foremanToken $null).Body
$suffix = Get-Date -Format 'HHmmss'
$siteName = "Lypky-$suffix"

Write-Step 'Scenario 1a: register a site (action 1) -> SITE_REGISTERED -> e-mail to the foreman'
$created = Call $SiteUrl 'POST' '/api/v1/sites' $foremanToken @{ name = $siteName; address = 'Kyiv, Lypska 5'; foremanId = $second.id }
Write-Response $created
Assert-Lab ($created.Status -eq 201) 'site-service answered 201 without waiting for the consumer'
$siteId = $created.Body.id
$mail = Wait-Mail 'foreman2@bricklayers.local' "New construction site: $siteName"
Assert-Lab ($null -ne $mail) "e-mail '$($mail.Subject)' reached Mailpit"
Assert-Lab ((Get-NotificationCount $siteName) -eq 1) 'exactly one notification stored in notifications_db'
Write-Host '  outbox_event (sites_db):'
foreach ($shard in $SiteShards) {
    Invoke-ServiceDb $shard 'SELECT routing_key, published_at IS NOT NULL AS published FROM outbox_event ORDER BY created_at' | ForEach-Object { Write-Host "    [$shard] $_" }
}

Write-Step 'Scenario 1b/1c: change the status (action 2) and reassign the foreman (action 3)'
$status = Call $SiteUrl 'POST' "/api/v1/sites/$siteId/status" $foremanToken @{ status = 'IN_PROGRESS' }
Write-Response $status
Assert-Lab ($status.Status -eq 200) 'status IN_PROGRESS accepted'
$null = Wait-Mail 'foreman2@bricklayers.local' "Site status changed: $siteName"
Write-Host '  ok  SITE_STATUS_CHANGED e-mail delivered' -ForegroundColor Green
$reassign = Call $SiteUrl 'POST' "/api/v1/sites/$siteId/foreman" $foremanToken @{ foremanId = $me.id }
Write-Response $reassign
Assert-Lab ($reassign.Status -eq 200) 'foreman reassigned to foreman'
$null = Wait-Mail 'foreman@bricklayers.local' "You are now foreman of $siteName"
Write-Host '  ok  FOREMAN_REASSIGNED e-mail delivered to the new foreman' -ForegroundColor Green

Write-Step 'Scenario 2: a failed action publishes nothing'
$before = Get-OutboxCount
$illegal = Call $SiteUrl 'POST' "/api/v1/sites/$siteId/status" $foremanToken @{ status = 'PLANNED' }
Write-Response $illegal
Assert-Lab ($illegal.Status -eq 409) 'illegal transition IN_PROGRESS -> PLANNED rejected (409)'
$unknown = Call $SiteUrl 'POST' '/api/v1/sites' $foremanToken @{ name = 'Ghost'; address = 'Nowhere'; foremanId = [guid]::NewGuid().ToString() }
Write-Response $unknown
Assert-Lab ($unknown.Status -eq 422) 'unknown foreman rejected (422)'
$worker = $colleagues | Where-Object username -eq 'worker' | Select-Object -First 1
$notForeman = Call $SiteUrl 'POST' '/api/v1/sites' $foremanToken @{ name = 'Ghost'; address = 'Nowhere'; foremanId = $worker.id }
Write-Response $notForeman
Assert-Lab ($notForeman.Status -eq 422) 'a BUILDER cannot be a foreman (422)'
Start-Sleep -Seconds 2
Assert-Lab ((Get-OutboxCount) -eq $before) 'outbox_event unchanged: no event was recorded or published'

Write-Step 'Scenario 4: consumer stopped, two actions, both events survive'
Invoke-Compose stop notification-service | Out-Null
Write-Host '  notification-service stopped'
$first = Call $SiteUrl 'POST' "/api/v1/sites/$siteId/status" $foremanToken @{ status = 'SUSPENDED' }
$secondChange = Call $SiteUrl 'POST' "/api/v1/sites/$siteId/status" $foremanToken @{ status = 'IN_PROGRESS' }
Write-Response $first
Write-Response $secondChange
Assert-Lab ($first.Status -eq 200 -and $secondChange.Status -eq 200) 'site-service still answers successfully'
$queue = Wait-QueueDepth 2
Assert-Lab ($queue.messages -eq 2 -and $queue.consumers -eq 0) 'RabbitMQ holds 2 messages and the queue has no consumers'
$notificationsBefore = Get-NotificationCount $siteName
Invoke-Compose start notification-service | Out-Null
foreach ($id in @(Invoke-Compose ps -q notification-service)) { if ($id) { Wait-ContainerHealthy $id.Trim() | Out-Null } }
$null = Wait-QueueDepth 0
Assert-Lab ((Get-NotificationCount $siteName) -eq $notificationsBefore + 2) 'after the restart both events were processed'

Write-Step 'Scenario 5: the same event arrives again -> same result'
$payload = $SiteShards | ForEach-Object { @(Invoke-ServiceDb $_ "SELECT payload FROM outbox_event WHERE routing_key = 'site.registered' AND payload LIKE '%$siteId%' LIMIT 1")[0] } | Where-Object { $_ } | Select-Object -First 1
$notificationsAfter = Get-NotificationCount $siteName
$mailsAfter = @(Get-Mails 'foreman2@bricklayers.local' | Where-Object Subject -eq "New construction site: $siteName").Count
$pair = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${RabbitUser}:${RabbitPassword}"))
$publish = @{ properties = @{ delivery_mode = 2; content_type = 'application/json' }; routing_key = 'site.registered'; payload = $payload; payload_encoding = 'string' } | ConvertTo-Json -Depth 4
$result = Invoke-RestMethod -Method Post -Uri "$RabbitUiUrl/api/exchanges/%2F/site.events/publish" -Headers @{ Authorization = "Basic $pair" } -Body $publish -ContentType 'application/json' -UseBasicParsing
Assert-Lab ($result.routed -eq $true) 'the old SITE_REGISTERED event was published to the exchange again'
$null = Wait-QueueDepth 0
Start-Sleep -Seconds 2
Assert-Lab ((Get-NotificationCount $siteName) -eq $notificationsAfter) 'no new notification row'
Assert-Lab (@(Get-Mails 'foreman2@bricklayers.local' | Where-Object Subject -eq "New construction site: $siteName").Count -eq $mailsAfter) 'no second e-mail'
Write-Host '  notification-service log:'
@(Invoke-Compose logs --since 1m notification-service) | Where-Object { $_ -match 'already processed' } | Select-Object -Last 1 | ForEach-Object { Write-Host "    $($_.Trim())" }

Write-Host ''
Write-Host 'Lab 8 scenarios passed.' -ForegroundColor Green
