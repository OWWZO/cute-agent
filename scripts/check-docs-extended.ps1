param(
    # 测试可传固定日期（yyyy-MM-dd）；默认取当前日期，避免脚本随快照日期漂移。
    [string]$AsOf = ""
)

$ErrorActionPreference = "Stop"

$scriptDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $scriptDirectory
$docsRoot = Join-Path $root "docs"
$allowedTypes = @("tutorial", "how-to", "reference", "explanation", "runbook", "decision", "plan")
$allowedStatuses = @("draft", "active", "done", "superseded", "archived")
$today = if ([string]::IsNullOrWhiteSpace($AsOf)) { Get-Date } else { Get-Date -Date $AsOf }

$failures = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

function Add-Failure([string]$Message) { $script:failures.Add($Message) }
function Add-Warning([string]$Message) { $script:warnings.Add($Message) }

function Read-Frontmatter([string]$Path) {
    $lines = Get-Content -LiteralPath $Path -Encoding UTF8
    if ($lines.Count -eq 0 -or $lines[0] -ne "---") { return @{} }
    $data = @{}
    for ($index = 1; $index -lt $lines.Count; $index++) {
        if ($lines[$index] -eq "---") { break }
        if ($lines[$index] -match "^([A-Za-z_]+):\s*(.*)$") {
            $data[$Matches[1]] = $Matches[2].Trim()
        }
    }
    return $data
}

$stableDirs = @(
    "docs\product",
    "docs\architecture",
    "docs\guides",
    "docs\reference",
    "docs\rfcs"
)
$stableFiles = New-Object System.Collections.Generic.List[System.IO.FileInfo]
foreach ($dir in $stableDirs) {
    $full = Join-Path $root $dir
    if (Test-Path -LiteralPath $full) {
        Get-ChildItem -LiteralPath $full -Recurse -Filter *.md -File |
            Where-Object {
                $_.FullName -notmatch '\\_templates\\' -and
                $_.FullName -notmatch '\\archive\\' -and
                $_.Name -ne "README.md" -and
                $_.Name -ne "index.md"
            } |
            ForEach-Object { $stableFiles.Add($_) }
    }
}
$decisionFile = Join-Path $root "docs\decisions.md"
if (Test-Path -LiteralPath $decisionFile) { $stableFiles.Add((Get-Item -LiteralPath $decisionFile)) }

$activePlans = Join-Path $root "docs\plans\active"
if (Test-Path -LiteralPath $activePlans) {
    Get-ChildItem -LiteralPath $activePlans -Filter *.md -File |
        Where-Object {
            $fm = Read-Frontmatter $_.FullName
            $fm.ContainsKey("status") -and $fm["status"] -in @("active", "draft")
        } |
        ForEach-Object { $stableFiles.Add($_) }
}

$missingFrontmatter = 0
$missingOwner = 0
$missingVerifiedCommit = 0
$staleActiveDocs = 0
$brokenSupersedes = 0
$missingEvidenceSections = 0
$missingCodeAnchors = 0
$missingTestAnchors = 0
$brokenCodeAnchors = 0
$staleVerifiedCommits = 0
$staleDiagramRevisions = 0
$missingDiagramSources = 0
$diagramSourcePairs = 0

$currentHead = ""
$headDistance = -1
try {
    $currentHead = (& git rev-parse HEAD 2>$null).Trim()
    if ($currentHead) {
        $distanceText = (& git rev-list --count "$currentHead..HEAD" 2>$null).Trim()
        if ($distanceText -match '^\d+$') { $headDistance = [int]$distanceText }
    }
} catch {
    $currentHead = ""
    $headDistance = -1
}

function Test-CodeAnchor([string]$MarkdownPath, [string]$Anchor) {
    $candidate = $Anchor -replace '`', ''
    if ([string]::IsNullOrWhiteSpace($candidate)) { return $false }
    if ($candidate -match '^(https?:|mailto:|#)') { return $true }
    if ($candidate -notmatch '[\./]') { return $true }
    if ($candidate -match '[*{}<>\[\]]') { return $true }
    $candidate = $candidate.TrimStart('.', '/')
    $full = Join-Path $root $candidate
    if (Test-Path -LiteralPath $full) { return $true }
    $fileName = Split-Path -Leaf $candidate
    if ([string]::IsNullOrWhiteSpace($fileName)) { return $true }
    # ForEach-Object 里的 return 只结束当前脚本块，不会返回外层函数；
    # 这里必须先收集结果再判断，否则「只按文件名存在」的锚点永远判定失败。
    $matchedFiles = @(rg --files -g $fileName 2>$null)
    if ($matchedFiles.Count -gt 0) { return $true }
    return $false
}

