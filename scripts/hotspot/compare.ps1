[CmdletBinding()]
param(
  [string]$GoldenDir = "",
  [string]$JavaBase = "http://127.0.0.1:8100",
  [string]$AiHotBase = "http://localhost:3001",
  [string]$AiHotDir = "D:\aihot\AIHOT-main",
  [string]$FakeOpenAiBase = "http://127.0.0.1:18080",
  [string]$ReportDir = "",
  [string]$AiHotSelectionReport = "",
  [string]$AiHotRelationsReport = "",
  [string]$JavaSelectionReport = "",
  [string]$JavaRelationsReport = "",
  [switch]$StartAiHot,
  [switch]$StopAiHot,
  [switch]$AutoDiscoverAiHotEval,
  [switch]$FixturesOnly,
  [switch]$SkipLive
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
if (-not $GoldenDir) {
  $GoldenDir = Join-Path $PSScriptRoot "..\..\Cute-agent-app\src\test\resources\hotspot\golden"
}
$GoldenDir = (Resolve-Path -LiteralPath $GoldenDir).Path
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $ReportDir) {
  $ReportDir = Join-Path $repoRoot ("target\hotspot-compare\" + (Get-Date -Format "yyyyMMdd-HHmmss"))
}
New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null

$script:Failures = New-Object System.Collections.Generic.List[string]
function Add-Failure([string]$section, [string]$message) {
  $script:Failures.Add("[$section] $message")
  Write-Host "  FAIL $message" -ForegroundColor Red
}
function Write-Section([string]$title) {
  Write-Host ""
  Write-Host "== $title ==" -ForegroundColor Cyan
}

function Read-JsonFile([string]$path) {
  if (-not (Test-Path -LiteralPath $path)) { throw "missing file: $path" }
  return (Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json)
}
function Read-Jsonl([string]$path) {
  if (-not (Test-Path -LiteralPath $path)) { throw "missing file: $path" }
  $rows = @()
  foreach ($line in Get-Content -LiteralPath $path -Encoding UTF8) {
    $trimmed = $line.Trim()
    if ($trimmed -and -not $trimmed.StartsWith("//")) {
      $rows += ($trimmed | ConvertFrom-Json)
    }
  }
  return $rows
}
function Round3([double]$value) {
  return [Math]::Round($value, 3)
}

function Invoke-Http {
  param(
    [string]$Url,
    [string]$Method = "GET",
    [object]$Body = $null,
    [hashtable]$Headers = @{},
    [int]$TimeoutSec = 15
  )
  $result = [ordered]@{ Url = $Url; Status = 0; Error = $null; Headers = @{}; Body = ""; ContentType = "" }
  try {
    $handler = New-Object System.Net.Http.HttpClientHandler
    $handler.AllowAutoRedirect = $false
    $handler.UseProxy = $false
    $client = New-Object System.Net.Http.HttpClient($handler)
    $client.Timeout = [TimeSpan]::FromSeconds($TimeoutSec)
    $request = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($Method)), $Url)
    foreach ($key in $Headers.Keys) {
      $null = $request.Headers.TryAddWithoutValidation([string]$key, [string]$Headers[$key])
    }
    if ($null -ne $Body) {
      $bodyText = if ($Body -is [string]) { $Body } else { ($Body | ConvertTo-Json -Depth 20 -Compress) }
      $request.Content = New-Object System.Net.Http.StringContent($bodyText, [System.Text.Encoding]::UTF8, "application/json")
    }
    $response = $client.SendAsync($request).GetAwaiter().GetResult()
    $result.Status = [int]$response.StatusCode
    $result.Body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    $h = @{}
    foreach ($header in $response.Headers) {
      $h[$header.Key.ToLowerInvariant()] = (@($header.Value) -join ", ")
    }
    foreach ($header in $response.Content.Headers) {
      $h[$header.Key.ToLowerInvariant()] = (@($header.Value) -join ", ")
    }
    $result.Headers = $h
    if ($h.ContainsKey("content-type")) { $result.ContentType = $h["content-type"] }
    $response.Dispose()
    $request.Dispose()
    $client.Dispose()
    $handler.Dispose()
  } catch {
    $result.Error = $_.Exception.Message
  }
  return $result
}
function Get-Header($response, [string]$name) {
  $key = $name.ToLowerInvariant()
  if ($response.Headers.ContainsKey($key)) { return $response.Headers[$key] }
  return $null
}
function Get-ContentFamily([string]$contentType) {
  $ct = if ($contentType) { $contentType.ToLowerInvariant() } else { "" }
  if ($ct -match "json") { return "json" }
  if ($ct -match "rss|xml") { return "xml" }
  if ($ct -match "markdown") { return "markdown" }
  if ($ct -match "text/plain") { return "text" }
  if ($ct -match "html") { return "html" }
  return $ct
}
function Get-JsonPathValue($obj, [string]$path) {
  $current = $obj
  foreach ($part in $path.Split(".")) {
    if ($null -eq $current) { return $null }
    $prop = $current.PSObject.Properties[$part]
    if ($null -eq $prop) { return $null }
    $current = $prop.Value
  }
  return $current
}
function Test-JsonPathValue($obj, [string]$path) {
  $current = $obj
  foreach ($part in $path.Split(".")) {
    if ($null -eq $current) { return $false }
    $prop = $current.PSObject.Properties[$part]
    if ($null -eq $prop -or $null -eq $prop.Value) { return $false }
    $current = $prop.Value
  }
  return ($null -ne $current)
}

