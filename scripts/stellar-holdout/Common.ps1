# 只读解析本机配置，避免执行文件内容或把配置传播给无关子进程。
function Read-StellarEnv([string]$Path, [string]$KeyPattern = '^[A-Z][A-Z0-9_]*$') {
    $values = @{}
    foreach ($line in [IO.File]::ReadLines((Resolve-Path -LiteralPath $Path).Path)) {
        if ($line -match '^\s*(?:#.*)?$') { continue }
        if ($line -notmatch '^\s*(?:export\s+)?([A-Z][A-Z0-9_]*)\s*=(.*)$') {
            throw "配置格式错误，预期 KEY=VALUE（$Path）"
        }
        $key = $Matches[1]
        $value = $Matches[2].Trim()
        if ($key -notmatch $KeyPattern) { continue }
        if ($values.ContainsKey($key)) { throw "配置重复：$key（$Path）" }
        if ($value -match '^(["''])(.*)\1$') { $value = $Matches[2] }
        $values[$key] = $value
    }
    return $values
}

function Get-StellarJava([string]$Name = 'java') {
    if ($env:JAVA_HOME) { return (Get-Command (Join-Path $env:JAVA_HOME "bin/$Name.exe") -ErrorAction Stop).Source }
    return (Get-Command "$Name.exe" -ErrorAction Stop).Source
}

# 按实际启动的 JAR 与 Python 源文件标记构建，避免把工作区 HEAD 当成已部署版本。
function Get-StellarBuildId([hashtable]$Jars, [string]$PythonRoot) {
    $artifacts = foreach ($module in ($Jars.Keys | Sort-Object)) {
        $module + ':' + (Get-FileHash -LiteralPath $Jars[$module] -Algorithm SHA256).Hash
    }
    $sources = foreach ($file in (Get-ChildItem (Join-Path $PythonRoot 'app') -Recurse -File -Filter '*.py' | Sort-Object FullName)) {
        [IO.Path]::GetRelativePath($PythonRoot, $file.FullName) + ':' + (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash
    }
    if (-not $sources) { throw '未找到星笺 Python 应用源码。' }
    $bytes = [Text.Encoding]::UTF8.GetBytes((@($artifacts) + @($sources)) -join "`n")
    return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
}

function Wait-StellarEndpoint([string]$Uri, [int]$Seconds = 90, [string]$Certificate) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    do {
        try {
            if ($Certificate) {
                & curl.exe --silent --fail --max-time 3 --cacert $Certificate --output NUL $Uri
                if ($LASTEXITCODE -eq 0) { return }
            } else {
                $null = Invoke-WebRequest -Uri $Uri -TimeoutSec 3
                return
            }
        } catch {
            # 等候有界；最终错误只显示地址，具体原因在服务日志。
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    throw "服务就绪检查超时：$Uri"
}
