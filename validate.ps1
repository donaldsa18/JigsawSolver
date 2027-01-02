[CmdletBinding()]
param(
    [ValidateSet('quick', 'full')]
    [string]$Mode = 'quick',
    [ValidateSet('solver-lib', 'solver-cli', 'all')]
    [string]$Module = 'all',
    [string]$Tests,
    [switch]$Offline
)

if ($Mode -eq 'quick' -and [string]::IsNullOrWhiteSpace($Tests)) {
    Write-Error 'Quick validation requires -Tests with explicit test classes or methods.'
    exit 2
}
if ($Mode -eq 'full' -and ($Module -ne 'all' -or -not [string]::IsNullOrEmpty($Tests))) {
    Write-Error 'Full validation runs all modules and tests; do not supply -Module or -Tests.'
    exit 2
}
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Error 'Maven is required on PATH.'
    exit 127
}

$mavenArgs = @('--batch-mode', '--no-transfer-progress', '-Djava.awt.headless=true')
if ($Offline) {
    $mavenArgs += '-o'
}
if ($Mode -eq 'quick') {
    if ($Module -ne 'all') {
        $mavenArgs += @('-pl', $Module)
        if ($Module -eq 'solver-cli') {
            $mavenArgs += '-am'
        }
    }
    $mavenArgs += @('spotless:check', 'test', "-Dtest=$Tests", '-Dsurefire.failIfNoSpecifiedTests=false')
    Write-Output 'Quick feedback: formatting, Error Prone compilation and selected tests.'
    Write-Output 'Deferred: PMD, CPD, SpotBugs, coverage reports/gates and packaging/smoke checks. Run full before merge.'
} else {
    $mavenArgs += @('clean', 'verify')
}

$executedTests = 0
$failedTests = 0
$watch = [System.Diagnostics.Stopwatch]::StartNew()
Push-Location $PSScriptRoot
try {
    & mvn @mavenArgs 2>&1 | ForEach-Object {
        Write-Output $_
        if ("$_" -match 'Tests run:\s*(\d+), Failures:\s*(\d+), Errors:\s*(\d+), Skipped:\s*(\d+)') {
            $executedTests += [int]$Matches[1] - [int]$Matches[4]
            $failedTests += [int]$Matches[2] + [int]$Matches[3]
        }
    }
    $result = $LASTEXITCODE
} finally {
    Pop-Location
    $watch.Stop()
}
if ($result -ne 0) {
    exit $result
}
if ($Mode -eq 'quick' -and $failedTests -gt 0) {
    Write-Error 'Selected tests reported failures/errors even though Maven returned success.'
    exit 1
}
if ($Mode -eq 'quick' -and $executedTests -eq 0) {
    Write-Error 'No selected tests executed. Correct -Tests/-Module; this is not successful validation.'
    exit 1
}
Write-Output ("{0} validation passed in {1:N1}s." -f $Mode, $watch.Elapsed.TotalSeconds)
exit 0
