[CmdletBinding()]
param([ValidateSet('A','B','C','All')][string]$Board='All', [string]$CliPath)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if(-not $CliPath) {
  $candidates=@('D:\work11、\resources\app\lib\backend\resources\arduino-cli.exe',
    "$env:LOCALAPPDATA\Programs\Arduino IDE\resources\app\lib\backend\resources\arduino-cli.exe")
  $cmd=Get-Command arduino-cli -ErrorAction SilentlyContinue
  if($cmd) { $CliPath=$cmd.Source }
  foreach($p in $candidates) { if(-not $CliPath -and (Test-Path -LiteralPath $p)) { $CliPath=$p } }
}
if(-not $CliPath) { throw 'Pass -CliPath with the installed arduino-cli.exe path.' }
$tempRoot=Join-Path ([IO.Path]::GetTempPath()) 'MobiWeave-V1.6-build'
New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null
$data=Join-Path $env:LOCALAPPDATA 'Arduino15'
$user=Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'Arduino'
$yaml=Join-Path $tempRoot 'arduino-cli.yaml'
@{ data=$data; user=$user } | Out-Null
@"
directories:
  data: $($data.Replace('\','/'))
  downloads: $($tempRoot.Replace('\','/'))/downloads
  user: $($user.Replace('\','/'))
"@ | Set-Content -LiteralPath $yaml -Encoding utf8
$targets=@(@{Role='A';Id=1;Flash=16},@{Role='C';Id=2;Flash=16},@{Role='B';Id=3;Flash=8})
foreach($t in $targets) {
  if($Board -ne 'All' -and $Board -ne $t.Role) { continue }
  $name="$($t.Role)-$($t.Flash)MB"
  $out=Join-Path $root "binaries\$name"
  $build=Join-Path $tempRoot $name
  $sketch=Join-Path $tempRoot 'source\MobiWeaveRelay'
  $log=Join-Path $root "validation\build-$name.log"
  New-Item -ItemType Directory -Path $build,$out,$sketch -Force | Out-Null
  Get-ChildItem -LiteralPath (Join-Path $root 'Firmware\nodes\MobiWeaveRelay') -File | Copy-Item -Destination $sketch -Force
  $fqbn="esp32:esp32:esp32s3:FlashSize=$($t.Flash)M,FlashMode=qio,PSRAM=disabled,CDCOnBoot=default,USBMode=hwcdc,PartitionScheme=default"
  Write-Host "Building $name (node $($t.Id))..."
  Push-Location $build
  try {
    & $CliPath --config-file $yaml compile --jobs 1 --fqbn $fqbn --build-property "compiler.cpp.extra_flags=-DMW_NODE_ID=$($t.Id)" --build-path $build --output-dir $out --warnings all $sketch *> $log
    $code=$LASTEXITCODE
  } finally { Pop-Location }
  if($code -ne 0) { Get-Content -LiteralPath $log -Tail 30; throw "Build failed: $log" }
  Copy-Item -LiteralPath (Join-Path $data 'packages\esp32\hardware\esp32\3.3.4\tools\partitions\boot_app0.bin') -Destination (Join-Path $out 'boot_app0.bin') -Force
  Get-Content -LiteralPath $log -Tail 8
}
