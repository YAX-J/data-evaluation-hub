<#
.SYNOPSIS
将本机中间件参数加载到当前 PowerShell 进程，供随后启动的服务继承。
.DESCRIPTION
只解析 KEY=VALUE，不执行文件内容，也不输出地址或凭证；不会修改系统环境变量。
.PARAMETER Path
保存已有中间件连接参数的本机文件路径，默认使用仓库 config 目录中的私有文件。
#>
[CmdletBinding()]
param(
    [string]$Path = (Join-Path $PSScriptRoot '../config/middleware.env.local')
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    throw '先将 config/middleware.env.example 复制为 config/middleware.env.local，并填写已有中间件的连接参数。'
}

# 完整校验后再修改进程环境，避免格式错误留下部分生效的配置。
$middlewareValues = @{}
$lineNumber = 0
foreach ($line in [IO.File]::ReadAllLines((Resolve-Path -LiteralPath $Path).Path)) {
    $lineNumber++
    if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')) { continue }
    if ($line -notmatch '^\s*(HUB_[A-Z0-9_]+)\s*=(.*)$') {
        throw "中间件配置第 $lineNumber 行格式不正确，应使用 HUB_NAME=VALUE。"
    }
    $variableName = $Matches[1]
    $variableValue = $Matches[2].Trim()
    if ($variableValue.Length -ge 2 -and (
        ($variableValue.StartsWith('"') -and $variableValue.EndsWith('"')) -or
        ($variableValue.StartsWith("'") -and $variableValue.EndsWith("'")))) {
        $variableValue = $variableValue.Substring(1, $variableValue.Length - 2)
    }
    if ($middlewareValues.ContainsKey($variableName)) { throw "中间件配置第 $lineNumber 行存在重复变量。" }
    if ($variableValue -eq 'REPLACE_ME' -or $variableValue -match '(postgres|redis|kafka|minio|clickhouse)-host') {
        throw "中间件配置第 $lineNumber 行仍为示例值，请先填写实际参数。"
    }
    $middlewareValues[$variableName] = $variableValue
}
foreach ($entry in $middlewareValues.GetEnumerator()) {
    [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
}
Write-Output "已加载 $($middlewareValues.Count) 项中间件参数到当前进程。"
