# Installs the obfaryn CLI from a GitHub Release zip (Windows).
#
# Usage:
#   iwr https://raw.githubusercontent.com/peco2282/Obfaryn/main/scripts/install.ps1 -UseBasicParsing | iex
#
# Env vars:
#   OBFARYN_VERSION   Version to install (default: latest release)
#   OBFARYN_HOME      Install directory (default: %LOCALAPPDATA%\obfaryn)
$ErrorActionPreference = "Stop"

function Info($Message) { Write-Host "==> " -ForegroundColor Cyan -NoNewline; Write-Host $Message }
function Ok($Message)   { Write-Host "OK  " -ForegroundColor Green -NoNewline; Write-Host $Message }
function Warn($Message) { Write-Host "!   " -ForegroundColor Yellow -NoNewline; Write-Host $Message }

function Show-Banner {
    $art = @(
        '   ____  __    ____',
        '  / __ \/ /_  / __/___ ________  ______',
        ' / / / / __ \/ /_/ __ `/ ___/ / / / __ \',
        '/ /_/ / /_/ / __/ /_/ / /  / /_/ / / / /',
        '\____/_.___/_/  \__,_/_/   \__, /_/ /_/',
        '                           /____/'
    )
    $color = if ($env:NO_COLOR) { $Host.UI.RawUI.ForegroundColor } else { "Magenta" }
    foreach ($line in $art) { Write-Host $line -ForegroundColor $color }
    Write-Host ""
    Write-Host "Obfaryn" -ForegroundColor $color -NoNewline
    Write-Host " — JVM Bytecode Obfuscator"
    Write-Host ""
}
Show-Banner

$Repo = "peco2282/Obfaryn"
$InstallDir = if ($env:OBFARYN_HOME) { $env:OBFARYN_HOME } else { "$env:LOCALAPPDATA\obfaryn" }

if ($env:OBFARYN_VERSION) {
    $Version = $env:OBFARYN_VERSION
} else {
    Info "Resolving latest release..."
    $Latest = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/latest"
    $Version = $Latest.tag_name -replace '^v', ''
}

$Archive = "obfaryn-$Version.zip"
$Url = "https://github.com/$Repo/releases/download/v$Version/$Archive"
$TempZip = Join-Path $env:TEMP $Archive
$TempExtract = Join-Path $env:TEMP "obfaryn-extract-$Version"

Info "Downloading obfaryn $Version..."
Invoke-WebRequest -Uri $Url -OutFile $TempZip

if (Test-Path $TempExtract) { Remove-Item $TempExtract -Recurse -Force }
Expand-Archive -Path $TempZip -DestinationPath $TempExtract
Remove-Item $TempZip

Info "Installing to $InstallDir..."
# Confirm the extracted root exists BEFORE removing the existing install, so a corrupt archive
# does not delete the current installation and then fail the move.
$ExtractedRoot = Get-ChildItem -Path $TempExtract -Directory | Select-Object -First 1
if (-not $ExtractedRoot) { throw "extracted archive is missing its root directory; existing install left untouched" }
if (Test-Path $InstallDir) { Remove-Item $InstallDir -Recurse -Force }
Move-Item -Path $ExtractedRoot.FullName -Destination $InstallDir
Remove-Item $TempExtract -Recurse -Force

$BinDir = Join-Path $InstallDir "bin"
$UserPath = [Environment]::GetEnvironmentVariable("Path", "User")
if ($UserPath -notlike "*$BinDir*") {
    [Environment]::SetEnvironmentVariable("Path", "$UserPath;$BinDir", "User")
    Warn "Added $BinDir to your user PATH. Restart your terminal for it to take effect."
}

Write-Host ""
Ok "Installed obfaryn $Version to $InstallDir"
Write-Host "Run: " -NoNewline; Write-Host "obfaryn --help" -ForegroundColor White
Write-Host "No PowerShell tab-completion is generated yet (picocli only emits bash/zsh scripts); see README's 'Shell completion' section." -ForegroundColor DarkGray
