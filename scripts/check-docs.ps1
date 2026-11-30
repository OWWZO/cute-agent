$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$failures = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

function Add-Failure([string]$Message) { $script:failures.Add($Message) }
function Add-Warning([string]$Message) { $script:warnings.Add($Message) }

$rootDocs = Get-ChildItem -LiteralPath $root -Filter *.md -File
if ($rootDocs.Count -gt 5) { Add-Failure "root markdown too many: $($rootDocs.Count)" }

$specRoot = Join-Path $root "specs"
if (Test-Path -LiteralPath $specRoot) {
    $duplicates = Get-ChildItem -LiteralPath $specRoot -Directory | ForEach-Object {
        if ($_.Name -match '^(\d+)') { [pscustomobject]@{ Number = $Matches[1]; Name = $_.Name } }
    } | Group-Object Number | Where-Object Count -gt 1
    foreach ($group in $duplicates) {
        $names = ($group.Group | ForEach-Object { $_.Name }) -join ', '
        Add-Failure "duplicate spec number: $($group.Name) -> $names"
    }
}

$docsRoot = Join-Path $root "docs"
if (Test-Path -LiteralPath $docsRoot) {
    $sum = (Get-ChildItem -LiteralPath $docsRoot -Recurse -File | Measure-Object Length -Sum).Sum
    $mb = [math]::Round($sum / 1MB, 1)
    if ($mb -gt 150) { Add-Warning "docs size large: $mb MB" }
}

$activeRoot = Join-Path $root "docs\plans\active"
if (Test-Path -LiteralPath $activeRoot) {
    $activePlans = Get-ChildItem -LiteralPath $activeRoot -Filter *.md -File
    if ($activePlans.Count -gt 0) {
        $withFrontmatter = 0
        foreach ($file in $activePlans) {
            $firstLine = Get-Content -LiteralPath $file.FullName -TotalCount 1 -Encoding UTF8
            if ($firstLine -eq '---') { $withFrontmatter++ }
        }
        if ($withFrontmatter -lt $activePlans.Count) {
            Add-Warning "active plan frontmatter: $withFrontmatter/$($activePlans.Count)"
        }
    }
}

$linkFiles = New-Object System.Collections.Generic.List[System.IO.FileInfo]
$linkPaths = @(
    'docs\README.md',
    'docs\DOCUMENTATION.md',
    'docs\AGENT-DOC-ENTRY.md',
    'docs\DOCS-VERSION.md',
    'docs\ownership.md',
    'docs\zread\README.md',
    'specs\README.md',
    'docs\architecture\README.md',
    'docs\architecture\runtime\README.md',
    'docs\dev-ops\ubuntu\README.md',
    'docs\dev-ops\ubuntu\server-bundle\README.md'
)
foreach ($path in $linkPaths) {
    $full = Join-Path $root $path
    if (Test-Path -LiteralPath $full) { $linkFiles.Add((Get-Item -LiteralPath $full)) }
}
$linkDirs = @('docs\plans\active', 'docs\product', 'docs\architecture', 'docs\guides', 'docs\reference', 'docs\rfcs', 'docs\zread')
foreach ($dir in $linkDirs) {
    $full = Join-Path $root $dir
    if (Test-Path -LiteralPath $full) {
        Get-ChildItem -LiteralPath $full -Recurse -Filter *.md -File | ForEach-Object { $linkFiles.Add($_) }
    }
}

$brokenLinks = New-Object System.Collections.Generic.List[string]
$needle = [string]::Concat(']', '(')
foreach ($file in $linkFiles) {
    if ($file.FullName -like '*\docs\zread\2026-11-29-111909\*') { continue }
    foreach ($line in Get-Content -LiteralPath $file.FullName -Encoding UTF8) {
        $start = 0
        while (($start = $line.IndexOf($needle, $start)) -ge 0) {
            $end = $line.IndexOf(')', $start + 2)
            if ($end -lt 0) { break }
            $link = $line.Substring($start + 2, $end - $start - 2).Trim()
            $start = $end + 1
            if ($link -match '^(https?:|mailto:|#)') { continue }
            $link = $link.Split([char]35)[0]
            if ([string]::IsNullOrWhiteSpace($link)) { continue }
            if ($link.Contains([char]123) -or $link.Contains([char]125)) { continue }
            $target = Join-Path (Split-Path -Parent $file.FullName) $link
            if (!(Test-Path -LiteralPath $target)) { $brokenLinks.Add(($file.FullName + ' -> ' + $link)) }
        }
    }
}
if ($brokenLinks.Count -gt 0) {
    Add-Warning "broken local links: $($brokenLinks.Count)"
    $brokenLinks | Select-Object -First 15 | ForEach-Object { Add-Warning ('  ' + $_) }
}

$extendedCheck = Join-Path $PSScriptRoot 'check-docs-extended.ps1'
if (Test-Path -LiteralPath $extendedCheck) {
    Write-Host ''
    # 用独立进程跑：同进程 `&` 调用时，子脚本里的 exit 会连父脚本一起结束，
    # 而且子脚本成功时不会写 exit 0，$LASTEXITCODE 可能残留上一条 rg/git 的 1。
    # 独立进程 + 明确的 $LASTEXITCODE 才是可靠信号。
    $hostExe = (Get-Process -Id $PID).Path
    $hostArgs = @('-NoProfile', '-File', $extendedCheck)
    if ($PSVersionTable.PSEdition -eq 'Desktop') {
        $hostArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $extendedCheck)
    }
    $extendedOutput = @(& $hostExe @hostArgs 2>&1)
    $extendedExit = $LASTEXITCODE
    $extendedOutput | ForEach-Object { Write-Host $_ }
    if ($extendedExit -ne 0) { Add-Failure 'extended docs check failed' }
}

Write-Host '== docs check =='
Write-Host "root markdown: $($rootDocs.Count)"
Write-Host "broken links: $($brokenLinks.Count)"
Write-Host "failures: $($failures.Count)"
Write-Host "warnings: $($warnings.Count)"
foreach ($item in $failures) { Write-Host ('FAIL ' + $item) }
foreach ($item in $warnings) { Write-Host ('WARN ' + $item) }

if ($failures.Count -gt 0) { exit 1 }
