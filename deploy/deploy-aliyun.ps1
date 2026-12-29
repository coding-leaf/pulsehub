<#
.SYNOPSIS
  Fast prebuilt deploy to Aliyun (`ssh aliyun`, `/opt/pulsehub`).

.DESCRIPTION
  Builds only selected components locally (never runs Maven/Vite/pip dependency downloads
  on the 2C/1.7G Aliyun server), backs up current remote artifacts as `*.prev`, uploads
  only changed artifacts via compressed scp, and recreates only the selected app containers
  with `--no-deps` so Mongo/Redis/Qdrant stay untouched.

.EXAMPLE
  # Deploy everything (api-java, worker, web)
  pwsh deploy/deploy-aliyun.ps1

  # Deploy only frontend (~5-15s total)
  pwsh deploy/deploy-aliyun.ps1 -Services web

  # Deploy only Python worker (~15-25s total)
  pwsh deploy/deploy-aliyun.ps1 -Services worker

  # Reuse already-built local target/pulsehub-api-*.jar and apps/web/dist
  pwsh deploy/deploy-aliyun.ps1 -Services api-java,web -SkipLocalBuild
#>
[CmdletBinding()]
param(
  [ValidateSet('all', 'api-java', 'worker', 'web')]
  [string[]]$Services = @('all'),
  [string]$SshHost = 'aliyun',
  [string]$RemoteDir = '/opt/pulsehub',
  [int]$RemotePort = 8088,
  [switch]$SkipLocalBuild,
  [switch]$SyncContracts
)

$ErrorActionPreference = 'Stop'