function Wait-ForUrl([string]$url, [int]$seconds) {
  $deadline = (Get-Date).AddSeconds($seconds)
  while ((Get-Date) -lt $deadline) {
    $probe = Invoke-Http -Url $url -TimeoutSec 5
    if ($probe.Status -ge 200 -and $probe.Status -lt 500 -and -not $probe.Error) { return $true }
    Start-Sleep -Seconds 3
  }
  return $false
}

function Start-AiHotReference {
  if (-not (Test-Path -LiteralPath $AiHotDir)) {
    Add-Failure "docker" "AIHOT 目录不存在：$AiHotDir"
    return $false
  }
  if (-not (Test-Path -LiteralPath (Join-Path $AiHotDir ".env"))) {
    Add-Failure "docker" "缺少 $AiHotDir\.env；按 specs/033-aihot-java-port/quickstart.md 5.1 准备后再启动"
    return $false
  }
  Write-Section "启动 AIHOT Docker 参照站"
  $env:PORT = "3001"
  $env:SITE_URL = "http://localhost:3001"
  Push-Location $AiHotDir
  try {
    & docker compose up -d --build
    if ($LASTEXITCODE -ne 0) {
      Add-Failure "docker" "docker compose up 失败，退出码 $LASTEXITCODE"
      return $false
    }
  } finally {
    Pop-Location
  }
  if (-not (Wait-ForUrl "$AiHotBase/api/v1/items?limit=1" 240)) {
    Add-Failure "docker" "AIHOT 在 240 秒内未就绪：$AiHotBase/api/v1/items?limit=1"
    return $false
  }
  return $true
}

function Get-GoldenData {
  $manifest = Read-JsonFile (Join-Path $GoldenDir "manifest.json")
  $selection = Read-Jsonl (Join-Path $GoldenDir "selection.jsonl")
  $relations = Read-Jsonl (Join-Path $GoldenDir "relations.jsonl")
  $heat = Read-JsonFile (Join-Path $GoldenDir "heat-top20.json")
  $daily = Read-JsonFile (Join-Path $GoldenDir "daily-reports.json")
  $outlets = Read-JsonFile (Join-Path $GoldenDir "public-outlets.json")
  return [ordered]@{
    manifest = $manifest
    selection = $selection
    relations = $relations
    heat = $heat
    daily = $daily
    outlets = $outlets
  }
}

function Get-CaseDecisionsFromReport {
  param([string]$Path, [string]$Kind)
  $decisions = @{}
  if (-not $Path -or -not (Test-Path -LiteralPath $Path)) { return $null }
  $raw = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
  $trimmed = $raw.Trim()
  if (-not $trimmed.StartsWith("[") -and -not $trimmed.StartsWith("{")) { return $null }
  $json = $trimmed | ConvertFrom-Json
  $cases = $null
  if ($json.PSObject.Properties["models"]) {
    foreach ($modelProp in $json.models.PSObject.Properties) {
      if ($modelProp.Value.PSObject.Properties["cases"]) {
        $cases = $modelProp.Value.cases
        break
      }
    }
  } elseif ($json.PSObject.Properties["cases"]) {
    $cases = $json.cases
  } elseif ($json -is [array]) {
    $cases = $json
  }
  if ($null -eq $cases) { return $null }
  foreach ($case in $cases) {
    $id = $case.caseId
    if (-not $id) { continue }
    $decisionProp = $case.PSObject.Properties["decision"]
    if ($null -eq $decisionProp) { $decisionProp = $case.PSObject.Properties["relation"] }
    if ($null -eq $decisionProp) { $decisionProp = $case.PSObject.Properties["predicted"] }
    if ($null -eq $decisionProp) { continue }
    $value = $decisionProp.Value
    if ($null -ne $value -and "$value" -ne "") {
      $decisions[$id] = "$value".ToUpperInvariant()
    } else {
      $decisions[$id] = $null
    }
  }
  return $decisions
}

function Resolve-LatestReport([string]$explicit, [string]$pattern) {
  if ($explicit) { return $explicit }
  $matches = Get-ChildItem -Path $pattern -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($matches) { return $matches.FullName }
  return ""
}

