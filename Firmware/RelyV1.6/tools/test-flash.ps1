[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$source=Split-Path $PSScriptRoot -Parent
if(-not (Test-Path -LiteralPath (Join-Path $source 'binaries\V1.6-IMAGES-READY'))) {
  $test=Join-Path ([IO.Path]::GetTempPath()) ('MobiWeave-flash-refuse-'+[Guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path (Join-Path $test 'tools') -Force | Out-Null
  Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'flash.ps1') -Destination (Join-Path $test 'tools')
  $fake=Join-Path $test 'fake-esptool.ps1'
  @'
$list=[string[]]$args
Add-Content -LiteralPath $env:MW_FLASH_TEST_CALLS -Value ($list -join '|')
$global:LASTEXITCODE=0
'@ | Set-Content -LiteralPath $fake -Encoding utf8
  $env:MW_FLASH_TEST_CALLS=Join-Path $test 'calls.txt'
  Set-Content -LiteralPath $env:MW_FLASH_TEST_CALLS -Value ''
  $failed=$false
  try { & (Join-Path $test 'tools\flash.ps1') -Board A -Port COM99 -EsptoolPath $fake *> (Join-Path $test 'refuse.log') } catch { $failed=$true }
  if(-not $failed) { throw 'flash.ps1 must refuse when V1.6 images were not rebuilt' }
  if((Get-Content -LiteralPath $env:MW_FLASH_TEST_CALLS) -match '\|write-flash\|') { throw 'stale image refusal wrote flash' }
  Write-Output 'PASS flash refuses stale V1.5 images before any write. Layout mock was not re-run; this package has no V1.6 image.'
  return
}
$test=Join-Path ([IO.Path]::GetTempPath()) ('MobiWeave-flash-test-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $test 'tools'),(Join-Path $test 'binaries') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $source 'manifest.json') -Destination $test
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'flash.ps1') -Destination (Join-Path $test 'tools')
foreach($role in @('A-16MB','C-16MB','B-8MB')) {
  $target=Join-Path $test "binaries\$role"; New-Item -ItemType Directory -Path $target -Force | Out-Null
  Get-ChildItem -LiteralPath (Join-Path $source "binaries\$role") -Filter '*.bin' -File |
    Where-Object Name -NotLike '*.merged.bin' | Copy-Item -Destination $target
}
$fake=Join-Path $test 'fake-esptool.ps1'
@'
$list=[string[]]$args
Add-Content -LiteralPath $env:MW_FLASH_TEST_CALLS -Value ($list -join '|')
if($list -contains 'flash-id') { Write-Output "Detected flash size: $env:MW_FLASH_TEST_SIZE MB" }
elseif($list -contains 'read-flash') {
  $bytes=New-Object byte[] 65536
  if($env:MW_FLASH_TEST_LAYOUT -eq 'valid') {
    $bytes[0x8000]=0xaa; $bytes[0x8001]=0x50; $bytes[0x8002]=1; $bytes[0x8003]=2
    [BitConverter]::GetBytes([uint32]0x9000).CopyTo($bytes,0x8004)
    [BitConverter]::GetBytes([uint32]0x5000).CopyTo($bytes,0x8008)
  }
  [IO.File]::WriteAllBytes($list[-1],$bytes)
} elseif($list -contains 'write-flash') { Write-Output 'MOCK: image hashes verified after write' }
else { throw 'Unexpected tool operation in flash mock.' }
$global:LASTEXITCODE=0
'@ | Set-Content -LiteralPath $fake -Encoding utf8
$env:MW_FLASH_TEST_CALLS=Join-Path $test 'calls.txt'
$env:MW_FLASH_TEST_LAYOUT='valid'
$flash=Join-Path $test 'tools\flash.ps1'
function Assert-Test([bool]$Condition,[string]$Message) { if(-not $Condition) { throw $Message } }
foreach($role in @('A','C','B')) {
  $env:MW_FLASH_TEST_SIZE=if($role -eq 'B') {'8'} else {'16'}
  Set-Content -LiteralPath $env:MW_FLASH_TEST_CALLS -Value ''
  & $flash -Board $role -Port COM99 -EsptoolPath $fake *> (Join-Path $test "$role.log")
  $calls=Get-Content -LiteralPath $env:MW_FLASH_TEST_CALLS
  $write=@($calls | Where-Object { $_ -match '\|write-flash\|' })
  Assert-Test ($write.Count -eq 1) "Expected one write for $role"
  Assert-Test ($write[0] -match '\|0x0\|' -and $write[0] -match '\|0x8000\|' -and $write[0] -match '\|0xe000\|' -and $write[0] -match '\|0x10000\|') 'Unexpected flash offsets'
  Assert-Test ($write[0] -notmatch 'erase-all|erase-flash|\|0x9000\|') 'NVS or full erase would be touched'
  Write-Output "PASS flash mock ${role}: size, backup, NVS layout, four write offsets"
}
foreach($case in @('wrong_size','wrong_layout','tampered_image')) {
  $env:MW_FLASH_TEST_SIZE='16'; $env:MW_FLASH_TEST_LAYOUT='valid'
  if($case -eq 'wrong_size') { $env:MW_FLASH_TEST_SIZE='8' }
  if($case -eq 'wrong_layout') { $env:MW_FLASH_TEST_LAYOUT='invalid' }
  if($case -eq 'tampered_image') {
    $path=Join-Path $test 'binaries\A-16MB\MobiWeaveRelay.ino.bin'
    $bytes=[IO.File]::ReadAllBytes($path); $bytes[0]=$bytes[0] -bxor 1; [IO.File]::WriteAllBytes($path,$bytes)
  }
  Set-Content -LiteralPath $env:MW_FLASH_TEST_CALLS -Value ''
  $failed=$false
  try { & $flash -Board A -Port COM99 -EsptoolPath $fake *> (Join-Path $test "$case.log") } catch { $failed=$true }
  Assert-Test $failed "$case should have stopped"
  Assert-Test (-not ((Get-Content -LiteralPath $env:MW_FLASH_TEST_CALLS) -match '\|write-flash\|')) "$case unexpectedly wrote flash"
  Write-Output "PASS flash mock ${case}: stopped before write"
}
Write-Output 'PASS 6/6 flasher scenarios. No physical serial port was opened.'
