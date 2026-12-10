#Requires -Version 7.0
[CmdletBinding()]
param(
    [string]$GameRoot = 'D:\steam\steamapps\common\Rusted Warfare',
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._+-]*$')]
    [string]$Version,
    [switch]$EnableClient
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

Add-Type -AssemblyName System.IO.Compression.FileSystem

function Get-ResolvedPath([string]$Path) {
    return [System.IO.Path]::GetFullPath((Resolve-Path -LiteralPath $Path -ErrorAction Stop).ProviderPath)
}

function Assert-ContainedPath([string]$Path, [string]$Root, [string]$Description) {
    $fullPath = [System.IO.Path]::GetFullPath($Path)
    $fullRoot = [System.IO.Path]::GetFullPath($Root).TrimEnd([char[]]@('\', '/'))
    if ($fullRoot.Length -eq 2 -and $fullRoot[1] -eq ':') { $fullRoot += '\' }
    $prefix = if ($fullRoot.EndsWith('\') -or $fullRoot.EndsWith('/')) { $fullRoot } else { $fullRoot + '\' }
    if (-not $fullPath.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$Description resolves outside its allowed directory: $fullPath"
    }
}

function Assert-DirectChildPath([string]$Path, [string]$Parent, [string]$Description) {
    $fullPath = [System.IO.Path]::GetFullPath($Path)
    $fullParent = [System.IO.Path]::GetFullPath($Parent).TrimEnd([char[]]@('\', '/'))
    $actualParent = [System.IO.Path]::GetDirectoryName($fullPath).TrimEnd([char[]]@('\', '/'))
    if (-not $actualParent.Equals($fullParent, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$Description is not a direct child of the intended directory: $fullPath"
    }
}

function Assert-NotReparsePoint([string]$Path, [string]$Description) {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "$Description must not be a symbolic link or reparse point: $Path"
    }
}

function Read-ExtensionMetadata([string]$ArchivePath, [switch]$RequireVersion) {
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ArchivePath)
    try {
        $entries = @($zip.Entries | Where-Object { $_.FullName -ceq 'META-INF/extension.properties' })
        if ($entries.Count -eq 0) { return $null }
        if ($entries.Count -ne 1) { throw "Expected one META-INF/extension.properties in $ArchivePath" }

        $stream = $entries[0].Open()
        try {
            $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8, $true)
            try { $contents = $reader.ReadToEnd() }
            finally { $reader.Dispose() }
        }
        finally { $stream.Dispose() }

        $properties = @{}
        foreach ($line in ($contents -split "`r?`n")) {
            if ($line -match '^\s*[#!]' -or $line -match '^\s*$') { continue }
            $match = [System.Text.RegularExpressions.Regex]::Match($line, '^\s*([^#!\s:=]+)\s*(?:=|:)\s*(.*?)\s*$')
            if ($match.Success) { $properties[$match.Groups[1].Value] = $match.Groups[2].Value }
        }

        $id = [string]$properties['id']
        $version = [string]$properties['version']
        if ([string]::IsNullOrWhiteSpace($id)) { throw "Missing extension id in $ArchivePath" }
        if ($RequireVersion -and [string]::IsNullOrWhiteSpace($version)) { throw "Missing extension version in $ArchivePath" }
        return [pscustomobject]@{
            Id = $id.Trim()
            Version = $version.Trim()
            DependsOn = [string]$properties['dependsOn']
        }
    }
    finally { $zip.Dispose() }
}

function Get-NewestBuiltArchive([string]$Directory, [string]$Filter, [string]$Description) {
    $files = @(Get-ChildItem -LiteralPath $Directory -File -Filter $Filter -ErrorAction Stop)
    if ($files.Count -eq 0) { throw "No built $Description archive found in $Directory" }
    $candidate = $files | Sort-Object -Property @{ Expression = 'LastWriteTimeUtc'; Descending = $true }, @{ Expression = 'Name'; Descending = $false } | Select-Object -First 1
    return (Get-ResolvedPath $candidate.FullName)
}

function Set-PropertyLine([System.Collections.Generic.List[string]]$Lines, [string]$Key, [string]$Value) {
    $pattern = '^\s*' + [System.Text.RegularExpressions.Regex]::Escape($Key) + '\s*(?:=|:).*$'
    $indices = [System.Collections.Generic.List[int]]::new()
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ([System.Text.RegularExpressions.Regex]::IsMatch($Lines[$i], $pattern)) { $indices.Add($i) }
    }
    if ($indices.Count -eq 0) {
        $Lines.Add("$Key=$Value")
        return
    }
    $keepIndex = $indices[$indices.Count - 1]
    $Lines[$keepIndex] = "$Key=$Value"
    for ($j = $indices.Count - 2; $j -ge 0; $j--) { $Lines.RemoveAt($indices[$j]) }
}

function Remove-PropertyLine([System.Collections.Generic.List[string]]$Lines, [string]$Key) {
    $pattern = '^\s*' + [System.Text.RegularExpressions.Regex]::Escape($Key) + '\s*(?:=|:).*$'
    for ($i = $Lines.Count - 1; $i -ge 0; $i--) {
        if ([System.Text.RegularExpressions.Regex]::IsMatch($Lines[$i], $pattern)) { $Lines.RemoveAt($i) }
    }
}

function Enable-ClientInDisabledProperty([System.Collections.Generic.List[string]]$Lines) {
    $indices = [System.Collections.Generic.List[int]]::new()
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ([System.Text.RegularExpressions.Regex]::IsMatch($Lines[$i], '^\s*disabled\s*(?:=|:).*$')) { $indices.Add($i) }
    }
    if ($indices.Count -eq 0) { return }

    $index = $indices[$indices.Count - 1]
    $match = [System.Text.RegularExpressions.Regex]::Match($Lines[$index], '^\s*disabled\s*(?:=|:)\s*(.*)$')
    if (-not $match.Success) { return }
    $parts = @($match.Groups[1].Value.Split(','))
    $kept = @($parts | Where-Object { $_.Trim() -cne 'io.github.rwpp' })
    if ($kept.Count -ne $parts.Count) { $Lines[$index] = 'disabled=' + [string]::Join(',', [string[]]$kept) }
}

# Legacy io.github.rwpp.api is now superseded by unified io.github.rwpp; keep it disabled so stale
# archives cannot collide with classes bundled in rwpp-extension-client.
$retiredExtensionIds = @('io.github.rwpp.api', 'io.github.aoiveil.api', 'io.github.aoiveil.client', 'io.github.aoiveil.server')

function Disable-RetiredExtensions([System.Collections.Generic.List[string]]$Lines) {
    $disabled = @($Lines | ForEach-Object {
        if ($_ -cmatch '^\s*disabled\s*(?:=|:)\s*(.*)$') { $Matches[1] }
    })
    $entries = @(if ($disabled.Count) { $disabled[-1].Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ } })
    Set-PropertyLine $Lines 'disabled' ([string]::Join(',', [string[]]@(($entries + $retiredExtensionIds) | Select-Object -Unique)))
}

function Write-JsonFile([string]$Path, [object]$Value) {
    $json = ConvertTo-Json -InputObject $Value -Depth 12
    [System.IO.File]::WriteAllText($Path, $json + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))
}

function Move-ToBackup([string]$SourcePath, [string]$DestinationPath, [string]$ParentPath, [string]$Description) {
    Assert-DirectChildPath $DestinationPath $ParentPath $Description
    if (Test-Path -LiteralPath $DestinationPath) { throw "$Description already exists: $DestinationPath" }
    [void](Move-Item -LiteralPath $SourcePath -Destination $DestinationPath -ErrorAction Stop)
}

$projectRoot = Get-ResolvedPath (Join-Path $PSScriptRoot '..')
$gameRootResolved = Get-ResolvedPath $GameRoot
Assert-NotReparsePoint $gameRootResolved 'Game root'

$extensionsDirectory = Get-ResolvedPath (Join-Path $gameRootResolved 'extensions')
$dataDirectory = Get-ResolvedPath (Join-Path $gameRootResolved 'data')
Assert-ContainedPath $extensionsDirectory $gameRootResolved 'Extensions directory'
Assert-ContainedPath $dataDirectory $gameRootResolved 'Data directory'
Assert-DirectChildPath $extensionsDirectory $gameRootResolved 'Extensions directory'
Assert-DirectChildPath $dataDirectory $gameRootResolved 'Data directory'
Assert-NotReparsePoint $extensionsDirectory 'Extensions directory'
Assert-NotReparsePoint $dataDirectory 'Data directory'

$clientBuildDirectory = Get-ResolvedPath (Join-Path $projectRoot 'extensions\rwpp-extension-client\build\extensions')
Assert-ContainedPath $clientBuildDirectory $projectRoot 'Client build directory'
Assert-NotReparsePoint $clientBuildDirectory 'Client build directory'

$versionPattern = if ($Version) { $Version } else { '*' }
$clientSourcePath = Get-NewestBuiltArchive $clientBuildDirectory "rwpp-extension-client-$versionPattern-jvm.jar" 'RWPP unified client'
Assert-ContainedPath $clientSourcePath $clientBuildDirectory 'Client archive'
Assert-NotReparsePoint $clientSourcePath 'Client archive'
Assert-DirectChildPath $clientSourcePath $clientBuildDirectory 'Client archive'

$clientMetadata = Read-ExtensionMetadata $clientSourcePath -RequireVersion
if ($null -eq $clientMetadata) { throw "Client archive is missing META-INF/extension.properties: $clientSourcePath" }
if ($clientMetadata.Id -cne 'io.github.rwpp') { throw "Client artifact has unexpected extension id '$($clientMetadata.Id)'" }
if ($Version -and $clientMetadata.Version -cne $Version) {
    throw "Client archive version mismatch. Expected $Version, found $($clientMetadata.Version)."
}
if ($clientMetadata.Version -notmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*$') {
    throw 'Client extension version contains characters unsafe for a canonical archive filename.'
}

$clientTargetName = "rwpp-extension-client-$($clientMetadata.Version)-jvm.jar"
$clientTargetPath = Join-Path $extensionsDirectory $clientTargetName
Assert-DirectChildPath $clientTargetPath $extensionsDirectory 'Client destination'

$clientHash = (Get-FileHash -LiteralPath $clientSourcePath -Algorithm SHA256).Hash.ToLowerInvariant()
$statePath = Join-Path $dataDirectory 'extension-state.properties'
Assert-DirectChildPath $statePath $dataDirectory 'Extension state file'
if ((Test-Path -LiteralPath $statePath) -and -not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
    throw "Extension state path is not a regular file: $statePath"
}
$stateExists = Test-Path -LiteralPath $statePath -PathType Leaf
if ($stateExists) { Assert-NotReparsePoint $statePath 'Extension state file' }
$stateEncoding = [System.Text.Encoding]::GetEncoding(28591)
$originalStateHash = if ($stateExists) { (Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }

$installedArchives = [System.Collections.Generic.List[object]]::new()
foreach ($file in (Get-ChildItem -LiteralPath $extensionsDirectory -File -Filter '*.jar' -ErrorAction Stop)) {
    Assert-DirectChildPath $file.FullName $extensionsDirectory 'Installed archive'
    Assert-NotReparsePoint $file.FullName 'Installed archive'
    $metadata = Read-ExtensionMetadata $file.FullName
    if ($null -ne $metadata -and $metadata.Id -cin (@('io.github.rwpp') + $retiredExtensionIds)) {
        $installedArchives.Add([pscustomobject]@{
            Id = $metadata.Id
            Version = $metadata.Version
            Name = $file.Name
            Path = [System.IO.Path]::GetFullPath($file.FullName)
            SHA256 = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        })
    }
}

if (Test-Path -LiteralPath $clientTargetPath) {
    if (-not (Test-Path -LiteralPath $clientTargetPath -PathType Leaf)) {
        throw "Canonical destination is not a regular file: $clientTargetPath"
    }
    $isTrackedArchive = @($installedArchives | Where-Object { $_.Path.Equals([System.IO.Path]::GetFullPath($clientTargetPath), [System.StringComparison]::OrdinalIgnoreCase) }).Count -gt 0
    if (-not $isTrackedArchive) { throw "Canonical destination is occupied by a file that is not a recognized RWPP archive: $clientTargetPath" }
}

$buildDirectory = Join-Path $projectRoot 'build'
if (-not (Test-Path -LiteralPath $buildDirectory -PathType Container)) { [void][System.IO.Directory]::CreateDirectory($buildDirectory) }
$buildDirectory = Get-ResolvedPath $buildDirectory
Assert-ContainedPath $buildDirectory $projectRoot 'Project build directory'
Assert-DirectChildPath $buildDirectory $projectRoot 'Project build directory'
Assert-NotReparsePoint $buildDirectory 'Project build directory'
$installManifestPath = Join-Path $buildDirectory 'client-extension-install.json'
Assert-DirectChildPath $installManifestPath $buildDirectory 'Install manifest'
if ((Test-Path -LiteralPath $installManifestPath) -and -not (Test-Path -LiteralPath $installManifestPath -PathType Leaf)) {
    throw "Install manifest path is not a regular file: $installManifestPath"
}
if (Test-Path -LiteralPath $installManifestPath -PathType Leaf) { Assert-NotReparsePoint $installManifestPath 'Existing install manifest' }

$runningGame = @(Get-Process -ErrorAction SilentlyContinue | Where-Object {
    $_.ProcessName -match 'Rusted Warfare|RWPP' -or
    ($_.ProcessName -match '^javaw?$' -and $_.MainWindowTitle -match 'Rusted Warfare|RWPP')
})
$nativeJavaGames = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {
    $_.Name -match '^javaw?\.exe$' -and $_.CommandLine -match 'com\.corrodinggames\.rts\.java\.Main'
})
if ($runningGame.Count -gt 0 -or $nativeJavaGames.Count -gt 0) {
    # Loaded JARs can be locked by the JVM. Keep those archives intact and select the new
    # content-addressed archive for the next process instead of terminating a user's game.
    $originalStateContent = if ($stateExists) { [IO.File]::ReadAllText($statePath, $stateEncoding) } else { $null }
    $liveCreated = [Collections.Generic.List[string]]::new()
    $liveStateCommitted = $false
    $liveStateHash = $null
    $pending = $null
    $livePendingState = $null
    try {
        $same = $installedArchives | Where-Object { $_.Id -ceq 'io.github.rwpp' -and $_.SHA256 -eq $clientHash } | Select-Object -First 1
        if ($same) { $destination = $same.Path }
        else {
            $name = "rwpp-extension-client-$($clientMetadata.Version)-$($clientHash.Substring(0,16))-jvm.jar"
            $destination = Join-Path $extensionsDirectory $name
            Assert-DirectChildPath $destination $extensionsDirectory 'Live-update archive'
            if (Test-Path -LiteralPath $destination) { throw "Live-update destination already exists: $destination" }
            $pending = $destination + '.pending'
            Assert-DirectChildPath $pending $extensionsDirectory 'Staged live-update archive'
            Copy-Item -LiteralPath $clientSourcePath -Destination $pending
            if ((Get-FileHash -LiteralPath $pending -Algorithm SHA256).Hash.ToLowerInvariant() -ne $clientHash) {
                throw 'Live-update archive checksum mismatch.'
            }
            [IO.File]::Move($pending, $destination)
            $pending = $null
            $liveCreated.Add($destination)
        }
        if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -ne $clientHash) {
            throw "Installed live-update checksum mismatch: $destination"
        }
        $liveLines = [Collections.Generic.List[string]]::new()
        if ($stateExists) {
            foreach ($line in [IO.File]::ReadAllLines($statePath, $stateEncoding)) { $liveLines.Add($line) }
            if ((Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $originalStateHash) {
                throw 'Extension state changed during live-update preparation.'
            }
        }
        Remove-PropertyLine $liveLines 'selected.io.github.rwpp.api'
        Set-PropertyLine $liveLines 'selected.io.github.rwpp' $clientHash
        if ($EnableClient) { Enable-ClientInDisabledProperty $liveLines }
        Disable-RetiredExtensions $liveLines
        $livePendingState = Join-Path $dataDirectory ('extension-state.' + [Guid]::NewGuid().ToString('N') + '.pending')
        Assert-DirectChildPath $livePendingState $dataDirectory 'Staged live-update state'
        [IO.File]::WriteAllLines($livePendingState, [string[]]$liveLines, $stateEncoding)
        $liveStateHash = (Get-FileHash -LiteralPath $livePendingState -Algorithm SHA256).Hash.ToLowerInvariant()
        [IO.File]::Move($livePendingState, $statePath, $true)
        $livePendingState = $null
        $liveStateCommitted = $true
        $liveManifest = [ordered]@{
            schemaVersion = 2
            installedAt = (Get-Date).ToString('o')
            gameRoot = $gameRootResolved
            enabledClient = [bool]$EnableClient
            stateFile = $statePath
            stateSha256 = $liveStateHash
            restartRequired = $true
            retainedLoadedArchives = @($installedArchives.ToArray())
            extensions = @([ordered]@{
                id = $clientMetadata.Id
                version = $clientMetadata.Version
                source = $clientSourcePath
                destination = $destination
                sha256 = $clientHash
            })
        }
        Write-JsonFile $installManifestPath $liveManifest
        [pscustomobject]@{
            Status = 'InstalledAlongsideRunningGame'
            RestartRequired = $true
            Client = $destination
            Client_SHA256 = $clientHash
            Manifest = $installManifestPath
        }
    } catch {
        if ($liveStateCommitted -and $stateExists -and $null -ne $originalStateContent -and (Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant() -eq $liveStateHash) {
            [IO.File]::WriteAllText($statePath, $originalStateContent, $stateEncoding)
        }
        foreach ($stale in @($pending, $livePendingState)) {
            if ($null -ne $stale -and (Test-Path -LiteralPath $stale -PathType Leaf)) {
                Remove-Item -LiteralPath $stale -Force -ErrorAction SilentlyContinue
            }
        }
        foreach ($created in $liveCreated) {
            if (Test-Path -LiteralPath $created -PathType Leaf) {
                Remove-Item -LiteralPath $created -Force -ErrorAction SilentlyContinue
            }
        }
        throw
    }
    return
}

$originalStateContent = if ($stateExists) { [System.IO.File]::ReadAllText($statePath, $stateEncoding) } else { $null }
$pendingClientPath = Join-Path $extensionsDirectory ($clientTargetName + '.' + [Guid]::NewGuid().ToString('N') + '.pending')
$pendingStatePath = Join-Path $dataDirectory ('extension-state.properties.' + [Guid]::NewGuid().ToString('N') + '.pending')
Assert-DirectChildPath $pendingClientPath $extensionsDirectory 'Staged archive'
Assert-DirectChildPath $pendingStatePath $dataDirectory 'Staged extension state'
if ((Test-Path -LiteralPath $pendingClientPath) -or (Test-Path -LiteralPath $pendingStatePath)) {
    throw 'A generated staging path is already occupied; refusing to overwrite it.'
}

$stateLines = [System.Collections.Generic.List[string]]::new()
if ($stateExists) {
    foreach ($line in [System.IO.File]::ReadAllLines($statePath, $stateEncoding)) { $stateLines.Add($line) }
}
Remove-PropertyLine $stateLines 'selected.io.github.rwpp.api'
Set-PropertyLine $stateLines 'selected.io.github.rwpp' $clientHash
if ($EnableClient) { Enable-ClientInDisabledProperty $stateLines }
Disable-RetiredExtensions $stateLines
$stateText = [string]::Join("`r`n", [string[]]$stateLines)
if ($stateLines.Count -gt 0) { $stateText += "`r`n" }
$updatedStateHash = $null

$stateReplaced = $false
$manifestPendingPath = $null

try {
    Copy-Item -LiteralPath $clientSourcePath -Destination $pendingClientPath -ErrorAction Stop
    if ((Get-FileHash -LiteralPath $pendingClientPath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $clientHash) { throw 'Staged client checksum mismatch.' }
    $stagedClientMetadata = Read-ExtensionMetadata $pendingClientPath -RequireVersion
    if ($stagedClientMetadata.Id -cne 'io.github.rwpp') { throw 'Staged extension identity validation failed.' }

    [System.IO.File]::WriteAllText($pendingStatePath, $stateText, $stateEncoding)
    $updatedStateHash = (Get-FileHash -LiteralPath $pendingStatePath -Algorithm SHA256).Hash.ToLowerInvariant()

    if ($stateExists) {
        $currentStateHash = (Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($currentStateHash -ne $originalStateHash) { throw 'Extension state changed during install preparation; aborting without overwriting it.' }
    }
    elseif (Test-Path -LiteralPath $statePath) {
        throw 'An extension state file appeared during install preparation; aborting without overwriting it.'
    }

    foreach ($archive in $installedArchives) {
        Assert-DirectChildPath $archive.Path $extensionsDirectory 'Existing archive'
        Remove-Item -LiteralPath $archive.Path -Force -ErrorAction Stop
    }

    Assert-DirectChildPath $clientTargetPath $extensionsDirectory 'Install destination'
    if (Test-Path -LiteralPath $clientTargetPath) { throw "Install destination unexpectedly became occupied: $clientTargetPath" }
    [System.IO.File]::Move($pendingClientPath, $clientTargetPath)

    if (Test-Path -LiteralPath $statePath -PathType Leaf) {
        if ((Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $originalStateHash) {
            throw 'Extension state changed before commit; refusing to overwrite the concurrent change.'
        }
        [System.IO.File]::Move($pendingStatePath, $statePath, $true)
    }
    else {
        [System.IO.File]::Move($pendingStatePath, $statePath)
    }
    $stateReplaced = $true

    if ((Get-FileHash -LiteralPath $clientTargetPath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $clientHash) { throw "Installed archive checksum mismatch: $clientTargetPath" }
    $verifiedMetadata = Read-ExtensionMetadata $clientTargetPath -RequireVersion
    if ($verifiedMetadata.Id -cne $clientMetadata.Id -or $verifiedMetadata.Version -cne $clientMetadata.Version) { throw "Installed archive identity mismatch: $clientTargetPath" }
    if ((Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $updatedStateHash) { throw 'Installed extension state checksum mismatch.' }

    $installManifest = [ordered]@{
        schemaVersion = 2
        installedAt = (Get-Date).ToString('o')
        gameRoot = $gameRootResolved
        enabledClient = [bool]$EnableClient
        stateFile = $statePath
        stateSha256 = $updatedStateHash
        extensions = @(
            [ordered]@{ id = $clientMetadata.Id; version = $clientMetadata.Version; source = $clientSourcePath; destination = $clientTargetPath; sha256 = $clientHash }
        )
    }
    $manifestPendingPath = Join-Path $buildDirectory ('client-extension-install.json.' + [Guid]::NewGuid().ToString('N') + '.pending')
    Assert-DirectChildPath $manifestPendingPath $buildDirectory 'Staged install manifest'
    Write-JsonFile $manifestPendingPath $installManifest
    if (Test-Path -LiteralPath $installManifestPath -PathType Leaf) {
        [System.IO.File]::Move($manifestPendingPath, $installManifestPath, $true)
    }
    else {
        [System.IO.File]::Move($manifestPendingPath, $installManifestPath)
    }

    [pscustomobject]@{
        Status = 'Installed'
        Client = $clientTargetPath
        Client_SHA256 = $clientHash
        RemovedLegacyCount = $installedArchives.Count
        EnabledClient = [bool]$EnableClient
        Manifest = $installManifestPath
    }
}
catch {
    if ($stateReplaced -and $stateExists -and $null -ne $originalStateContent -and (Test-Path -LiteralPath $statePath -PathType Leaf)) {
        $currentHash = (Get-FileHash -LiteralPath $statePath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($currentHash -eq $updatedStateHash) {
            [System.IO.File]::WriteAllText($statePath, $originalStateContent, $stateEncoding)
        }
    }
    foreach ($pendingPath in @($pendingClientPath, $pendingStatePath, $manifestPendingPath)) {
        if ($null -ne $pendingPath -and (Test-Path -LiteralPath $pendingPath -PathType Leaf)) {
            Remove-Item -LiteralPath $pendingPath -Force -ErrorAction SilentlyContinue
        }
    }
    throw
}
