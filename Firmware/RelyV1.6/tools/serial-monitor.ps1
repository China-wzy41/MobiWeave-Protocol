[CmdletBinding()]
param([string]$Port,[string]$LogPath)
$ErrorActionPreference='Stop'
if(-not $Port) {
  Write-Host ('Available ports: '+(([IO.Ports.SerialPort]::GetPortNames() | Sort-Object) -join ', '))
  $Port=Read-Host 'COM port (close Arduino Serial Monitor first)'
}
$Port=$Port.Trim().ToUpperInvariant()
if($Port -notmatch '^COM[1-9][0-9]*$') { throw 'Invalid COM port.' }
if(-not $LogPath) {
  $dir=Join-Path (Split-Path $PSScriptRoot -Parent) 'test-logs'
  New-Item -ItemType Directory -Path $dir -Force | Out-Null
  $LogPath=Join-Path $dir ("$Port-"+(Get-Date -Format 'yyyyMMdd-HHmmss')+'.log')
}
$serial=New-Object IO.Ports.SerialPort $Port,115200,None,8,One
$serial.Encoding=New-Object Text.UTF8Encoding $false
$serial.DtrEnable=$false; $serial.RtsEnable=$false; $serial.NewLine="`n"
$writer=New-Object IO.StreamWriter $LogPath,$false,([Text.UTF8Encoding]::new($false))
$writer.AutoFlush=$true
try {
  $serial.Open()
  Write-Host "Logging to $LogPath. Type commands and Enter; ? is immediate. Esc exits."
  $serial.Write('?')
  $line=New-Object Text.StringBuilder
  while($serial.IsOpen) {
    $text=$serial.ReadExisting()
    if($text.Length) { [Console]::Write($text); $writer.Write($text) }
    while([Console]::KeyAvailable) {
      $key=[Console]::ReadKey($true)
      if($key.Key -eq [ConsoleKey]::Escape) { return }
      if($key.Key -eq [ConsoleKey]::Enter) {
        [Console]::WriteLine()
        $serial.WriteLine($line.ToString())
        $null=$line.Clear()
      } elseif($key.Key -eq [ConsoleKey]::Backspace) {
        if($line.Length) { $line.Length--; [Console]::Write("`b `b") }
      } elseif($key.KeyChar -eq '?' -and -not $line.Length) {
        $serial.Write('?')
      } elseif($key.KeyChar -ne [char]0 -and -not [char]::IsControl($key.KeyChar)) {
        $null=$line.Append($key.KeyChar)
        [Console]::Write($key.KeyChar)
      }
    }
    Start-Sleep -Milliseconds 10
  }
} finally { if($serial.IsOpen) { $serial.Close() }; $serial.Dispose(); $writer.Dispose() }
