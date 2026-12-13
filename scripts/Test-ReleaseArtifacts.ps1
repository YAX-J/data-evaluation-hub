<#
.SYNOPSIS
核对验收清单与当前四个待打包的服务 JAR，仅验证制品一致性，不替代验收结论。
.PARAMETER Summary
本次 Verify-All.ps1 输出的 summary.json 路径。
#>
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Summary)

$ErrorActionPreference = 'Stop'
$repositoryRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$record = Get-Content -LiteralPath $Summary -Raw -Encoding utf8 | ConvertFrom-Json
$head = git -C $repositoryRoot rev-parse --verify HEAD
if ($LASTEXITCODE -ne 0 -or $record.Commit -cne $head) {
    throw '当前提交与制品清单不符'
}
if ($record.Dirty) {
    Write-Warning '构建时存在未提交的改动，提交号不能单独标识该构建。'
}
$modules = @('hub-control-plane', 'hub-eval-engine', 'hub-gateway', 'hub-pipeline')
if (@($record.Artifacts).Count -ne $modules.Count) {
    throw '清单必须包含四个服务的制品'
}
foreach ($module in $modules) {
    # 只从仓库固定目录发现输入文件，不使用外部清单指定的路径读取文件。
    $entries = @($record.Artifacts | Where-Object Module -CEQ $module)
    $folder = "target/isolated-build/$module"
    $files = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot $folder) -Filter "$module-*.jar" -File)
    if ($entries.Count -ne 1 -or $files.Count -ne 1) { throw "$module 缺少唯一制品" }
    $entry = $entries[0]
    $file = $files[0]
    if ($entry.File -cne "$folder/$($file.Name)" -or $entry.Bytes -ne $file.Length -or
        $entry.Sha256 -ne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash) {
        throw "$module 与验收时的制品不一致"
    }
}
Write-Host "四服务制品与清单一致。原验收退出码为 $($record.ExitCode)。"
