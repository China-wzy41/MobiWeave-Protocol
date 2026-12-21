param([switch]$Test)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$fw=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$refs='PresentationCore','PresentationFramework','WindowsBase' | ForEach-Object {"/reference:$fw\WPF\$_.dll"}
New-Item -ItemType Directory -Path build -Force | Out-Null
& "$PSScriptRoot\icon.ps1"
& "$fw\csc.exe" /win32icon:build\studio.ico /nologo /target:winexe /platform:x64 /codepage:65001 /optimize+ /out:"build\MW S1.1.exe" /resource:View.xaml,View.xaml /resource:Lab.xaml,Lab.xaml @refs /reference:System.Xaml.dll /reference:System.Web.Extensions.dll /reference:System.Windows.Forms.dll *.cs
if($LASTEXITCODE){throw 'Compilation failed'}
if($Test){
    $fixture='..\..\Firmware\releases\RV2.2\build\protocol.log'
    if(Test-Path $fixture){Copy-Item $fixture build/firmware-sample.txt}
    $proc=Start-Process -FilePath "$PWD\build\MW S1.1.exe" -WorkingDirectory "$PWD\build" -ArgumentList '--self-test' -WindowStyle Hidden -PassThru -Wait
    if($proc.ExitCode){Get-Content -Encoding UTF8 build/test-error.txt;throw 'Tests failed'}
    Get-Content -Encoding UTF8 build/test-result.txt
}
