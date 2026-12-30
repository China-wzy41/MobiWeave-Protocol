param([string]$Python='python',[string]$Compiler='g++')
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..')
New-Item -Type Directory -Path build -Force | Out-Null
& $Python tests/vectors.py | Set-Content -Encoding Ascii build/vectors.h
if($LASTEXITCODE){throw 'Could not generate vectors'}
$src='Wire','Routes','Network','Board','Phone','Monitor' | ForEach-Object {"MobiWeaveV2/$_.cpp"}
$flags='-std=c++17','-Wall','-Wextra','-Werror','-pedantic','-O1','-Ibuild','-IMobiWeaveV2','-Itests/mock','-fexec-charset=UTF-8'
foreach($t in 'protocol','strict','diag','serial'){
[string[]]$extra = switch($t){'protocol'{'tests/test.cpp'} 'strict'{'-DMW_STRICT_V2','tests/test.cpp'} 'diag'{'tests/diagnostics.cpp'} 'serial'{'-DCONFIG_IDF_TARGET_ESP32S3=1','MobiWeaveV2/Hardware.cpp','tests/serial_loop.cpp'}}
& $Compiler @flags @src @extra -o build/$t.exe
if($LASTEXITCODE){exit 1}
& ".\build\$t.exe" | Set-Content -Encoding utf8 "build/$t.log"
if($LASTEXITCODE){exit 1}
Get-Content "build/$t.log" | Select-String 'PASS|mw":'
}
& .\build\serial.exe fail-readback | Set-Content -Encoding utf8 build/failed-boot.log
if($LASTEXITCODE){exit 1}
Get-Content build/failed-boot.log | Select-Object -Last 1
