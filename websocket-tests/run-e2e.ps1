# The end-to-end checks over sockets (docs/ARCHITECTURE.md 8): the test server on the JVM's engine (on HotSpot and as
# a GraalVM native image) and on Node's, each checked by real browsers (browser/browser-check.mjs) and, where wstest is
# given, by Autobahn's fuzzing client (autobahn/run-autobahn.ps1).
#
#   sbt --server -batch "websocketTests/testServerClasspath; websocketTestsJS/fastLinkJS"
#   native-image @target/e2e/native-image.args     (only for the engine native-image; see docs/ARCHITECTURE.md 8)
#   pwsh -File websocket-tests/run-e2e.ps1 [-Engines jvm,native-image,node] [-Browsers chromium,firefox,webkit] [-Wstest <path>]
#
# Writes what each step printed to target/e2e/ and exits 1 if a step failed.
param(
    [string[]]$Engines = @("jvm", "node"),
    [string[]]$Browsers = @("chromium", "firefox", "webkit"),
    [string]$Wstest = ""
)
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$out  = Join-Path $root "target\e2e"
New-Item -ItemType Directory -Force $out | Out-Null
$failed = @()

function Start-TestServer([string]$engine) {
    $log = Join-Path $out "server-$engine.log"
    if ($engine -eq "jvm") {
        $cp = Get-Content (Join-Path $root "target\test-server.classpath") -Raw
        $argFile = Join-Path $out "server-jvm.args"
        # An argument file: the class path is longer than Windows lets a command line be.
        Set-Content -Path $argFile -Encoding ascii -Value ("-Dstdout.encoding=UTF-8`n-cp`n`"" + $cp.Trim().Replace('\', '\\') + "`"`ncom.anjunar.scalaee.websocket.tests.server.TestServer`n0")
        $p = Start-Process -FilePath "java" -ArgumentList "@`"$argFile`"" -PassThru -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError "$log.err"
    } elseif ($engine -eq "native-image") {
        $exe = Join-Path $out "test-server.exe"
        $p = Start-Process -FilePath $exe -ArgumentList "0" -PassThru -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError "$log.err"
    } else {
        $main = Join-Path $root "target\out\sjs1\scala-3.9.0\scala-ee-websocket-tests\scala-ee-websocket-tests-fastopt\main.js"
        $p = Start-Process -FilePath "node" -ArgumentList "`"$main`" 0" -PassThru -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError "$log.err"
    }
    for ($i = 0; $i -lt 300; $i++) {
        Start-Sleep -Milliseconds 100
        $line = Get-Content $log -ErrorAction SilentlyContinue | Where-Object { $_ -match '^(listening|failed)' } | Select-Object -First 1
        if ($line) { break }
        if ($p.HasExited) { break }
    }
    if (-not ($line -match '^listening (\d+)')) { throw "the $engine test server did not start: $line $(Get-Content "$log.err" -Raw -ErrorAction SilentlyContinue)" }
    return @{ Process = $p; Port = [int]$Matches[1] }
}

foreach ($engine in $Engines) {
    $server = Start-TestServer $engine
    $base = "http://127.0.0.1:$($server.Port)"
    Write-Output "== $engine test server on $base"
    try {
        $browserLog = Join-Path $out "browser-$engine.txt"
        & node (Join-Path $PSScriptRoot "browser\browser-check.mjs") $base @Browsers *> $browserLog
        $code = $LASTEXITCODE
        Get-Content $browserLog | Where-Object { $_ -match '^(PASS|FAIL)|expected' } | ForEach-Object { "   $_" }
        if ($code -ne 0) { $failed += "browsers on $engine" }
        if ($Wstest -ne "") {
            $autobahnLog = Join-Path $out "autobahn-$engine.txt"
            & pwsh -NoProfile -File (Join-Path $PSScriptRoot "autobahn\run-autobahn.ps1") -Wstest $Wstest -Port $server.Port -Agent $engine *> $autobahnLog
            $code = $LASTEXITCODE
            Get-Content (Join-Path $root "target\autobahn\summary-$engine.txt") | Select-Object -First 8 | ForEach-Object { "   $_" }
            if ($code -ne 0) { $failed += "Autobahn on $engine" }
        }
    } finally {
        try { Invoke-WebRequest -Uri "$base/shutdown" -UseBasicParsing -TimeoutSec 5 | Out-Null } catch { }
        if (-not $server.Process.WaitForExit(15000)) {
            Write-Output "   the $engine test server did not stop within 15 s after /shutdown: killed"
            $server.Process.Kill()
            $failed += "stop of the $engine server"
        } else {
            Write-Output "   the $engine test server stopped after /shutdown"
        }
    }
}
if ($failed.Count -gt 0) { Write-Output "FAILED: $($failed -join ', ')"; exit 1 } else { Write-Output "all passed"; exit 0 }
