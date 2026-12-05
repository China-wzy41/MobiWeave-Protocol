[CmdletBinding()]
param(
  [Parameter(Mandatory=$true)][ValidateSet('A','B','C')][string]$Board,
  [ValidatePattern('^COM[1-9][0-9]*$')][string]$Port,
  [string]$EsptoolPath,
  [ValidateRange(115200,921600)][int]$Baud=115200,
  [switch]$DryRun
)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$ready=Join-Path $root 'binaries\V1.6-IMAGES-READY'
if(-not (Test-Path -LiteralPath $ready)) {
  throw 'RelyV1.6 images were not rebuilt. binaries/STALE-RelyV1.5-do-not-flash holds the old 1.1.0-testready images and must not be flashed as V1.6. Build A-16MB, C-16MB and B-8MB into binaries/A-16MB, binaries/C-16MB and binaries/B-8MB, then create binaries/V1.6-IMAGES-READY.'
}
$size=if($Board -eq 'B') { 8 } else { 16 }
$id=@{A=1;C=2;B=3}[$Board]
$directory=Join-Path $root "binaries\$Board-${size}MB"
$manifestPath=Join-Path $root 'manifest.json'
if(-not (Test-Path -LiteralPath $manifestPath)) { throw 'manifest.json missing. Use the complete release folder.' }
$manifest=Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
$images=@(
  @{Offset='0x0';Name='MobiWeaveRelay.ino.bootloader.bin'},
  @{Offset='0x8000';Name='MobiWeaveRelay.ino.partitions.bin'},
  @{Offset='0xe000';Name='boot_app0.bin'},
  @{Offset='0x10000';Name='MobiWeaveRelay.ino.bin'}
)
foreach($item in $images) {
  $item.Path=Join-Path $directory $item.Name
  $relative="binaries/$Board-${size}MB/$($item.Name)"
  $record=@($manifest.files | Where-Object { $_.path -eq $relative })
  if($record.Count -ne 1) { throw "Missing manifest entry: $relative" }
  if((Get-FileHash -LiteralPath $item.Path -Algorithm SHA256).Hash -ne $record[0].sha256) { throw "Checksum mismatch: $relative" }
}
Write-Host "MobiWeave RelyV1.6: Board $Board, node $id, ESP32-S3, $size MB, console 115200."
Write-Host 'Writes bootloader, partition table, OTA selector and application. Keeps NVS at 0x9000..0xdfff.'
if($DryRun) {
  foreach($item in $images) { Write-Host "WRITE $($item.Offset) $($item.Name)" }
  Write-Host 'DRY_RUN_OK: image hashes checked; no serial port opened.'
  return
}
if(-not $Port) {
  $ports=[IO.Ports.SerialPort]::GetPortNames() | Sort-Object
  Write-Host ('Available ports: '+($ports -join ', '))
  $Port=Read-Host "Enter the COM port for board $Board (close Serial Monitor first)"
  $Port=$Port.Trim().ToUpperInvariant()
  if($Port -notmatch '^COM[1-9][0-9]*$') { throw 'Invalid COM port.' }
}
if(-not $EsptoolPath) {
  $base=Join-Path $env:LOCALAPPDATA 'Arduino15\packages\esp32\tools\esptool_py'
  $found=Get-ChildItem -LiteralPath $base -Filter esptool.exe -Recurse -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if($found) { $EsptoolPath=$found.FullName }
}
if(-not $EsptoolPath -or -not (Test-Path -LiteralPath $EsptoolPath)) { throw 'Install ESP32 3.3.4 or pass -EsptoolPath.' }
function Invoke-Esp([string[]]$ToolArgs) {
  $all=@('--chip','esp32s3','--port',$Port,'--baud',"$Baud")+$ToolArgs
  $output=& $EsptoolPath @all 2>&1
  $code=$LASTEXITCODE
  foreach($line in $output) { Write-Host "$line" }
  if($code -ne 0) { throw "esptool failed (exit $code). No subsequent write attempted." }
  return ($output -join "`n")
}
$identity=Invoke-Esp @('flash-id')
$match=[regex]::Match($identity,'Detected flash size:\s*(\d+)\s*MB',[Text.RegularExpressions.RegexOptions]::IgnoreCase)
if(-not $match.Success) { throw 'Cannot verify physical flash size from esptool output. No write attempted.' }
if([int]$match.Groups[1].Value -ne $size) { throw "Flash size mismatch. This package is for board $Board ($size MB). No write attempted." }
$backupDir=Join-Path $root 'backups'
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
$backup=Join-Path $backupDir ("{0}-{1}-{2}-boot-nvs.bin" -f $Board,$Port,(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null=Invoke-Esp @('read-flash','0x0','0x10000',$backup)
$bytes=[IO.File]::ReadAllBytes($backup)
if($bytes.Length -ne 0x10000) { throw 'Incomplete backup. No write attempted.' }
$validNvs=$false
for($pos=0x8000; $pos -lt 0x8c00; $pos+=32) {
  if([BitConverter]::ToUInt16($bytes,$pos) -ne 0x50aa) { break }
  if($bytes[$pos+2] -eq 1 -and $bytes[$pos+3] -eq 2) {
    $offset=[BitConverter]::ToUInt32($bytes,$pos+4)
    $length=[BitConverter]::ToUInt32($bytes,$pos+8)
    if($offset -eq 0x9000 -and $length -eq 0x5000) { $validNvs=$true }
  }
}
if(-not $validNvs) { throw "Existing NVS layout is not the V1 layout. Backup saved: $backup. No write attempted; keep this backup for review." }
$writeArgs=@('write-flash')
foreach($item in $images) { $writeArgs+=@($item.Offset,$item.Path) }
$null=Invoke-Esp $writeArgs
Write-Host "FLASH_OK: board $Board, node $id, $size MB. esptool verified written data."
Write-Host "Backup: $backup"
Write-Host 'Open Serial Monitor at 115200, send ? or reset the board. Expected firmware=1.1.1-phoneframe.'