function Assert-LastExit {
  param([string]$Step)
  if ($LASTEXITCODE -ne 0) {
    throw "$Step failed with exit code $LASTEXITCODE"
  }
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$DeployAll = $Services -contains 'all'
$DoApi = $DeployAll -or ($Services -contains 'api-java')
$DoWorker = $DeployAll -or ($Services -contains 'worker')
$DoWeb = $DeployAll -or ($Services -contains 'web')

$ComposeTargets = @()
if ($DoApi) { $ComposeTargets += 'api-java' }
if ($DoWorker) { $ComposeTargets += @('worker-consumer', 'worker-scheduler') }
if ($DoWeb) { $ComposeTargets += 'web' }

if ($ComposeTargets.Count -eq 0) {
  throw 'No target services selected.'
}

$StageDir = Join-Path ([System.IO.Path]::GetTempPath()) ("pulsehub-deploy-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null

$sw = [System.Diagnostics.Stopwatch]::StartNew()

try {
  Write-Host "==> Target host: $SshHost | Remote dir: $RemoteDir | Services: $($ComposeTargets -join ', ')" -ForegroundColor Cyan

  # 1. Local build & pack
  if ($DoApi) {
    if (-not $SkipLocalBuild) {
      Write-Host "==> Building api-java JAR locally..." -ForegroundColor Cyan
      mvn -f (Join-Path $RepoRoot 'apps/api-java/pom.xml') -B -DskipTests package
      Assert-LastExit 'mvn package'
    }
    $jar = Get-ChildItem -Path (Join-Path $RepoRoot 'apps/api-java/target') -Filter 'pulsehub-api-*.jar' |
      Where-Object { $_.Name -notlike '*.original' } |
      Sort-Object LastWriteTime -Descending |
      Select-Object -First 1
    if (-not $jar) {
      throw 'Built pulsehub-api-*.jar not found in apps/api-java/target (omit -SkipLocalBuild to build).'
    }
    Copy-Item $jar.FullName (Join-Path $StageDir 'app.jar')
  }

  if ($DoWeb) {
    if (-not $SkipLocalBuild) {
      Write-Host "==> Building web dist locally..." -ForegroundColor Cyan
      pnpm --dir (Join-Path $RepoRoot 'apps/web') build
      Assert-LastExit 'pnpm build'
    }
    $distDir = Join-Path $RepoRoot 'apps/web/dist'
    if (-not (Test-Path (Join-Path $distDir 'index.html'))) {
      throw 'apps/web/dist/index.html not found (omit -SkipLocalBuild to build).'
    }
    tar -czf (Join-Path $StageDir 'web-dist.tar.gz') -C $distDir .
    Assert-LastExit 'tar web-dist'
  }

  if ($DoWorker) {
    Write-Host "==> Packing worker-py src..." -ForegroundColor Cyan
    tar -czf (Join-Path $StageDir 'worker-src.tar.gz') -C (Join-Path $RepoRoot 'apps/worker-py') src pyproject.toml
    Assert-LastExit 'tar worker-src'
  }

  if ($SyncContracts -or $DeployAll) {
    Copy-Item (Join-Path $RepoRoot 'contracts/openapi-skeleton.yaml') (Join-Path $StageDir 'openapi-skeleton.yaml')
  }

  Write-Host "==> Staged artifacts:" -ForegroundColor Cyan
  Get-ChildItem $StageDir | ForEach-Object {
    Write-Host ("    {0,-24} {1,8:N1} KB" -f $_.Name, ($_.Length / 1KB))
  }

  # 2. Upload
  Write-Host "==> Uploading artifacts via compressed scp..." -ForegroundColor Cyan
  ssh -o BatchMode=yes $SshHost "rm -rf /tmp/ph-deploy && mkdir -p /tmp/ph-deploy"
  Assert-LastExit 'ssh mkdir /tmp/ph-deploy'

  $filesToCopy = @(Get-ChildItem -File $StageDir | ForEach-Object { $_.Name })
  Push-Location $StageDir
  try {
    scp -C -o BatchMode=yes $filesToCopy "${SshHost}:/tmp/ph-deploy/"
    Assert-LastExit 'scp upload'
  }
  finally {
    Pop-Location
  }

  # 3. Backup, swap, and recreate ONLY selected app containers (--no-deps keeps DB containers untouched)
  $swapLines = @(
    'set -e',
    "cd '$RemoteDir'"
  )
  if ($DoApi) {
    $swapLines += @(
      'cp -f prebuilt/app.jar prebuilt/app.jar.prev 2>/dev/null || true',
      'cp -f /tmp/ph-deploy/app.jar prebuilt/app.jar'
    )
  }
  if ($DoWeb) {
    $swapLines += @(
      'rm -rf prebuilt/web-dist.prev',
      'if [ -d prebuilt/web-dist ]; then mv prebuilt/web-dist prebuilt/web-dist.prev; fi',
      'mkdir -p prebuilt/web-dist',
      'tar -xzf /tmp/ph-deploy/web-dist.tar.gz -C prebuilt/web-dist'
    )
  }
  if ($DoWorker) {
    $swapLines += @(
      'rm -rf apps/worker-py/src.prev',
      'if [ -d apps/worker-py/src ]; then cp -a apps/worker-py/src apps/worker-py/src.prev; fi',
      'rm -rf apps/worker-py/src',
      'tar -xzf /tmp/ph-deploy/worker-src.tar.gz -C apps/worker-py'
    )
  }
  if ($SyncContracts -or $DeployAll) {
    $swapLines += 'cp -f /tmp/ph-deploy/openapi-skeleton.yaml contracts/openapi-skeleton.yaml'
  }

  $targetArg = $ComposeTargets -join ' '
  $swapLines += @(
    "docker compose --env-file .env -f deploy/docker-compose.prod.yml -f deploy/docker-compose.aliyun.yml up -d --no-deps --build $targetArg",
    'rm -rf /tmp/ph-deploy',
    'docker ps --filter "name=pulsehub" --format "{{.Names}} | {{.Status}}"',
    "curl -sS -o /dev/null -w 'root:%{http_code}\n' http://127.0.0.1:$RemotePort/",
    "curl -sS -o /dev/null -w 'health:%{http_code}\n' http://127.0.0.1:$RemotePort/api/v1/health"
  )

  $remoteScript = $swapLines -join "`n"
  Write-Host "==> Applying on $SshHost (with --no-deps)..." -ForegroundColor Cyan
  $remoteScript | ssh -o BatchMode=yes $SshHost 'tr -d "\r" | bash -s'
  Assert-LastExit 'remote deploy'

  $sw.Stop()
  Write-Host ("==> Deploy complete in {0:N1}s" -f $sw.Elapsed.TotalSeconds) -ForegroundColor Green
}
finally {
  Remove-Item -Recurse -Force $StageDir -ErrorAction SilentlyContinue
}