function Get-SelectionMetrics($goldRows, $decisions) {
  $tp = 0; $fp = 0; $fn = 0; $tn = 0; $errors = 0; $decisive = 0
  $mistakes = @()
  foreach ($row in $goldRows) {
    $gold = $row.gold.decision
    if ($gold -eq "either") { continue }
    $decisive++
    $pred = $null
    if ($decisions -and $decisions.ContainsKey($row.caseId)) { $pred = $decisions[$row.caseId] }
    $predLower = if ($pred) { $pred.ToLowerInvariant() } else { $null }
    if ($predLower -ne "select" -and $predLower -ne "reject") {
      $errors++
      continue
    }
    if ($gold -eq "select" -and $predLower -eq "select") { $tp++ }
    elseif ($gold -eq "reject" -and $predLower -eq "select") { $fp++; $mistakes += @{ kind = "FP"; caseId = $row.caseId; title = $row.material.title } }
    elseif ($gold -eq "select" -and $predLower -eq "reject") { $fn++; $mistakes += @{ kind = "FN"; caseId = $row.caseId; title = $row.material.title } }
    else { $tn++ }
  }
  $answered = $tp + $fp + $fn + $tn
  $precision = if ($tp + $fp -gt 0) { $tp / ($tp + $fp) } else { 0 }
  $recall = if ($tp + $fn -gt 0) { $tp / ($tp + $fn) } else { 0 }
  $f1 = if ($precision + $recall -gt 0) { 2 * $precision * $recall / ($precision + $recall) } else { 0 }
  return [ordered]@{
    decisiveGold = $decisive
    answered = $answered
    errors = $errors
    coverage = Round3 ($answered / [Math]::Max(1, $decisive))
    accuracy = Round3 ($(if ($answered -gt 0) { ($tp + $tn) / $answered } else { 0 }))
    completeAccuracy = Round3 ($(if ($decisive -gt 0) { ($tp + $tn) / $decisive } else { 0 }))
    precision = Round3 $precision
    recall = Round3 $recall
    f1 = Round3 $f1
    tp = $tp; fp = $fp; fn = $fn; tn = $tn
    mistakes = $mistakes
  }
}

function Get-SelectionAgreement($goldRows, $left, $right) {
  $compared = 0; $matches = 0; $mismatches = @()
  foreach ($row in $goldRows) {
    if ($row.gold.decision -eq "either") { continue }
    $a = if ($left -and $left.ContainsKey($row.caseId)) { $left[$row.caseId] } else { $null }
    $b = if ($right -and $right.ContainsKey($row.caseId)) { $right[$row.caseId] } else { $null }
    if (-not $a -or -not $b) { continue }
    $compared++
    if ($a -eq $b) { $matches++ }
    else { $mismatches += @{ caseId = $row.caseId; title = $row.material.title; left = $a; right = $b } }
  }
  return [ordered]@{
    compared = $compared
    matches = $matches
    agreement = if ($compared -gt 0) { Round3 ($matches / $compared) } else { $null }
    mismatches = $mismatches
  }
}

function Get-RelationMetrics($goldRows, $decisions) {
  $classes = @("SAME_OCCURRENCE", "SAME_STORY", "UNRELATED", "ROUNDUP")
  $matrix = @{}
  foreach ($gold in $classes) {
    $row = @{}
    foreach ($pred in $classes) { $row[$pred] = 0 }
    $matrix[$gold] = $row
  }
  $evaluated = 0; $correct = 0; $errors = 0
  foreach ($row in $goldRows) {
    $gold = $row.gold.relation
    $pred = $null
    if ($decisions -and $decisions.ContainsKey($row.caseId)) { $pred = $decisions[$row.caseId] }
    if (-not $pred -or -not $matrix.ContainsKey($pred)) { $errors++; continue }
    $matrix[$gold][$pred]++
    $evaluated++
    if ($gold -eq $pred) { $correct++ }
  }
  $perClass = [ordered]@{}
  $macro = 0.0
  foreach ($class in $classes) {
    $support = 0
    foreach ($pred in $classes) { $support += $matrix[$class][$pred] }
    $tp = $matrix[$class][$class]
    $predicted = 0
    foreach ($gold in $classes) { $predicted += $matrix[$gold][$class] }
    $precision = if ($predicted -gt 0) { $tp / $predicted } else { 0 }
    $recall = if ($support -gt 0) { $tp / $support } else { 0 }
    $f1 = if ($precision + $recall -gt 0) { 2 * $precision * $recall / ($precision + $recall) } else { 0 }
    $macro += $f1
    $perClass[$class] = [ordered]@{
      support = $support
      precision = Round3 $precision
      recall = Round3 $recall
      f1 = Round3 $f1
    }
  }
  $total = $goldRows.Count
  return [ordered]@{
    sampleSize = $total
    evaluated = $evaluated
    errors = $errors
    coverage = Round3 ($evaluated / [Math]::Max(1, $total))
    accuracy = Round3 ($correct / [Math]::Max(1, $evaluated))
    completeAccuracy = Round3 ($correct / [Math]::Max(1, $total))
    macroF1 = Round3 ($macro / $classes.Count)
    perClass = $perClass
    confusionMatrix = $matrix
  }
}

