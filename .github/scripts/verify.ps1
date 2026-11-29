param([switch]$Production)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$wrapper = Join-Path $repoRoot $(if ($IsWindows) { 'gradlew.bat' } else { 'gradlew' })

function Run-Native([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with $LASTEXITCODE" }
}

if (!$IsWindows) { Run-Native chmod @('+x', $wrapper) }
$properties = @('-Pcg.repos.enableLocal=false')
Run-Native $wrapper (@('-p', $repoRoot, '--console=plain', '--no-configuration-cache', ':build', ':runServer', '-Psmoke_test=true') + $properties)

if ($Production) {
    & (Join-Path $PSScriptRoot 'production-smoke.ps1') -GradleArguments $properties -VerifyLegacyWorld
}
