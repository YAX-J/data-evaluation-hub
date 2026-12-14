<#
.SYNOPSIS
采样一个项目并向显式配置的值班 Webhook 投递状态变化。需 PowerShell 7。
.DESCRIPTION
会话、接收地址和可选鉴权令牌分别使用 HUB_OPERATIONS_SESSION、HUB_OPERATIONS_WEBHOOK
和 HUB_OPERATIONS_WEBHOOK_TOKEN。调用方提供持久化目录。退出码沿用探针，4 表示投递或状态保存失败。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][uri]$Gateway,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_-]{1,128}$')][string]$ProjectId,
    [Parameter(Mandatory)][string]$StateDirectory
)

$ErrorActionPreference = 'Stop'
$lock = $null
$receipts = [Collections.Generic.List[object]]::new()
$exitCode = 4
$stage = 'CONFIG'

# 同目录原子替换，防止程序中断时留下半个状态文件。
function Save-DeliveryState {
    param([string]$Path, [hashtable]$State)

    $temporary = "$Path.tmp"
    [IO.File]::WriteAllText($temporary, ($State | ConvertTo-Json -Depth 5 -Compress))
    [IO.File]::Move($temporary, $Path, $true)
}

# 只转发项目和告警码，不复制会话、网关响应体、原始诊断或接收端响应。
function Send-PendingTransition {
    param([hashtable]$State, [uri]$Destination, [string]$Path)

    $pending = $State.Pending
    $id = [guid]::ParseExact($pending.Id, 'N').ToString('N')
    $before = @($State.Active)
    $after = @($pending.Active)
    if (@(($before + $after) | Where-Object { $_ -isnot [string] -or $_ -cnotmatch '^[A-Z_]{1,64}$' }).Count) {
        throw '状态中的告警码无效'
    }
    $payload = [ordered]@{
        eventId = $id
        projectId = $ProjectId
        checkedUtc = ([datetimeoffset]$pending.CheckedUtc).ToUniversalTime().ToString('o')
        active = $after
        opened = @($after | Where-Object { $_ -notin $before })
        resolved = @($before | Where-Object { $_ -notin $after })
    }
    $headers = @{ 'Idempotency-Key' = $id }
    if ($env:HUB_OPERATIONS_WEBHOOK_TOKEN) {
        $headers.Authorization = "Bearer $env:HUB_OPERATIONS_WEBHOOK_TOKEN"
    }
    $response = Invoke-WebRequest -Method Post -Uri $Destination -Headers $headers -ContentType 'application/json' -Body (
        $payload | ConvertTo-Json -Compress -Depth 4
    ) -MaximumRedirection 0 -TimeoutSec 10 -SkipHttpErrorCheck
    if ($response.StatusCode -lt 200 -or $response.StatusCode -ge 300) { throw '接收端未确认' }
    $acceptedUtc = [datetimeoffset]::UtcNow.ToString('o')
    $State.Active = $after
    $State.Pending = $null
    Save-DeliveryState $Path $State
    # 只保留本轮已持久化的 HTTP 接收凭据，不输出接收端返回的正文、地址或认证信息。
    return [ordered]@{
        EventId = $id
        CheckedUtc = $payload.checkedUtc
        AcceptedUtc = $acceptedUtc
        HttpStatus = [int]$response.StatusCode
        Opened = $payload.opened
        Resolved = $payload.resolved
    }
}

try {
    $destination = [uri]$env:HUB_OPERATIONS_WEBHOOK
    if (!$destination.IsAbsoluteUri -or $destination.UserInfo -or $destination.Fragment -or
        ($destination.Scheme -ne 'https' -and !($destination.Scheme -eq 'http' -and
        $destination.Host -in '127.0.0.1','localhost','[::1]'))) {
        throw '需要安全的通知地址'
    }
    if (!$Gateway.IsAbsoluteUri -or $Gateway.UserInfo -or $Gateway.Query -or $Gateway.Fragment -or
        $Gateway.AbsolutePath -ne '/' -or ($Gateway.Scheme -ne 'https' -and
        !($Gateway.Scheme -eq 'http' -and $Gateway.Host -in 'localhost','127.0.0.1','[::1]'))) {
        throw '需要安全的网关地址'
    }

    # 同一网关、项目及接收端串行采样。文件名不包含地址、项目名或密钥。
    $stage = 'STATE'
    $scope = [Text.Encoding]::UTF8.GetBytes("$($Gateway.AbsoluteUri)|$ProjectId|$($destination.AbsoluteUri)")
    $key = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($scope))
    $directory = [IO.Directory]::CreateDirectory($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($StateDirectory))
    $path = Join-Path $directory.FullName "$key.json"
    $lock = [IO.File]::Open("$path.lock", 'OpenOrCreate', 'ReadWrite', 'None')
    $state = @{ Active = @(); Pending = $null }
    if ([IO.File]::Exists($path)) {
        $state = [IO.File]::ReadAllText($path) | ConvertFrom-Json -AsHashtable
        if ($state.Active -isnot [array] -or !$state.Contains('Pending') -or
            ($null -ne $state.Pending -and $state.Pending.Active -isnot [array])) {
            throw '状态文件无效'
        }
    }

    # 上一次若在接收确认之前中断，则用同一个事件 ID 重投，再判断最新样本。
    if ($null -ne $state.Pending) {
        $stage = 'RETRY'
        $receipts.Add((Send-PendingTransition $state $destination $path))
    }
    $stage = 'PROBE'
    $reading = & "$PSScriptRoot/Test-ProjectOperations.ps1" -Gateway $Gateway -ProjectId $ProjectId
    $probeCode = $LASTEXITCODE
    $sample = $reading | ConvertFrom-Json
    if ($probeCode -notin 0,2,3 -or $sample.Project -cne $ProjectId) { throw '探针响应无效' }
    $active = @($sample.Alerts | Where-Object { $_ })
    if ($probeCode -eq 3) {
        # 采集失败不等于恢复。保留既有告警，允许局部采样发现新增问题。
        $active += @($state.Active) + @('COLLECTION_UNAVAILABLE')
    }
    $active = @($active | Sort-Object -Unique)
    if (($active -join ',') -cne ($state.Active -join ',')) {
        $stage = 'DELIVERY'
        $state.Pending = @{ Id = [guid]::NewGuid().ToString('N'); CheckedUtc = $sample.CheckedUtc; Active = $active }
        Save-DeliveryState $path $state
        $receipts.Add((Send-PendingTransition $state $destination $path))
    }
    $exitCode = $probeCode
    [ordered]@{
        Project = $ProjectId; Status = $sample.Status; Delivered = $receipts.Count
        Active = $active; Receipts = $receipts.ToArray()
    } | ConvertTo-Json -Depth 5 -Compress
} catch {
    # HTTP 异常可能含接收端地址及其查询参数，只公开失败阶段。
    [ordered]@{
        Project = $ProjectId; Status = 'ERROR'; Stage = $stage
        Delivered = $receipts.Count; Receipts = $receipts.ToArray()
    } | ConvertTo-Json -Depth 5 -Compress
} finally {
    if ($lock) { $lock.Dispose() }
}
exit $exitCode