function Test-EvidenceAnchors([string]$MarkdownPath, [string]$Text, [string]$Label) {
    $pattern = '(?m)^- ' + [regex]::Escape($Label) + '：\s*$((?:.|\n)*?)(?=^- |\Z)'
    $match = [regex]::Match($Text, $pattern)
    if (!$match.Success) { return $false }
    $found = $false
    foreach ($line in ($match.Value -split "`n")) {
        foreach ($token in ([regex]::Matches($line, '`([^`]+)`'))) {
            $anchor = $token.Groups[1].Value
            if ($anchor -match '/|\.java$|\.ts$|\.sql$|\.yml$|\.json$|\.xml$') {
                $found = $true
                if (!(Test-CodeAnchor $MarkdownPath $anchor)) {
                    Add-Failure "broken code anchor: $MarkdownPath -> $anchor"
                    $script:brokenCodeAnchors++
                }
            }
        }
    }
    return $found
}

function Get-CommitDistance([string]$From) {
    if ([string]::IsNullOrWhiteSpace($From)) { return -1 }
    try {
        $distanceText = (& git rev-list --count "$From..HEAD" 2>$null).Trim()
        if ($distanceText -match '^\d+$') { return [int]$distanceText }
    } catch {
    }
    return -1
}

$diagramRefreshTargets = @(
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java",
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java",
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java",
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java",
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java",
    "Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java",
    "Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java",
    "Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java"
)