function Get-ItemTitles($response) {
  if ($response.Status -ne 200 -or -not $response.Body) { return @() }
  try {
    $json = $response.Body | ConvertFrom-Json
    if ($null -eq $json.items) { return @() }
    return @($json.items | ForEach-Object { if ($_.title) { $_.title } else { $_.id } } | Where-Object { $_ })
  } catch { return @() }
}
function Get-HotTitles($response) {
  if ($response.Status -ne 200 -or -not $response.Body) { return @() }
  try {
    $json = $response.Body | ConvertFrom-Json
    if ($null -eq $json.items) { return @() }
    return @($json.items | Select-Object -First 20 | ForEach-Object { if ($_.title) { $_.title } else { $_.storyPublicId } } | Where-Object { $_ })
  } catch { return @() }
}
function Get-DailyShape($response) {
  if ($response.Status -ne 200 -or -not $response.Body) { return $null }
  try {
    $json = $response.Body | ConvertFrom-Json
    $report = $json.report
    if ($null -eq $report) { return $null }
    $lead = if ($report.lead) { $report.lead.title } else { $null }
    $sectionLabels = @()
    $entryTitles = @()
    if ($report.sections) {
      foreach ($section in $report.sections) {
        $sectionLabels += [string]$section.label
        if ($section.items) {
          foreach ($item in $section.items) { $entryTitles += [string]$item.title }
        }
      }
    }
    return [ordered]@{
      date = $report.date
      leadTitle = $lead
      sectionLabels = $sectionLabels
      entryCount = $entryTitles.Count
      entryTitles = $entryTitles
      highlightCount = if ($report.highlights) { @($report.highlights).Count } else { 0 }
    }
  } catch { return $null }
}
function Get-FirstId($response, [string]$field) {
  if ($response.Status -ne 200 -or -not $response.Body) { return $null }
  try {
    $json = $response.Body | ConvertFrom-Json
    if ($null -eq $json.items -or @($json.items).Count -eq 0) { return $null }
    $first = @($json.items)[0]
    if ($first.PSObject.Properties[$field]) { return [string]$first.$field }
    return $null
  } catch { return $null }
}

