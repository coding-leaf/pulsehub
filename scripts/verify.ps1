<#
.SYNOPSIS
    PulseHub unified verification gate (Windows PowerShell 5.1 & PowerShell 7+).

.DESCRIPTION
    Runs fast guardrails, static/unit checks, and (unless -Fast is specified)
    full test suites and production web build. Fails fast on the first error
    and prints a pass/fail summary with elapsed time.

.PARAMETER Fast
    Skip slow full-suite checks (Maven tests, pytest, and web production build).

.EXAMPLE
    pwsh -NoProfile -File scripts/verify.ps1 -Fast
    pwsh -NoProfile -File scripts/verify.ps1
#>
[CmdletBinding()]
param(
    [switch]$Fast
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ScriptStart = [System.Diagnostics.Stopwatch]::StartNew()
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$StepResults = New-Object System.Collections.Generic.List[object]
$Failed = $false
$ExitCode = 0

function Invoke-VerifyStep {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][scriptblock]$Action
    )

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    Write-Host ''
    Write-Host ('=' * 72) -ForegroundColor Cyan
    Write-Host "==> $Name" -ForegroundColor Cyan
    Write-Host ('=' * 72) -ForegroundColor Cyan

    $stepFailed = $false
    try {
        $global:LASTEXITCODE = 0
        & $Action
    }
    catch {
        $stepFailed = $true
        Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    }
    finally {
        $sw.Stop()
    }

    if ($stepFailed) {
        $StepResults.Add([PSCustomObject]@{
            Name    = $Name
            Status  = 'FAIL'
            Elapsed = $sw.Elapsed
        })
        Write-Host "[FAIL] $Name ($($sw.Elapsed.TotalSeconds.ToString('F2'))s)" -ForegroundColor Red
        $script:Failed = $true
        if ($script:ExitCode -eq 0) {
            $script:ExitCode = 1
        }
        throw [System.OperationCanceledException]::new("Verification failed at step: $Name")
    }

    $StepResults.Add([PSCustomObject]@{
        Name    = $Name
        Status  = 'PASS'
        Elapsed = $sw.Elapsed
    })
    Write-Host "[PASS] $Name ($($sw.Elapsed.TotalSeconds.ToString('F2'))s)" -ForegroundColor Green
}

function Invoke-Native {
    param(
        [Parameter(Mandatory = $true)][string]$Command,
        [string[]]$Arguments = @()
    )

    $cmdInfo = Get-Command $Command -ErrorAction SilentlyContinue
    if (-not $cmdInfo) {
        throw "Required command not found in PATH: $Command"
    }

    $global:LASTEXITCODE = 0
    & $Command @Arguments
    $code = $LASTEXITCODE
    if ($null -ne $code -and $code -ne 0) {
        $script:ExitCode = $code
        throw "Command exited with code $code`: $Command $($Arguments -join ' ')"
    }
}

function Write-Summary {
    $ScriptStart.Stop()
    $passCount = @($StepResults | Where-Object { $_.Status -eq 'PASS' }).Count
    $failCount = @($StepResults | Where-Object { $_.Status -eq 'FAIL' }).Count
    $modeLabel = if ($Fast) { 'FAST' } else { 'FULL' }

    Write-Host ''
    Write-Host ('=' * 72) -ForegroundColor DarkGray
    Write-Host "PulseHub Verification Summary ($modeLabel)" -ForegroundColor White
    Write-Host ('-' * 72) -ForegroundColor DarkGray
    foreach ($res in $StepResults) {
        $color = if ($res.Status -eq 'PASS') { 'Green' } else { 'Red' }
        $secs = $res.Elapsed.TotalSeconds.ToString('F2')
        Write-Host ("  [{0}] {1} ({2}s)" -f $res.Status, $res.Name, $secs) -ForegroundColor $color
    }
    Write-Host ('-' * 72) -ForegroundColor DarkGray
    $totalSecs = $ScriptStart.Elapsed.TotalSeconds.ToString('F2')
    $summaryColor = if ($Failed) { 'Red' } else { 'Green' }
    Write-Host ("Result: {0} passed, {1} failed | Total elapsed: {2}s" -f $passCount, $failCount, $totalSecs) -ForegroundColor $summaryColor
    Write-Host ('=' * 72) -ForegroundColor DarkGray
}

