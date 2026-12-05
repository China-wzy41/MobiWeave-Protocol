[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$root=(Get-Item -LiteralPath (Split-Path $PSScriptRoot -Parent)).FullName
$files=@(Get-ChildItem -LiteralPath $root -Recurse -File | Where-Object {
  $_.Name -notin @('manifest.json','SHA256SUMS.txt') -and
  $_.FullName -notmatch '\\(backups|test-logs)\\'
} | Sort-Object FullName | ForEach-Object {
  [ordered]@{path=$_.FullName.Substring($root.Length+1).Replace('\','/');bytes=$_.Length;
    sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
})
$manifest=[ordered]@{
  archive='RelyV1.6';firmware='1.1.1-phoneframe';wire_version=1;arduino_esp32='3.3.4';
  images='not-rebuilt';
  targets=@(@{board='A';node=1;flash_mb=16},@{board='C';node=2;flash_mb=16},@{board='B';node=3;flash_mb=8});
  files=$files
}
[IO.File]::WriteAllText((Join-Path $root 'manifest.json'),($manifest | ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false))
$lines=$files | ForEach-Object { "$($_.sha256)  $($_.path)" }
[IO.File]::WriteAllLines((Join-Path $root 'SHA256SUMS.txt'),[string[]]$lines,[Text.UTF8Encoding]::new($false))
Write-Output "Manifest: $($files.Count) files checked."