function Compare-Outlets($golden, $liveIds) {
  $fixtures = $golden.outlets.fixtures
  $results = @()
  $passed = 0; $failed = 0; $skipped = 0
  foreach ($fixture in $fixtures) {
    $aiHotPath = [string]$fixture.pathAIHOT
    $javaPath = [string]$fixture.pathJava
    if ($liveIds.aihotItemId -and $liveIds.javaItemId) {
      $aiHotPath = $aiHotPath.Replace("item-001", $liveIds.aihotItemId)
      $javaPath = $javaPath.Replace("item-001", $liveIds.javaItemId)
    }
    if ($liveIds.aihotStoryId -and $liveIds.javaStoryId) {
      $aiHotPath = $aiHotPath.Replace("story-001", $liveIds.aihotStoryId)
      $javaPath = $javaPath.Replace("story-001", $liveIds.javaStoryId)
    }
    $headers = @{ Accept = "application/json, text/event-stream, text/markdown, application/xml, text/plain" }
    $method = if ($fixture.method) { [string]$fixture.method } else { "GET" }
    $body = if ($fixture.requestBody) { $fixture.requestBody } else { $null }
    $aiHot = Invoke-Http -Url ($AiHotBase + $aiHotPath) -Method $method -Body $body -Headers $headers
    $java = Invoke-Http -Url ($JavaBase + $javaPath) -Method $method -Body $body -Headers $headers
    $checks = @()
    $statusOk = ($aiHot.Status -eq $java.Status)
    $dataDependent = ($aiHot.Status -eq 404 -and $java.Status -eq 404)
    if (-not $dataDependent -and $fixture.expect.status -and $aiHot.Status -ne $fixture.expect.status -and $java.Status -ne $fixture.expect.status) {
      $statusOk = $false
    }
    if ($dataDependent) { $statusOk = $true }
    $checks += [ordered]@{ check = "status"; ok = $statusOk; detail = "aihot=$($aiHot.Status) java=$($java.Status)" }
    $fixturePassed = $statusOk
    if (-not $dataDependent) {
      $familyA = Get-ContentFamily $aiHot.ContentType
      $familyJ = Get-ContentFamily $java.ContentType
      $familyOk = ($familyA -eq $familyJ -and $familyA -ne "")
      if ($fixture.expect.contentType) {
        $expectedFamily = Get-ContentFamily ([string]$fixture.expect.contentType)
        if ($familyA -ne $expectedFamily -or $familyJ -ne $expectedFamily) { $familyOk = $false }
      }
      $checks += [ordered]@{ check = "content-type"; ok = $familyOk; detail = "aihot=$($aiHot.ContentType) java=$($java.ContentType)" }
      $fixturePassed = $fixturePassed -and $familyOk

      if ($fixture.expect.cacheControl) {
        $ccA = Get-Header $aiHot "cache-control"
        $ccJ = Get-Header $java "cache-control"
        $cacheOk = ($null -ne $ccA -and $null -ne $ccJ)
        if ($fixture.expect.cacheControl -is [string]) {
          $cacheOk = $cacheOk -and ($ccA -match [regex]::Escape($fixture.expect.cacheControl)) -and ($ccJ -match [regex]::Escape($fixture.expect.cacheControl))
        } else {
          $noStoreA = $ccA -match "no-store"
          $noStoreJ = $ccJ -match "no-store"
          $cacheOk = $cacheOk -and ($noStoreA -eq $noStoreJ)
        }
        $checks += [ordered]@{ check = "cache-control"; ok = $cacheOk; detail = "aihot=$ccA java=$ccJ" }
        $fixturePassed = $fixturePassed -and $cacheOk
      }

      if ($fixture.expect.etag -and $method -eq "GET" -and $aiHot.Status -eq 200 -and $java.Status -eq 200) {
        $etagA = Get-Header $aiHot "etag"
        $etagJ = Get-Header $java "etag"
        $etagOk = ($null -ne $etagA -and $null -ne $etagJ)
        $checks += [ordered]@{ check = "etag"; ok = $etagOk; detail = "aihot=$etagA java=$etagJ" }
        $fixturePassed = $fixturePassed -and $etagOk
        if ($etagOk) {
          $condA = Invoke-Http -Url ($AiHotBase + $aiHotPath) -Headers @{ Accept = $headers.Accept; "If-None-Match" = $etagA }
          $condJ = Invoke-Http -Url ($JavaBase + $javaPath) -Headers @{ Accept = $headers.Accept; "If-None-Match" = $etagJ }
          $condOk = ($condA.Status -eq 304 -and $condJ.Status -eq 304)
          $checks += [ordered]@{ check = "if-none-match-304"; ok = $condOk; detail = "aihot=$($condA.Status) java=$($condJ.Status)" }
          $fixturePassed = $fixturePassed -and $condOk
        }
      }

      if ($fixture.expect.bodyKeys -and $aiHot.Status -eq 200 -and $java.Status -eq 200) {
        try {
          $jsonA = $aiHot.Body | ConvertFrom-Json
          $jsonJ = $java.Body | ConvertFrom-Json
          $keysOk = $true
          $missing = @()
          foreach ($keyPath in $fixture.expect.bodyKeys) {
            $keyA = [string]$keyPath
            $keyJ = [string]$keyPath
            if ($liveIds.aihotItemId -and $liveIds.javaItemId) {
              $keyA = $keyA.Replace("item-001", $liveIds.aihotItemId)
              $keyJ = $keyJ.Replace("item-001", $liveIds.javaItemId)
            }
            if ($liveIds.aihotStoryId -and $liveIds.javaStoryId) {
              $keyA = $keyA.Replace("story-001", $liveIds.aihotStoryId)
              $keyJ = $keyJ.Replace("story-001", $liveIds.javaStoryId)
            }
            $presentA = Test-JsonPathValue $jsonA $keyA
            $presentJ = Test-JsonPathValue $jsonJ $keyJ
            if (-not $presentA -or -not $presentJ) {
              $keysOk = $false
              $missing += "$keyPath(aihot=$presentA,java=$presentJ)"
            }
          }
          $checks += [ordered]@{ check = "body-keys"; ok = $keysOk; detail = if ($keysOk) { "all present" } else { "missing: $($missing -join ', ')" } }
          $fixturePassed = $fixturePassed -and $keysOk
        } catch {
          $checks += [ordered]@{ check = "body-keys"; ok = $false; detail = "response is not JSON" }
          $fixturePassed = $false
        }
      }

      if ($fixture.expect.bodyContains -and $aiHot.Status -eq 200 -and $java.Status -eq 200) {
        $markersOk = $true
        $missingMarkers = @()
        foreach ($marker in $fixture.expect.bodyContains) {
          if ($aiHot.Body -notmatch [regex]::Escape([string]$marker) -or $java.Body -notmatch [regex]::Escape([string]$marker)) {
            $markersOk = $false
            $missingMarkers += [string]$marker
          }
        }
        $checks += [ordered]@{ check = "body-markers"; ok = $markersOk; detail = if ($markersOk) { "all present" } else { "missing: $($missingMarkers -join ', ')" } }
        $fixturePassed = $fixturePassed -and $markersOk
      }

      if ($fixture.expect.dataContains -and $aiHot.Status -eq 200 -and $java.Status -eq 200) {
        $emptyOnBoth = ($aiHot.Body -notmatch "<item\b") -and ($java.Body -notmatch "<item\b")
        $dataMarkersOk = $true
        $missingDataMarkers = @()
        foreach ($marker in $fixture.expect.dataContains) {
          $hasA = $aiHot.Body -match [regex]::Escape([string]$marker)
          $hasJ = $java.Body -match [regex]::Escape([string]$marker)
          if (-not $hasA -or -not $hasJ) {
            $missingDataMarkers += [string]$marker
          }
        }
        if ($emptyOnBoth) {
          $dataMarkersOk = $true
          $checks += [ordered]@{ check = "data-markers"; ok = $true; detail = "skipped (both empty)" }
        } else {
          $dataMarkersOk = ($missingDataMarkers.Count -eq 0)
          $checks += [ordered]@{ check = "data-markers"; ok = $dataMarkersOk; detail = if ($dataMarkersOk) { "all present" } else { "missing: $($missingDataMarkers -join ', ')" } }
          $fixturePassed = $fixturePassed -and $dataMarkersOk
        }
      }
    } else {
      $checks += [ordered]@{ check = "content"; ok = $true; detail = "both 404 (no matching data)" }
      $skipped++
    }
    if ($fixturePassed) { $passed++ } else {
      $failed++
      Add-Failure "outlets" ("$($fixture.id) $($fixture.name): " + (($checks | Where-Object { -not $_.ok } | ForEach-Object { "$($_.check)($($_.detail))" }) -join "; "))
    }
    $results += [ordered]@{
      id = $fixture.id
      name = $fixture.name
      passed = $fixturePassed
      skipped = $dataDependent
      checks = $checks
    }
  }
  return [ordered]@{
    total = $fixtures.Count
    passed = $passed
    failed = $failed
    skipped = $skipped
    fixtures = $results
  }
}