Push-Location $RepoRoot
try {
    $modeBanner = if ($Fast) { 'FAST mode (guardrails + static + unit checks)' } else { 'FULL mode (guardrails + static + unit + full tests + build)' }
    Write-Host "PulseHub Verify | Repo: $RepoRoot | $modeBanner" -ForegroundColor White

    # --- Fast Guardrails (always run) ---

    Invoke-VerifyStep '[Guardrail] Forbidden legacy UI copy scan (apps/web/src)' {
        $webSrc = Join-Path $RepoRoot 'apps/web/src'
        if (-not (Test-Path -LiteralPath $webSrc)) {
            throw "Directory not found: $webSrc"
        }

        # Unicode-escaped so PowerShell 5.1 reads the pattern identically without BOM.
        # Terms: Zhenxiang Maichong | Piyao | Dajia | Fanzhuan | Koujing Fenqi | Mangqu Yujing
        $forbiddenPattern = '\u771f\u76f8\u8109\u51b2|\u8f9f\u8c23|\u6253\u5047|\u53cd\u8f6c|\u53e3\u5f84\u5206\u6b67|\u76f2\u533a\u9884\u8b66'
        $regex = [regex]::new($forbiddenPattern)
        $allowedExt = @('.ts', '.tsx', '.js', '.jsx', '.mjs', '.cjs', '.vue', '.css', '.scss', '.html', '.json', '.svg', '.md')
        $hits = New-Object System.Collections.Generic.List[string]

        Get-ChildItem -LiteralPath $webSrc -Recurse -File | ForEach-Object {
            if ($allowedExt -contains $_.Extension.ToLowerInvariant()) {
                $lines = [System.IO.File]::ReadAllLines($_.FullName, [System.Text.Encoding]::UTF8)
                for ($i = 0; $i -lt $lines.Length; $i++) {
                    $m = $regex.Match($lines[$i])
                    if ($m.Success) {
                        $rel = $_.FullName.Substring($RepoRoot.Length).TrimStart('\', '/')
                        $hits.Add("${rel}:$($i + 1): matched '$($m.Value)'")
                    }
                }
            }
        }

        if ($hits.Count -gt 0) {
            foreach ($h in $hits) {
                Write-Host "  $h" -ForegroundColor Red
            }
            throw "Found $($hits.Count) forbidden legacy UI copy match(es) in apps/web/src."
        }
        Write-Host 'No forbidden legacy UI copy found in apps/web/src.'
    }

    Invoke-VerifyStep '[Guardrail] Sensitive lexicon SHA-256 parity' {
        $javaLexicon = Join-Path $RepoRoot 'apps/api-java/src/main/resources/compliance/sensitive_lexicon.json'
        $pyLexicon = Join-Path $RepoRoot 'apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json'

        if (-not (Test-Path -LiteralPath $javaLexicon)) {
            throw "File not found: $javaLexicon"
        }
        if (-not (Test-Path -LiteralPath $pyLexicon)) {
            throw "File not found: $pyLexicon"
        }

        $javaHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $javaLexicon).Hash.ToLowerInvariant()
        $pyHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $pyLexicon).Hash.ToLowerInvariant()

        Write-Host "  java   : $javaHash"
        Write-Host "  worker : $pyHash"

        if ($javaHash -ne $pyHash) {
            throw 'sensitive_lexicon.json SHA-256 mismatch between api-java and worker-py.'
        }
        Write-Host 'sensitive_lexicon.json files are byte-for-byte identical.'
    }

    Invoke-VerifyStep '[Guardrail] MongoDB @Field snake_case check' {
        $domainDir = Join-Path $RepoRoot 'apps/api-java/src/main/java/com/pulsehub/api/domain'
        if (-not (Test-Path -LiteralPath $domainDir)) {
            throw "Directory not found: $domainDir"
        }

        # Case-sensitive regex via .NET Regex (default is case-sensitive).
        $regex = [regex]::new('@Field\("[^"]*[A-Z][^"]*"\)')
        $hits = New-Object System.Collections.Generic.List[string]

        Get-ChildItem -LiteralPath $domainDir -Recurse -Filter '*.java' -File | ForEach-Object {
            $lines = [System.IO.File]::ReadAllLines($_.FullName, [System.Text.Encoding]::UTF8)
            for ($i = 0; $i -lt $lines.Length; $i++) {
                $m = $regex.Match($lines[$i])
                if ($m.Success) {
                    $rel = $_.FullName.Substring($RepoRoot.Length).TrimStart('\', '/')
                    $hits.Add("${rel}:$($i + 1): $($m.Value)")
                }
            }
        }

        if ($hits.Count -gt 0) {
            foreach ($h in $hits) {
                Write-Host "  $h" -ForegroundColor Red
            }
            throw "Found $($hits.Count) non-snake_case @Field annotation(s) containing uppercase letters."
        }
        Write-Host 'All MongoDB @Field annotations under domain/ are lowercase/snake_case.'
    }

    Invoke-VerifyStep '[Guardrail] Docker Compose config validation (dev)' {
        Invoke-Native 'docker' @('compose', '-f', 'deploy/docker-compose.yml', 'config', '-q')
        Write-Host 'deploy/docker-compose.yml is valid.'
    }

    Invoke-VerifyStep '[Guardrail] Docker Compose config validation (prod)' {
        Invoke-Native 'docker' @('compose', '-f', 'deploy/docker-compose.prod.yml', 'config', '-q')
        Write-Host 'deploy/docker-compose.prod.yml is valid.'
    }

    # --- Fast Static & Unit Checks (always run) ---

    Invoke-VerifyStep '[Python] Ruff lint check' {
        Invoke-Native 'python' @('-m', 'ruff', 'check', 'apps/worker-py')
    }

    Invoke-VerifyStep '[Python] Ruff format check' {
        Invoke-Native 'python' @('-m', 'ruff', 'format', '--check', 'apps/worker-py')
    }

    Invoke-VerifyStep '[Python] Worker CLI health' {
        Invoke-Native 'python' @('-X', 'utf8', '-c', "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))")
    }

    Invoke-VerifyStep '[Web] ESLint check' {
        Invoke-Native 'pnpm' @('--dir', 'apps/web', 'lint')
    }

    Invoke-VerifyStep '[Web] Prettier format check' {
        Invoke-Native 'pnpm' @('--dir', 'apps/web', 'format:check')
    }

    Invoke-VerifyStep '[Web] Vitest unit tests' {
        Invoke-Native 'pnpm' @('--dir', 'apps/web', 'test')
    }

    Invoke-VerifyStep '[Web] TypeScript type-check' {
        Invoke-Native 'pnpm' @('--dir', 'apps/web', 'type-check')
    }

    # --- Full Checks (skipped with -Fast) ---

    if (-not $Fast) {
        Invoke-VerifyStep '[Java] Maven test suite' {
            Invoke-Native 'mvn' @('-f', 'apps/api-java/pom.xml', 'test')
        }

        Invoke-VerifyStep '[Python] Pytest test suite' {
            Invoke-Native 'python' @('-m', 'pytest', 'apps/worker-py/tests')
        }

        Invoke-VerifyStep '[Web] Production build' {
            Invoke-Native 'pnpm' @('--dir', 'apps/web', 'build')
        }
    }
    else {
        Write-Host ''
        Write-Host 'Skipping full checks (-Fast): Java Maven tests, Python pytest, Web production build.' -ForegroundColor Yellow
    }
}
catch [System.OperationCanceledException] {
    # Step already logged failure details.
}
catch {
    $Failed = $true
    if ($ExitCode -eq 0) {
        $ExitCode = 1
    }
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
}
finally {
    Pop-Location
    Write-Summary
}

if ($Failed) {
    exit $ExitCode
}
exit 0