foreach ($file in $stableFiles) {
    $frontmatter = Read-Frontmatter $file.FullName
    $documentText = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
    $type = if ($frontmatter.ContainsKey("type")) { $frontmatter["type"] } else { "" }
    $status = if ($frontmatter.ContainsKey("status")) { $frontmatter["status"] } else { "" }
$normalizedPath = $file.FullName -replace '/', '\'
$isForcedEvidencePath =
    $normalizedPath -match '\\docs\\architecture\\' -or
    $normalizedPath -match '\\docs\\reference\\' -or
    $normalizedPath -match '\\docs\\rfcs\\' -or
    $normalizedPath -like '*\docs\decisions.md'
$requiresEvidence = $isForcedEvidencePath -and $type -in @("explanation", "reference", "runbook", "decision")
    if ($requiresEvidence -and $status -eq "active" -and $documentText -notmatch '(?m)^## 证据基线[ \t]*\r?$') {
        Add-Warning "missing evidence section: $($file.FullName)"
        $missingEvidenceSections++
    }
    if ($requiresEvidence -and $status -eq "active") {
        if (!(Test-EvidenceAnchors $file.FullName $documentText "主要代码入口")) {
            Add-Warning "missing code anchors: $($file.FullName)"
            $missingCodeAnchors++
        }
        if (!(Test-EvidenceAnchors $file.FullName $documentText "保护测试")) {
            Add-Warning "missing test anchors: $($file.FullName)"
            $missingTestAnchors++
        }
    }
    if ($documentText -cmatch '(?m)^-\s*(?:待补|未核|TODO)(?:\s|$)') {
        Add-Warning "placeholder final state: $($file.FullName)"
    }
    if ($headDistance -ge 0 -and $frontmatter.ContainsKey("verified_commit") -and
        -not [string]::IsNullOrWhiteSpace($frontmatter["verified_commit"])) {
        $verified = $frontmatter["verified_commit"].Trim()
        if ($verified.Length -ge 7 -and -not $currentHead.StartsWith($verified)) {
            $distance = Get-CommitDistance $verified
            if ($distance -gt 50) {
                Add-Warning "stale verified commit: $($file.FullName) -> $verified ($distance commits behind HEAD)"
                $staleVerifiedCommits++
            }
        }
    }
    if ($normalizedPath -match '\\docs\\rfcs\\0\d{3}-' -and $frontmatter.ContainsKey("status")) {
        $adrStatus = $frontmatter["status"]
        if ($adrStatus -notin @("proposed", "accepted", "superseded", "active")) {
            Add-Warning "invalid ADR status: $($file.FullName) -> $adrStatus"
        }
        foreach ($required in @("ADR 编号：", "决策状态：", "关联代码路径", "关联计划", "复审日期：")) {
            if (!$documentText.Contains($required)) {
                Add-Warning "missing ADR field '$required': $($file.FullName)"
            }
        }
    }
    if ($frontmatter.Count -eq 0) {
        Add-Warning "missing frontmatter: $($file.FullName)"
        $missingFrontmatter++
        continue
    }
    if ($frontmatter.Keys.Count -eq 1 -and $frontmatter.ContainsKey("")) {
        Add-Warning "frontmatter parse failed: $($file.FullName)"
        $missingFrontmatter++
        continue
    }
    if (!$frontmatter.ContainsKey("owner") -or [string]::IsNullOrWhiteSpace($frontmatter["owner"])) {
        Add-Warning "missing owner: $($file.FullName)"
        $missingOwner++
    }
    if ($frontmatter.ContainsKey("type") -and $allowedTypes -notcontains $frontmatter["type"]) {
        Add-Warning "invalid type: $($file.FullName) -> $($frontmatter['type'])"
    }
    if ($frontmatter.ContainsKey("status") -and $allowedStatuses -notcontains $frontmatter["status"]) {
        Add-Warning "invalid status: $($file.FullName) -> $($frontmatter['status'])"
    }
    if ($type -in @("explanation", "reference", "runbook", "decision") -and
        (!$frontmatter.ContainsKey("verified_commit") -or [string]::IsNullOrWhiteSpace($frontmatter["verified_commit"]))) {
        Add-Warning "missing verified_commit: $($file.FullName)"
        $missingVerifiedCommit++
    }
    if ($status -eq "active" -and $frontmatter.ContainsKey("last_reviewed")) {
        $reviewed = [datetime]::MinValue
        if ([datetime]::TryParse($frontmatter["last_reviewed"], [ref]$reviewed) -and ($today - $reviewed).Days -gt 30) {
            Add-Warning "stale active doc: $($file.FullName)"
            $staleActiveDocs++
        }
    }
    if ($frontmatter.ContainsKey("source_zread") -and -not [string]::IsNullOrWhiteSpace($frontmatter["source_zread"])) {
        $snapshot = Join-Path $root "docs\zread\$($frontmatter['source_zread'])"
        if (!(Test-Path -LiteralPath $snapshot)) {
            Add-Failure "source_zread snapshot missing: $($file.FullName) -> $($frontmatter['source_zread'])"
        }
    }
    foreach ($relationKey in @("supersedes", "superseded_by")) {
        if ($frontmatter.ContainsKey($relationKey) -and -not [string]::IsNullOrWhiteSpace($frontmatter[$relationKey])) {
            $relationTarget = Join-Path $root ("docs\" + $frontmatter[$relationKey])
            if (!(Test-Path -LiteralPath $relationTarget)) {
                Add-Warning "$relationKey target missing: $($file.FullName) -> $($frontmatter[$relationKey])"
                $brokenSupersedes++
            }
        }
    }
}

foreach ($diagramDir in @((Join-Path $root "docs\architecture"), (Join-Path $root "docs\architecture\runtime"))) {
    if (!(Test-Path -LiteralPath $diagramDir)) { continue }
    $jsonFiles = Get-ChildItem -LiteralPath $diagramDir -Filter *.json -File |
        Where-Object { $_.Name -notlike "*.visual-check.json" }
    foreach ($jsonFile in $jsonFiles) {
        $diagramSourcePairs++
        $sourceBase = $jsonFile.BaseName -replace '\.(sequence|lifecycle)$', ''
        $htmlFile = Join-Path $jsonFile.DirectoryName ($sourceBase + ".html")
        if (!(Test-Path -LiteralPath $htmlFile)) {
            Add-Warning "diagram html missing: $htmlFile"
        }
        try {
            $diagram = Get-Content -LiteralPath $jsonFile.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
            $revision = ""
            if ($diagram.meta -and $diagram.meta.repository) { $revision = $diagram.meta.repository.revision }
            if ([string]::IsNullOrWhiteSpace($revision)) {
                $runtimeDoc = Join-Path $root "docs\architecture\runtime\README.md"
                $runtimeRaw = if (Test-Path -LiteralPath $runtimeDoc) { Get-Content -LiteralPath $runtimeDoc -Raw -Encoding UTF8 } else { "" }
                if ($jsonFile.FullName -like "*\docs\architecture\runtime\*" -and
                    $runtimeRaw -match '(?m)^\*\*证据基线\*\*：`([0-9a-fA-F]+)`') {
                    $revision = $Matches[1]
                }
            }
            if ([string]::IsNullOrWhiteSpace($revision)) {
                Add-Warning "diagram revision missing: $($jsonFile.FullName)"
                continue
            }
            $distance = Get-CommitDistance $revision
            if ($distance -gt 100) {
                Add-Warning "stale diagram revision: $($jsonFile.FullName) -> $revision ($distance commits behind HEAD)"
                $staleDiagramRevisions++
            }
        } catch {
            Add-Warning "diagram json parse failed: $($jsonFile.FullName)"
            $missingDiagramSources++
        }
    }
}

if ($headDistance -ge 0) {
    foreach ($target in $diagramRefreshTargets) {
        $fullTarget = Join-Path $root $target
        if (!(Test-Path -LiteralPath $fullTarget)) { continue }
        $commits = (& git log -5 --format="%H" -- $target 2>$null)
        foreach ($commit in $commits) {
            $distance = Get-CommitDistance $commit.Trim()
            if ($distance -ge 0 -and $distance -le 30) {
                Add-Warning "diagram refresh reminder: core file changed $distance commits ago -> $target"
                break
            }
        }
    }
}

$wikiJson = Join-Path $root "docs\zread\2026-11-29-111909\wiki.json"
$wikiPages = 0
if (Test-Path -LiteralPath $wikiJson) {
    $wikiPages = (Get-Content -LiteralPath $wikiJson -Raw -Encoding UTF8 | ConvertFrom-Json).pages.Count
}

$ingestionMap = Join-Path $root "docs\zread-ingestion-map.md"
$ingestionRows = 0
$missingIngestionPages = 0
if (Test-Path -LiteralPath $ingestionMap) {
    $ingestionText = Get-Content -LiteralPath $ingestionMap -Raw -Encoding UTF8
    $ingestionRows = @($ingestionText -split "`n" | Where-Object { $_ -match '^\|\s*\d+\s*\|' }).Count
    if ($wikiPages -gt 0 -and $ingestionRows -ne $wikiPages) {
        Add-Warning "zread ingestion rows mismatch: $ingestionRows / $wikiPages"
    }
    if (Test-Path -LiteralPath $wikiJson) {
        $wikiData = Get-Content -LiteralPath $wikiJson -Raw -Encoding UTF8 | ConvertFrom-Json
        foreach ($page in $wikiData.pages) {
            if ($ingestionText -notlike "*$($page.file)*") {
                Add-Warning "zread ingestion page missing: $($page.file)"
                $missingIngestionPages++
            }
        }
    }
} else {
    Add-Warning "missing zread ingestion map"
}

Write-Host "== docs extended check =="
Write-Host "stable docs: $($stableFiles.Count)"
Write-Host "zread pages: $wikiPages"
Write-Host "zread ingestion rows: $ingestionRows"
Write-Host "zread ingestion missing pages: $missingIngestionPages"
Write-Host "missing frontmatter: $missingFrontmatter"
Write-Host "missing owner: $missingOwner"
Write-Host "missing verified_commit: $missingVerifiedCommit"
Write-Host "stale active docs: $staleActiveDocs"
Write-Host "broken supersedes: $brokenSupersedes"
Write-Host "missing evidence sections: $missingEvidenceSections"
Write-Host "missing code anchors: $missingCodeAnchors"
Write-Host "missing test anchors: $missingTestAnchors"
Write-Host "broken code anchors: $brokenCodeAnchors"
Write-Host "stale verified commits: $staleVerifiedCommits"
Write-Host "diagram source pairs: $diagramSourcePairs"
Write-Host "stale diagram revisions: $staleDiagramRevisions"
Write-Host "missing diagram sources: $missingDiagramSources"
Write-Host "failures: $($failures.Count)"
Write-Host "warnings: $($warnings.Count)"
foreach ($item in $failures) { Write-Host "FAIL $item" }
$warningSample = @($warnings | Select-Object -First 40)
foreach ($item in $warningSample) { Write-Host "WARN $item" }
if ($warnings.Count -gt $warningSample.Count) {
    $remaining = $warnings.Count - $warningSample.Count
    Write-Host "WARN ... $remaining more warnings omitted"
}

if ($failures.Count -gt 0) { exit 1 }
