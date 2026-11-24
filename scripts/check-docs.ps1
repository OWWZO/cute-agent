$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$failures = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

function Add-Failure([string]$Message) {
    $script:failures.Add($Message)
}

function Add-Warning([string]$Message) {
    $script:warnings.Add($Message)
}

# 1. 根目录只允许少量入口文档。
$rootDocs = Get-ChildItem -LiteralPath $root -Filter *.md -File
if ($rootDocs.Count -gt 5) {
    Add-Failure "根目录 Markdown 过多：$($rootDocs.Count) 篇（上限 5）"
}

# 2. 特性编号必须唯一。
$specRoot = Join-Path $root "specs"
if (Test-Path -LiteralPath $specRoot) {
    $duplicates = Get-ChildItem -LiteralPath $specRoot -Directory |
        ForEach-Object {
            if ($_.Name -match "^(\d+)") {
                [pscustomobject]@{ Number = $Matches[1]; Name = $_.Name }
            }
        } |
        Group-Object Number |
        Where-Object Count -gt 1

    foreach ($group in $duplicates) {
        $names = ($group.Group | ForEach-Object { $_.Name }) -join ", "
        Add-Failure "特性编号重复：$($group.Name) -> $names"
    }
}

# 3. docs 体积异常时提醒。
$docsRoot = Join-Path $root "docs"
if (Test-Path -LiteralPath $docsRoot) {
    $sum = (Get-ChildItem -LiteralPath $docsRoot -Recurse -File |
        Measure-Object Length -Sum).Sum
    $mb = [math]::Round($sum / 1MB, 1)
    if ($mb -gt 150) {
        Add-Warning "docs 体积偏大：$mb MB，检查是否又放入了生成物"
    }
}

# 4. 进行中计划建议带 frontmatter。
$activeRoot = Join-Path $root "docs\plans\active"
if (Test-Path -LiteralPath $activeRoot) {
    $activePlans = Get-ChildItem -LiteralPath $activeRoot -Filter *.md -File
    if ($activePlans.Count -gt 0) {
        $withFrontmatter = 0
        foreach ($file in $activePlans) {
            $firstLine = Get-Content -LiteralPath $file.FullName -TotalCount 1 -Encoding UTF8
            if ($firstLine -eq "---") {
                $withFrontmatter++
            }
        }
        if ($withFrontmatter -lt $activePlans.Count) {
            Add-Warning "进行中计划 frontmatter：$withFrontmatter/$($activePlans.Count)"
        }
    }
}

# 5. 检查当前入口文档的本地链接。
$linkFiles = New-Object System.Collections.Generic.List[System.IO.FileInfo]
foreach ($path in @(
    "docs\README.md",
    "docs\DOCUMENTATION.md",
    "specs\README.md",
    "docs\architecture\README.md",
    "docs\architecture\runtime\README.md",
    "docs\dev-ops\ubuntu\README.md",
    "docs\dev-ops\ubuntu\server-bundle\README.md"
)) {
    $full = Join-Path $root $path
    if (Test-Path -LiteralPath $full) {
        $linkFiles.Add((Get-Item -LiteralPath $full))
    }
}
foreach ($dir in @("docs\plans\active", "docs\product")) {
    $full = Join-Path $root $dir
    if (Test-Path -LiteralPath $full) {
        Get-ChildItem -LiteralPath $full -Filter *.md -File |
            ForEach-Object { $linkFiles.Add($_) }
    }
}

$brokenLinks = New-Object System.Collections.Generic.List[string]
foreach ($file in $linkFiles) {
    foreach ($line in Get-Content -LiteralPath $file.FullName -Encoding UTF8) {
        $start = 0
        while (($start = $line.IndexOf('](', $start)) -ge 0) {
            $end = $line.IndexOf(')', $start + 2)
            if ($end -lt 0) {
                break
            }
            $link = $line.Substring($start + 2, $end - $start - 2).Trim()
            $start = $end + 1
            if ($link -eq "链接") {
                continue
            }
            if ($link -match "^(https?:|mailto:|#)") {
                continue
            }
            $link = $link.Split("#")[0]
            if ([string]::IsNullOrWhiteSpace($link)) {
                continue
            }
            if ($link.Contains("{") -or $link.Contains("}")) {
                continue
            }
            $target = Join-Path (Split-Path -Parent $file.FullName) $link
            if (!(Test-Path -LiteralPath $target)) {
                $brokenLinks.Add("$($file.FullName): $link")
            }
        }
    }
}
if ($brokenLinks.Count -gt 0) {
    Add-Warning "本地链接失效：$($brokenLinks.Count) 处"
    $brokenLinks | Select-Object -First 15 | ForEach-Object {
        Add-Warning "  $_"
    }
}

Write-Host "== docs check =="
Write-Host "root markdown: $($rootDocs.Count)"
Write-Host "failures: $($failures.Count)"
Write-Host "warnings: $($warnings.Count)"
foreach ($item in $failures) { Write-Host "FAIL $item" }
foreach ($item in $warnings) { Write-Host "WARN $item" }

if ($failures.Count -gt 0) {
    exit 1
}
