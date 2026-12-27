# Installs the setup .exe for this user, runs the installed app's own smoke checks, then starts it
# like a rider would: window, link type, one running copy. Files to keep go to build/windows.
$ErrorActionPreference = 'Stop'
$out = New-Item -ItemType Directory -Force build/windows
$built = @(Get-ChildItem app/desktop/build/compose/binaries/main/exe/*.exe)
if ($built.Count -ne 1) { throw "expected one installer, found $($built.Count)" }
$version = $built[0].BaseName -replace '^DAFT\.fit-', ''
$setup = Join-Path $out "daft-fit-$version-windows-x64-setup.exe"
Copy-Item $built[0] $setup
"{0} {1:N1} MB" -f (Split-Path $setup -Leaf), ((Get-Item $setup).Length / 1MB)

$p = Start-Process $setup -ArgumentList '/quiet', '/norestart' -PassThru -Wait
if ($p.ExitCode -ne 0) { throw "installer ended with $($p.ExitCode)" }
$exe = Join-Path $env:LOCALAPPDATA 'DAFT.fit\DAFT.fit.exe'
if (-not (Test-Path $exe)) { throw "not installed at $exe" }

$log = Join-Path $out 'smoke.txt'
$p = Start-Process $exe -ArgumentList '--smoke' -PassThru -RedirectStandardOutput $log -RedirectStandardError "$log.err"
if (-not $p.WaitForExit(120000)) { throw 'smoke checks did not end' }
Get-Content $log, "$log.err"
if ($p.ExitCode -ne 0) { throw "smoke checks ended with $($p.ExitCode)" }
if (-not (Select-String -Path $log -Pattern 'sealers=\[dpapi\]' -Quiet)) { throw 'the key storage of Windows was not used' }

function Running { @(Get-Process -Name 'DAFT.fit' -ErrorAction SilentlyContinue) }
Start-Process $exe
Start-Sleep 30
$windows = @(Running | Where-Object { $_.MainWindowHandle -ne 0 })
if ($windows.Count -ne 1) { throw "expected one window, found $($windows.Count)" }
$before = (Running).Count

$command = (Get-ItemProperty 'HKCU:\Software\Classes\daftfit\shell\open\command').'(default)'
if ($command -ne "`"$exe`" `"%1`"") { throw "daftfit:// opens $command" }
$data = Join-Path $env:APPDATA 'daft-fit'
$endpoint = Get-Content (Join-Path $data 'ai\endpoint.json') | ConvertFrom-Json
if (-not $endpoint.address.StartsWith('\\.\pipe\daft-fit-')) { throw "AI bridge at $($endpoint.address)" }

# A link while the app is open: the same window takes it, and the second launch ends.
Start-Process 'daftfit://club?bad'
Start-Sleep 12
if ((Running).Count -ne $before) { throw "a second copy kept running: $((Running).Count), was $before" }
if (@(Get-ChildItem (Join-Path $data 'open')).Count -ne 0) { throw 'the open app did not take the link' }

Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$shot = New-Object System.Drawing.Bitmap $b.Width, $b.Height
[System.Drawing.Graphics]::FromImage($shot).CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
$shot.Save((Join-Path $out 'window.png'))

Running | Stop-Process -Force
'Installed, started, link handed over.'
