# Autobahn's fuzzing client against the test server (docs/ARCHITECTURE.md 8): the cases for text frames and closing.
#
#   pwsh -File websocket-tests/autobahn/run-autobahn.ps1 -Wstest <path to wstest> -Port <port> -Agent jvm
#
# The test server (websocket-tests/.../server/TestServer.scala) must be running on the port; its endpoint /echo sends
# every text message back. wstest is Autobahn's tool, AutobahnTestSuite on Python 2.7 (it has no Python 3 version);
# nothing here installs it. The cases are those of fuzzingclient.json: 1.1 (text frames), 2 (pings and pongs), 3
# (reserved bits), 4 (reserved opcodes), 5 (fragmentation), 6 (UTF-8), 7 (closing), 9.1 (large text messages, up to 16
# MiB) and 10 (fragmentation of large messages). Not 1.2 and 9.2 (binary messages: the endpoint API takes none and
# answers them with 1003, section 1), and not 12 and 13 (permessage-deflate, not negotiated).
#
# Writes the reports to target/autobahn/reports/ and a summary, one line per case whose result is not OK, plus the
# counts, to target/autobahn/summary-<agent>.txt. Exits 1 if any case FAILED.
param(
    [Parameter(Mandatory = $true)][string]$Wstest,
    [Parameter(Mandatory = $true)][int]$Port,
    [string]$Agent = "jvm",
    [string]$Path = "/echo"
)
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$out  = Join-Path $root "target\autobahn"
New-Item -ItemType Directory -Force $out | Out-Null
$name = "scala-ee-websocket-$Agent"
$spec = Get-Content (Join-Path $PSScriptRoot "fuzzingclient.json") -Raw | ConvertFrom-Json
$spec.servers = @(@{ agent = $name; url = "ws://127.0.0.1:$Port$Path" })
$spec.outdir  = ($out + "\reports") -replace '\\', '/'
$specFile = Join-Path $out "fuzzingclient-$Agent.json"
$spec | ConvertTo-Json -Depth 5 | Set-Content -Path $specFile -Encoding ascii
Push-Location $out
try { & $Wstest -m fuzzingclient -s $specFile | Out-Host }
finally { Pop-Location }

$index  = Get-Content (Join-Path $out "reports\index.json") -Raw | ConvertFrom-Json
$cases  = @($index.$name.PSObject.Properties)
$counts = @{}
$lines  = New-Object System.Collections.Generic.List[string]
foreach ($c in ($cases | Sort-Object { ($_.Name -split '\.' | ForEach-Object { '{0:D4}' -f [int]$_ }) -join '.' })) {
    $b = $c.Value.behavior
    $counts[$b] = 1 + [int]$counts[$b]
    if ($b -ne "OK") { $lines.Add("$($c.Name) $b, close $($c.Value.behaviorClose), remote close code $($c.Value.remoteCloseCode)") }
}
$summary = @("Autobahn fuzzing client against $name (ws://127.0.0.1:$Port$Path), $($cases.Count) cases") +
    ($counts.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Name) $($_.Value)" }) + "" + $lines
$summary | Set-Content -Path (Join-Path $out "summary-$Agent.txt") -Encoding utf8
$summary | Write-Output
if ($counts.ContainsKey("FAILED")) { exit 1 } else { exit 0 }
