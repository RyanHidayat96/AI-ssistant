[CmdletBinding()]
param(
    [string]$RepositoryRoot,
    [switch]$Update
)

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = Split-Path -Parent $PSScriptRoot
}

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repo = (Resolve-Path -LiteralPath $RepositoryRoot).Path
$brain = Join-Path $repo 'codex-brain'
$manifestPath = Join-Path $repo 'docs/codex-brain-inventory.json'
$markdownPath = Join-Path $repo 'docs/codex-brain-inventory.md'
if (-not (Test-Path -LiteralPath $brain -PathType Container)) { throw "Missing codex-brain: $brain" }
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Missing manifest: $manifestPath" }

function Set-Property([object]$Object, [string]$Name, [object]$Value) {
    if ($Object.PSObject.Properties.Name -contains $Name) { $Object.$Name = $Value }
    else { $Object | Add-Member -NotePropertyName $Name -NotePropertyValue $Value }
}

function Relative-Path([string]$Root, [string]$Path) {
    return $Path.Substring($Root.Length).TrimStart([char[]]@('\', '/')).Replace('\', '/')
}

function Sha256-Text([string]$Text) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
        return ([System.BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
    } finally { $sha.Dispose() }
}

function Directory-Sha256([string]$Path) {
    $root = (Resolve-Path -LiteralPath $Path).Path.TrimEnd([char[]]@('\', '/'))
    $records = New-Object 'System.Collections.Generic.List[string]'
    foreach ($item in Get-ChildItem -LiteralPath $root -Force -Recurse) {
        $relative = Relative-Path $root $item.FullName
        if ($item.PSIsContainer) {
            $records.Add("D`t$relative")
        } else {
            $fileHash = (Get-FileHash -LiteralPath $item.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            $records.Add("F`t$relative`t$fileHash")
        }
    }
    [string[]]$ordered = $records.ToArray()
    [Array]::Sort($ordered, [System.StringComparer]::Ordinal)
    return Sha256-Text (([string]::Join("`n", $ordered)) + "`n")
}

function Component-Hash([System.IO.FileSystemInfo]$Entry) {
    if ($Entry.PSIsContainer) { return Directory-Sha256 $Entry.FullName }
    return (Get-FileHash -LiteralPath $Entry.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
}

$manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
if (-not ($manifest.PSObject.Properties.Name -contains 'inventory')) { throw 'Manifest has no inventory array' }
$required = @('source_path','name','type','size_bytes','size_mb','file_count','sha256','provenance','behavior_claim','disposition','destination_module','owner_module','acceptance_test','shipping_decision','reviewer_status')
$entries = @($manifest.inventory)
$actual = @(Get-ChildItem -LiteralPath $brain -Force | Sort-Object Name)
$recordedNames = @($entries | ForEach-Object { $_.name } | Sort-Object -Unique)
$actualNames = @($actual | ForEach-Object { $_.Name } | Sort-Object -Unique)
$missing = @($actualNames | Where-Object { $_ -notin $recordedNames })
$phantom = @($recordedNames | Where-Object { $_ -notin $actualNames })
if ($missing.Count -gt 0) { throw "Inventory missing root entries: $($missing -join ', ')" }
if ($phantom.Count -gt 0) { throw "Inventory has phantom entries: $($phantom -join ', ')" }

$failed = New-Object 'System.Collections.Generic.List[string]'
foreach ($entry in $entries) {
    foreach ($field in $required) {
        if (-not ($entry.PSObject.Properties.Name -contains $field) -or [string]::IsNullOrWhiteSpace([string]$entry.$field)) {
            $failed.Add("$($entry.name): missing $field")
        }
    }
    $path = Join-Path $repo $entry.source_path
    if (-not (Test-Path -LiteralPath $path)) { $failed.Add("$($entry.name): missing source path"); continue }
    $item = Get-Item -LiteralPath $path -Force
    $hash = Component-Hash $item
    if ($Update) {
        $entry.sha256 = $hash
        $entry.size_bytes = if ($item.PSIsContainer) { (Get-ChildItem -LiteralPath $item.FullName -Force -File -Recurse | Measure-Object Length -Sum).Sum } else { $item.Length }
        $entry.size_mb = [math]::Round(([double]$entry.size_bytes / 1MB), 2)
        $entry.file_count = if ($item.PSIsContainer) { @(Get-ChildItem -LiteralPath $item.FullName -Force -File -Recurse).Count } else { 1 }
    } elseif ($hash -ne ([string]$entry.sha256).ToLowerInvariant()) {
        $failed.Add("$($entry.name): SHA-256 mismatch")
    }
}
if ($failed.Count -gt 0) { throw ($failed -join "`n") }

if ($Update) {
    Set-Property $manifest 'schema_version' '1.1.0'
    Set-Property $manifest 'source_root' 'codex-brain'
    Set-Property $manifest 'hash_algorithm' 'SHA-256'
    Set-Property $manifest 'directory_hash_algorithm' 'SHA-256 of UTF-8 records sorted with StringComparer.Ordinal: D<TAB>relative-path for directories and F<TAB>relative-path<TAB>file-SHA-256 for files; LF terminated.'
    Set-Property $manifest 'source_snapshot' 'Local codex-brain copy; distribution version is intentionally not inferred from executable filenames.'
    Set-Property $manifest 'generated_utc' ([DateTime]::UtcNow.ToString('o'))
    $manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $manifestPath -Encoding utf8

    $out = New-Object 'System.Collections.Generic.List[string]'
    $out.Add('# Codex-brain Inventory')
    $out.Add('')
    $out.Add('Generated by `scripts/update-codex-brain-inventory.ps1 -Update`. Do not edit hashes manually.')
    $out.Add('')
    $out.Add('## Verification contract')
    $out.Add('')
    $out.Add('- Source root: `codex-brain`')
    $out.Add('- Hash: SHA-256')
    $out.Add('- Directory digest: UTF-8 LF records sorted with `StringComparer.Ordinal`; `D<TAB>relative-path` for directories and `F<TAB>relative-path<TAB>file-SHA-256` for files.')
    $out.Add('- Verification: `powershell -ExecutionPolicy Bypass -File scripts/update-codex-brain-inventory.ps1`')
    $out.Add('- Snapshot provenance: local repository copy; executable filenames do not establish product version.')
    $out.Add('')
    $out.Add('## Component disposition matrix')
    $out.Add('')
    $out.Add('| Component | Type | Size MB | Files | SHA-256 | Disposition | Shipping |')
    $out.Add('|---|---:|---:|---:|---|---|---|')
    foreach ($entry in $entries | Sort-Object name) {
        $out.Add("| ``$($entry.name)`` | $($entry.type) | $($entry.size_mb) | $($entry.file_count) | ``$($entry.sha256)`` | $($entry.disposition) | $($entry.shipping_decision) |")
    }
    $out.Add('')
    $out.Add('## Detailed records')
    foreach ($entry in $entries | Sort-Object name) {
        $out.Add('')
        $out.Add("### ``$($entry.name)``")
        $out.Add('')
        $out.Add("- Source path: ``$($entry.source_path)``")
        $out.Add("- Provenance: $($entry.provenance)")
        $out.Add("- Behavior claim: $($entry.behavior_claim)")
        $out.Add("- Android disposition: $($entry.disposition)")
        $out.Add("- Owner module: $($entry.owner_module)")
        $out.Add("- Destination: ``$($entry.destination_module)``")
        $out.Add("- Acceptance test: $($entry.acceptance_test)")
        $out.Add("- Reviewer status: $($entry.reviewer_status)")
    }
    $out.Add('')
    $out.Add('Behavior-level source evidence and implementation status are maintained separately in `docs/codex-brain-behavior-map.md`.')
    [string]::Join("`n", $out) | Set-Content -LiteralPath $markdownPath -Encoding utf8
}

"Inventory verified: $($entries.Count) root components."


