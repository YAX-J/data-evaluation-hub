<#
.SYNOPSIS
生成符合 hub-sdk 规范的 CI API 令牌与控制面 SHA-256 摘要配置片段。
.DESCRIPTION
生成 `<TokenId>.<至少 43 字符 URL 安全随机串>` 格式的完整令牌，并计算 UTF-8 字节的十六进制 SHA-256 摘要。
原始令牌仅通过标准输出返回，供人工复制到 CI 密钥托管系统（GitHub Secrets / GitLab Masked Variable），
禁止写入 Git 仓库、工单或日志。控制面部署配置只保存 `sha256` 摘要与到期时间。
.PARAMETER TokenId
令牌公开标识（例如 `ci-stellar-pilot`），允许字母、数字、点、短横线、下划线。
.PARAMETER SubjectId
控制面中已创建的最小权限 CI 账号 ID（UUID）。
.PARAMETER ValidDays
令牌有效期天数，默认 90 天（上限 365 天）。
.PARAMETER Json
输出结构化 JSON（便于自动化测试校验格式与摘要一致性）。
.EXAMPLE
pwsh -NoProfile -File scripts/ci/New-HubCiToken.ps1 -TokenId ci-stellar-pilot -SubjectId 00000000-0000-0000-0000-000000000000
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$')]
    [string]$TokenId,

    [Parameter(Mandatory)]
    [ValidateNotNullOrEmpty()]
    [string]$SubjectId,

    [ValidateRange(1, 365)]
    [int]$ValidDays = 90,

    [switch]$Json
)

$ErrorActionPreference = 'Stop'

$bytes = [byte[]]::new(32)
[System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
$secret = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
$rawToken = "$TokenId.$secret"

$utf8Bytes = [System.Text.Encoding]::UTF8.GetBytes($rawToken)
$hashBytes = [System.Security.Cryptography.SHA256]::HashData($utf8Bytes)
$sha256 = ([Convert]::ToHexString($hashBytes)).ToLowerInvariant()
$expiresAt = [datetime]::UtcNow.AddDays($ValidDays).ToString('yyyy-MM-ddTHH:mm:ssZ')

$yamlSnippet = @"
hub:
  sdk-auth:
    tokens:
      $($TokenId):
        subject-id: $SubjectId
        sha256: $sha256
        expires-at: "$expiresAt"
"@

if ($Json) {
    [ordered]@{
        tokenId = $TokenId
        subjectId = $SubjectId
        rawToken = $rawToken
        sha256 = $sha256
        expiresAt = $expiresAt
        controlPlaneYaml = $yamlSnippet
    } | ConvertTo-Json -Depth 4
    return
}

Write-Host '=== 1. 存入 CI 密钥托管系统（严禁入库或写入日志）===' -ForegroundColor Yellow
Write-Host "HUB_API_TOKEN=$rawToken"
Write-Host ''
Write-Host '=== 2. 控制面部署配置片段（仅含 SHA-256 摘要，不含原文）===' -ForegroundColor Cyan
Write-Host $yamlSnippet
