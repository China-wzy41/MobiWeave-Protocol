[CmdletBinding()]
param([string]$Compiler='C:\Program Files\CodeBlocks\MinGW\bin\g++.exe')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$env:PATH=(Split-Path $Compiler -Parent)+';'+$env:PATH
$testRoot=Join-Path ([IO.Path]::GetTempPath()) 'MobiWeave-V1.6-tests'
New-Item -ItemType Directory -Path $testRoot -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $root 'Firmware') -Destination $testRoot -Recurse -Force
$src=Join-Path $testRoot 'Firmware\nodes\MobiWeaveRelay'
$exe=Join-Path $testRoot 'test_relay.exe'
$compileLog=Join-Path $root 'validation\host-compile.log'
Push-Location $testRoot
try {
  & $Compiler -std=c++17 -O2 -Wall -Wextra -Wpedantic -Werror -static (Join-Path $testRoot 'Firmware\tests\relay\test_relay.cpp') (Join-Path $src 'RelayNode.cpp') (Join-Path $src 'mw_wire.cpp') -o $exe *> $compileLog
  if($LASTEXITCODE -ne 0) { Get-Content -LiteralPath $compileLog; throw 'Host test compile failed.' }
  & $exe *> (Join-Path $root 'validation\host-tests.log')
  $code=$LASTEXITCODE
  Get-Content -LiteralPath (Join-Path $root 'validation\host-tests.log')
  if(Test-Path -LiteralPath '.\simulation-flow.log') { Copy-Item -LiteralPath '.\simulation-flow.log' -Destination (Join-Path $root 'validation\simulation-flow.log') -Force }
  if(Test-Path -LiteralPath '.\simulation-collision.log') { Copy-Item -LiteralPath '.\simulation-collision.log' -Destination (Join-Path $root 'validation\simulation-collision.log') -Force }
  if($code -ne 0) { throw 'Host scenario failed.' }
} finally { Pop-Location }
