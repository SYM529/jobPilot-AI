#requires -Version 5.1
<#
.SYNOPSIS
    配置 JobPilot AI 本地开发所需的 JDK 17 环境（仅当前 PowerShell 进程）。

.DESCRIPTION
    - JAVA_HOME 固定为 E:\jdk-17
    - 将该目录的 bin 幂等前置到当前进程 PATH（多次执行只保留一条，且位于最前）
    - 只修改当前 PowerShell 进程的环境变量；不写注册表、不改用户/系统环境变量
    - 不接管 Python，不修改任何 Python 相关变量
    - 校验 java.exe / javac.exe 存在，且主版本必须为 17

.NOTES
    用法（项目根目录）：
        . .\scripts\dev-env.ps1      # 点源，作用于当前会话
    失败时抛出异常（未捕获异常 → 进程退出码 1）。采用 throw 而非 exit，
    是为了避免点源调用时直接关闭用户终端。
    本文件必须以 UTF-8 with BOM 保存，否则 Windows PowerShell 5.1 会按 ANSI 解析中文而报错。
#>

$ErrorActionPreference = 'Stop'

$JdkHome  = 'E:\jdk-17'
$JdkBin   = Join-Path $JdkHome 'bin'
$JavaExe  = Join-Path $JdkBin 'java.exe'
$JavacExe = Join-Path $JdkBin 'javac.exe'

function Stop-DevEnv {
    param([string]$Message)
    Write-Host "[dev-env][ERROR] $Message" -ForegroundColor Red
    throw "[dev-env] $Message"
}

<#
    捕获原生命令输出。
    PS 5.1 陷阱：$ErrorActionPreference='Stop' 时，`cmd 2>&1` 会把子进程 stderr
    转成 NativeCommandError 终止性错误；java/javac 的 -version 恰好写 stderr。
    因此这里临时放宽偏好，只收集文本。
#>
function Get-NativeText {
    param(
        [Parameter(Mandatory = $true)][string]$Exe,
        [Parameter(Mandatory = $true)][string[]]$ArgList
    )
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $lines = & $Exe @ArgList 2>&1 | ForEach-Object { $_.ToString() }
    } finally {
        $ErrorActionPreference = $previous
    }
    return ($lines -join [Environment]::NewLine)
}

# ---------- 1. 存在性校验 ----------
if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) {
    Stop-DevEnv "未找到 Java 可执行文件：$JavaExe。请确认 JDK 17 已安装到 $JdkHome。"
}
if (-not (Test-Path -LiteralPath $JavacExe -PathType Leaf)) {
    Stop-DevEnv "未找到 javac：$JavacExe。当前 JDK 可能不是完整 JDK（JRE 不含编译器）。"
}

# ---------- 2. 版本校验（主版本必须为 17）----------
$versionText = Get-NativeText -Exe $JavaExe -ArgList @('-version')
if ($versionText -match 'version\s+"(\d+)') {
    $major = [int]$Matches[1]
} else {
    Stop-DevEnv "无法解析 Java 版本。原始输出：$versionText"
}
if ($major -ne 17) {
    Stop-DevEnv "JDK 版本不符合要求：期望 17，实际 $major。原始输出：$versionText"
}

# ---------- 3. 设置 JAVA_HOME（仅当前进程）----------
$env:JAVA_HOME = $JdkHome

# ---------- 4. 幂等前置 PATH ----------
# 归一化：去空白、去尾部分隔符、统一小写，避免 "E:\jdk-17\bin" 与 "e:\jdk-17\bin\" 被视为两项
function Get-NormalizedPathEntry {
    param([string]$Entry)
    if ([string]::IsNullOrWhiteSpace($Entry)) { return '' }
    return $Entry.Trim().TrimEnd('\').ToLowerInvariant()
}

$targetNorm = Get-NormalizedPathEntry $JdkBin

$currentEntries = @()
if (-not [string]::IsNullOrEmpty($env:Path)) {
    $currentEntries = @($env:Path -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
}

# 先移除所有等价项，再前置一次 —— 保证多次执行仅一条且位于最前
$filtered = @($currentEntries | Where-Object { (Get-NormalizedPathEntry $_) -ne $targetNorm })
$env:Path = (@($JdkBin) + $filtered) -join ';'

# ---------- 5. 结果输出与自检 ----------
Write-Host "[dev-env] JAVA_HOME = $env:JAVA_HOME" -ForegroundColor Green
Write-Host "[dev-env] 已前置 PATH = $JdkBin （仅当前 PowerShell 会话生效）" -ForegroundColor Green
Write-Host (Get-NativeText -Exe $JavaExe -ArgList @('-version'))
Write-Host (Get-NativeText -Exe $JavacExe -ArgList @('-version'))

$javaCmd = Get-Command java -ErrorAction SilentlyContinue
if ($null -ne $javaCmd) {
    $resolved = $javaCmd.Source
    Write-Host "[dev-env] 当前会话 java 解析 = $resolved" -ForegroundColor Green
    if ((Get-NormalizedPathEntry $resolved) -notlike '*jdk-17*') {
        Write-Host "[dev-env][WARN] java 未命中 JDK 17，请检查 PATH 顺序。" -ForegroundColor Yellow
    }
} else {
    Write-Host "[dev-env][WARN] 当前会话未解析到 java 命令。" -ForegroundColor Yellow
}

Write-Host "[dev-env] 完成。构建前可执行 .\mvnw.cmd -v 复核 Java 版本。" -ForegroundColor Green