function Get-FakeModelCallCount {
  $resp = Invoke-Http -Url ($FakeOpenAiBase + "/__control/requests") -TimeoutSec 5
  if ($resp.Status -ne 200 -or -not $resp.Body) { return $null }
  try {
    $logs = $resp.Body | ConvertFrom-Json
    if ($logs -is [array]) { return $logs.Count }
    if ($logs.PSObject.Properties["requests"]) { return @($logs.requests).Count }
    if ($logs.PSObject.Properties["count"]) { return [int]$logs.count }
    return @($logs).Count
  } catch { return $null }
}

function Normalize-Set($titles) {
  $seen = New-Object System.Collections.Generic.HashSet[string]
  foreach ($t in $titles) { if ($t) { [void]$seen.Add([string]$t) } }
  return $seen
}

$startedAiHot = $false
try {
  Write-Section "校验黄金样本"
  $golden = Get-GoldenData
  Write-Host "selection=$($golden.selection.Count) relations=$($golden.relations.Count) heat=$($golden.heat.entries.Count) daily=$($golden.daily.issues.Count) outlets=$($golden.outlets.fixtures.Count)"
  $sectionCounts = @{}
  foreach ($row in $golden.relations) { $sectionCounts[$row.gold.relation] = 1 + [int]$sectionCounts[$row.gold.relation] }
  foreach ($relation in @("SAME_OCCURRENCE", "SAME_STORY", "UNRELATED", "ROUNDUP")) {
    if ([int]$sectionCounts[$relation] -lt 20) { Add-Failure "fixtures" "关系样本 $relation 少于 20 对" }
  }
  if ($golden.selection.Count -lt 100 -or $golden.selection.Count -gt 200) { Add-Failure "fixtures" "精选样本规模不在 100-200" }
  if ($golden.relations.Count -lt 100 -or $golden.relations.Count -gt 200) { Add-Failure "fixtures" "关系样本规模不在 100-200" }
  if ($golden.heat.entries.Count -ne 20) { Add-Failure "fixtures" "热度样本不是 20 个事件" }

  $report = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    version = "hotspot-compare-v1"
    golden = [ordered]@{
      selection = $golden.selection.Count
      relations = $golden.relations.Count
      heat = $golden.heat.entries.Count
      daily = $golden.daily.issues.Count
      outlets = $golden.outlets.fixtures.Count
    }
    selection = $null
    relations = $null
    heat = $null
    daily = $null
    outlets = $null
    modelIsolation = $null
    failures = @()
    verdict = "pass"
  }

  if ($StartAiHot) {
    $startedAiHot = Start-AiHotReference
  }

  if (-not $FixturesOnly -and -not $SkipLive) {
    Write-Section "检查服务可用性"
    $aiHotProbe = Invoke-Http -Url "$AiHotBase/api/v1/items?limit=1" -TimeoutSec 5
    $javaProbe = Invoke-Http -Url "$JavaBase/api/feed/v1/items?limit=1" -TimeoutSec 5
    $aiHotUp = (-not $aiHotProbe.Error -and $aiHotProbe.Status -gt 0 -and $aiHotProbe.Status -lt 500)
    $javaUp = (-not $javaProbe.Error -and $javaProbe.Status -gt 0 -and $javaProbe.Status -lt 500)
    Write-Host "AIHOT=$AiHotBase up=$aiHotUp status=$($aiHotProbe.Status)"
    Write-Host "Java=$JavaBase up=$javaUp status=$($javaProbe.Status)"
    if (-not $aiHotUp) { Add-Failure "live" "AIHOT 未就绪：$AiHotBase" }
    if (-not $javaUp) { Add-Failure "live" "Java 未就绪：$JavaBase" }

    if ($aiHotUp -and $javaUp) {
      Write-Section "公开出口对拍"
      $aiHotSelected = Invoke-Http -Url "$AiHotBase/api/v1/items?mode=selected&limit=100"
      $javaSelected = Invoke-Http -Url "$JavaBase/api/feed/v1/items?mode=selected&limit=100"
      $aiHotHot = Invoke-Http -Url "$AiHotBase/api/v1/hot-topics"
      $javaHot = Invoke-Http -Url "$JavaBase/api/feed/v1/hot-topics"
      $liveIds = @{
        aihotItemId = Get-FirstId $aiHotSelected "id"
        javaItemId = Get-FirstId $javaSelected "id"
        aihotStoryId = Get-FirstId $aiHotHot "storyPublicId"
        javaStoryId = Get-FirstId $javaHot "storyPublicId"
      }
      $callsBefore = Get-FakeModelCallCount
      $outletResult = Compare-Outlets $golden $liveIds
      $callsAfter = Get-FakeModelCallCount
      $modelIsolation = [ordered]@{
        fakeServerReachable = ($null -ne $callsBefore)
        callsBefore = $callsBefore
        callsAfter = $callsAfter
        callsDuringPublicReads = if ($null -ne $callsBefore -and $null -ne $callsAfter) { $callsAfter - $callsBefore } else { $null }
        ok = if ($null -ne $callsBefore -and $null -ne $callsAfter) { ($callsAfter - $callsBefore) -eq 0 } else { $null }
      }
      if ($modelIsolation.ok -eq $false) {
        Add-Failure "model-isolation" "读者公开请求期间发生了 $($modelIsolation.callsDuringPublicReads) 次模型调用"
      }
      $report.outlets = $outletResult
      $report.modelIsolation = $modelIsolation

      Write-Section "实时精选集合对拍"
      $titlesA = Get-ItemTitles $aiHotSelected
      $titlesJ = Get-ItemTitles $javaSelected
      $setA = Normalize-Set $titlesA
      $setJ = Normalize-Set $titlesJ
      $intersection = 0
      foreach ($title in $setA) { if ($setJ.Contains($title)) { $intersection++ } }
      $union = $setA.Count + $setJ.Count - $intersection
      $liveSelection = [ordered]@{
        aihotCount = $setA.Count
        javaCount = $setJ.Count
        intersection = $intersection
        jaccard = if ($union -gt 0) { Round3 ($intersection / $union) } else { $null }
        status = if ($setA.Count -eq 0 -and $setJ.Count -eq 0) { "skipped_empty" } else { "measured" }
      }
      $report.selection = [ordered]@{ live = $liveSelection }
      Write-Host "live selected: aihot=$($setA.Count) java=$($setJ.Count) overlap=$intersection"

      Write-Section "实时热度 Top 20 对拍"
      $hotA = Get-HotTitles $aiHotHot
      $hotJ = Get-HotTitles $javaHot
      $topA = @($hotA | Select-Object -First 20)
      $topJ = @($hotJ | Select-Object -First 20)
      $overlap = 0
      foreach ($title in $topA) { if ($topJ -contains $title) { $overlap++ } }
      $heatResult = [ordered]@{
        aihotCount = $topA.Count
        javaCount = $topJ.Count
        top20Overlap = if ($topA.Count -gt 0) { Round3 ($overlap / [Math]::Max(1, $topA.Count)) } else { $null }
        status = if ($topA.Count -eq 0 -and $topJ.Count -eq 0) { "skipped_empty" } else { "measured" }
      }
      if ($topA.Count -gt 0 -and $topJ.Count -gt 0) {
        if ($heatResult.top20Overlap -lt 0.90) {
          Add-Failure "heat" "Top 20 重合率 $($heatResult.top20Overlap) < 0.90"
        }
      }
      $report.heat = $heatResult

      Write-Section "实时日报规则对拍"
      $dailyA = Get-DailyShape (Invoke-Http -Url "$AiHotBase/api/v1/dailies/latest")
      $dailyJ = Get-DailyShape (Invoke-Http -Url "$JavaBase/api/feed/v1/dailies/latest")
      if ($null -eq $dailyA -and $null -eq $dailyJ) {
        $report.daily = [ordered]@{ status = "skipped_empty" }
      } else {
        $leadMatch = ($dailyA -and $dailyJ -and $dailyA.leadTitle -eq $dailyJ.leadTitle)
        $sectionMatch = ($dailyA -and $dailyJ -and (($dailyA.sectionLabels -join "|") -eq ($dailyJ.sectionLabels -join "|")))
        $entriesMatch = ($dailyA -and $dailyJ -and $dailyA.entryCount -eq $dailyJ.entryCount)
        $report.daily = [ordered]@{
          status = "measured"
          leadMatch = $leadMatch
          sectionMatch = $sectionMatch
          entryCountMatch = $entriesMatch
          aihot = $dailyA
          java = $dailyJ
        }
        if (-not $leadMatch -or -not $sectionMatch -or -not $entriesMatch) {
          Add-Failure "daily" "日报头条/栏目/条目数不一致"
        }
      }
    }
  }

  Write-Section "黄金样本评测报告对比（精选 / 关系）"
  if ($AutoDiscoverAiHotEval -and $AiHotDir) {
    if (-not $AiHotSelectionReport) {
      $AiHotSelectionReport = Resolve-LatestReport "" (Join-Path $AiHotDir ".data\eval\selection-*.json")
    }
    if (-not $AiHotRelationsReport) {
      $AiHotRelationsReport = Resolve-LatestReport "" (Join-Path $AiHotDir ".data\eval\relations-*.json")
    }
  }
  $selA = Get-CaseDecisionsFromReport $AiHotSelectionReport "selection"
  $selJ = Get-CaseDecisionsFromReport $JavaSelectionReport "selection"
  $relA = Get-CaseDecisionsFromReport $AiHotRelationsReport "relation"
  $relJ = Get-CaseDecisionsFromReport $JavaRelationsReport "relation"
  if ($null -eq $selA -and $null -eq $selJ) {
    if ($null -eq $report.selection) { $report.selection = [ordered]@{} }
    $report.selection.evaluation = [ordered]@{ status = "skipped_no_reports" }
    Write-Host "  精选评测报告未提供，跳过黄金样本精度对比"
  } else {
    $metricsA = if ($selA) { Get-SelectionMetrics $golden.selection $selA } else { $null }
    $metricsJ = if ($selJ) { Get-SelectionMetrics $golden.selection $selJ } else { $null }
    $agreement = if ($selA -and $selJ) { Get-SelectionAgreement $golden.selection $selA $selJ } else { $null }
    if ($null -eq $report.selection) { $report.selection = [ordered]@{} }
    $report.selection.evaluation = [ordered]@{
      status = if ($agreement) { "measured" } else { "partial" }
      aihot = $metricsA
      java = $metricsJ
      agreement = $agreement
    }
    if ($agreement) {
      if ($agreement.agreement -lt 0.95) {
        Add-Failure "selection" "精选一致率 $($agreement.agreement) < 0.95"
      }
      if ($metricsA -and $metricsJ) {
        if ($metricsJ.precision -lt ($metricsA.precision - 0.02) -or $metricsJ.recall -lt ($metricsA.recall - 0.02)) {
          Add-Failure "selection" "Java 查准率/查全率相对参照系统下降超过 0.02"
        }
      }
      Write-Host "selection agreement=$($agreement.agreement) compared=$($agreement.compared)"
    }
  }
  if ($null -eq $relA -and $null -eq $relJ) {
    $report.relations = [ordered]@{ status = "skipped_no_reports" }
    Write-Host "  关系评测报告未提供，跳过关系 macro-F1 对比"
  } else {
    $relMetricsA = if ($relA) { Get-RelationMetrics $golden.relations $relA } else { $null }
    $relMetricsJ = if ($relJ) { Get-RelationMetrics $golden.relations $relJ } else { $null }
    $delta = if ($relMetricsA -and $relMetricsJ) { Round3 ($relMetricsA.macroF1 - $relMetricsJ.macroF1) } else { $null }
    $report.relations = [ordered]@{
      status = if ($relMetricsA -and $relMetricsJ) { "measured" } else { "partial" }
      aihot = $relMetricsA
      java = $relMetricsJ
      macroF1Delta = $delta
    }
    if ($relMetricsA -and $relMetricsJ) {
      if ([Math]::Abs($delta) -gt 0.03) {
        Add-Failure "relations" "关系 macro-F1 差距 $delta 超过 0.03"
      }
      if ($relMetricsJ.perClass.SAME_OCCURRENCE.precision -lt $relMetricsA.perClass.SAME_OCCURRENCE.precision) {
        Add-Failure "relations" "Java 同事件查准率低于参照系统"
      }
      Write-Host "relations macroF1: aihot=$($relMetricsA.macroF1) java=$($relMetricsJ.macroF1) delta=$delta"
    }
  }

  if ($script:Failures.Count -gt 0) {
    $report.verdict = "fail"
    $report.failures = @($script:Failures)
  }

  $jsonPath = Join-Path $ReportDir "compare-report.json"
  $mdPath = Join-Path $ReportDir "compare-report.md"
  $report | ConvertTo-Json -Depth 40 | Set-Content -LiteralPath $jsonPath -Encoding UTF8
  $md = New-Object System.Collections.Generic.List[string]
  $md.Add("# AIHOT 对拍报告")
  $md.Add("")
  $md.Add("- 生成时间：$($report.generatedAt)")
  $md.Add("- 结论：**$($report.verdict)**")
  $md.Add("- 黄金样本：精选 $($golden.selection.Count) / 关系 $($golden.relations.Count) / 热度 $($golden.heat.entries.Count) / 日报 $($golden.daily.issues.Count) / 公开出口 $($golden.outlets.fixtures.Count)")
  if ($report.outlets) {
    $md.Add("- 公开出口：通过 $($report.outlets.passed) / 失败 $($report.outlets.failed) / 空数据跳过 $($report.outlets.skipped)")
  }
  if ($script:Failures.Count -gt 0) {
    $md.Add("")
    $md.Add("## 失败项")
    foreach ($failure in $script:Failures) { $md.Add("- $failure") }
  }
  $md | Set-Content -LiteralPath $mdPath -Encoding UTF8
  Write-Section "结果"
  Write-Host "verdict=$($report.verdict) failures=$($script:Failures.Count)"
  Write-Host "report: $jsonPath"
  Write-Host "report: $mdPath"
  if ($script:Failures.Count -gt 0) { exit 1 }
  exit 0
} finally {
  if ($StopAiHot -and $startedAiHot) {
    Push-Location $AiHotDir
    try { & docker compose stop } finally { Pop-Location }
  }
}
