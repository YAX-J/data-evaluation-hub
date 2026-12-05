<#
.SYNOPSIS
只读验收已有中间件及四服务就绪，ClickHouse 仅重复执行 IF NOT EXISTS 建表。
.DESCRIPTION
读取本机私有连接文件，运行显式 middleware-it；不创建账号、修改权限或写入业务样本。
此入口与需要独立测试数据库的 database-it 分开使用，缺少环境时直接失败。
.PARAMETER ConfigPath
已有中间件的私有连接配置文件。
.PARAMETER ControlUrl
控制面实例地址。
.PARAMETER PipelineUrl
加工实例地址。
.PARAMETER EvalUrl
评测实例地址。
.PARAMETER GatewayUrl
网关实例地址，默认与 hub-gateway/application.yml 的 8080 一致。
#>
[CmdletBinding()]
param(
    [string]$ConfigPath = (Join-Path $PSScriptRoot '../config/middleware.env.local'),
    [string]$ControlUrl = 'http://127.0.0.1:8081',
    [string]$PipelineUrl = 'http://127.0.0.1:8082',
    [string]$EvalUrl = 'http://127.0.0.1:8083',
    [string]$GatewayUrl = 'http://127.0.0.1:8080'
)

$ErrorActionPreference = 'Stop'
$verificationRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
& (Join-Path $PSScriptRoot 'Use-Middleware.ps1') -Path $ConfigPath | Out-Null
$env:HUB_IT_CONTROL_URL = $ControlUrl.TrimEnd('/')
$env:HUB_IT_PIPELINE_URL = $PipelineUrl.TrimEnd('/')
$env:HUB_IT_EVAL_URL = $EvalUrl.TrimEnd('/')
$env:HUB_IT_GATEWAY_URL = $GatewayUrl.TrimEnd('/')

Push-Location -LiteralPath $verificationRoot
try {
    # 使用调用者选定的 JDK 21，不修改系统环境或自动跳过测试。
    & mvn '-Pisolated-build,middleware-it' verify
    if ($LASTEXITCODE -ne 0) {
        throw '中间件验收失败，请查看测试报告；不能将部分连通判作验收通过。'
    }
} finally {
    Pop-Location
}
