param([switch]$KeepArchives)

$ErrorActionPreference = 'Stop'
$toolsRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'tools'))
New-Item -ItemType Directory -Force -Path $toolsRoot | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Digests published with the official GitHub release assets, checked 2026-12-12.
$packages = @(
    @{
        Name = 'colmap'; Version = '4.2.1'; Archive = 'colmap-4.2.1-cuda.zip'
        Url = 'https://github.com/colmap/colmap/releases/download/4.2.1/colmap-x64-windows-cuda.zip'
        Sha256 = 'e9c5cbd84c2ea986d2e970a2473fc2d2e6b34a2cdcf5d3df2765c319a63af881'
        Executable = 'bin/colmap.exe'
    }
)

$manifest = @()
foreach ($package in $packages) {
    $archivePath = [IO.Path]::GetFullPath((Join-Path $toolsRoot $package.Archive))
    $destination = [IO.Path]::GetFullPath((Join-Path $toolsRoot $package.Name))
    $exePath = Join-Path $destination $package.Executable
    $receiptPath = Join-Path $destination 'install-receipt.json'
    $verifiedExisting = $false
    if ((Test-Path -LiteralPath $exePath) -and (Test-Path -LiteralPath $receiptPath)) {
        $receipt = Get-Content -LiteralPath $receiptPath -Raw | ConvertFrom-Json
        $verifiedExisting = ($receipt.archiveSha256 -eq $package.Sha256) -and
            ($receipt.executableSha256 -eq (Get-FileHash -LiteralPath $exePath -Algorithm SHA256).Hash)
    }
    if (-not $verifiedExisting) {
        if (-not (Test-Path -LiteralPath $archivePath)) {
            Write-Host "Downloading $($package.Name) $($package.Version)..."
            & curl.exe -L --fail --retry 2 --output $archivePath $package.Url
            if ($LASTEXITCODE -ne 0) { throw "Download failed: $($package.Name)" }
        }
        if ((Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash -ne $package.Sha256) {
            throw "SHA256 mismatch for $archivePath. Remove that archive and retry."
        }
        $destinationPrefix = $destination + [IO.Path]::DirectorySeparatorChar
        if (-not $destinationPrefix.StartsWith($toolsRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Tool destination escaped reconstruction/tools.'
        }
        $zip = [IO.Compression.ZipFile]::OpenRead($archivePath)
        try {
            foreach ($entry in $zip.Entries) {
                $entryPath = [IO.Path]::GetFullPath((Join-Path $destination $entry.FullName))
                if (-not $entryPath.StartsWith($destinationPrefix, [StringComparison]::OrdinalIgnoreCase)) {
                    throw "Unsafe archive entry: $($entry.FullName)"
                }
            }
            $uncompressedBytes = ($zip.Entries | Measure-Object -Property Length -Sum).Sum
            Write-Host "Extracting $($package.Name) ($([Math]::Round($uncompressedBytes / 1MB)) MiB)..."
        } finally { $zip.Dispose() }
        Expand-Archive -LiteralPath $archivePath -DestinationPath $destination -Force
        if (-not (Test-Path -LiteralPath $exePath)) { throw "Missing executable: $exePath" }
    }

    $helpFile = Join-Path $toolsRoot "$($package.Name)-help.txt"
    & $exePath --help 2>&1 | Set-Content -LiteralPath $helpFile -Encoding utf8
    if ($LASTEXITCODE -ne 0) { throw "Executable help check failed: $exePath" }
    $receipt = [ordered]@{
        name = $package.Name; version = $package.Version; sourceUrl = $package.Url
        archiveSha256 = $package.Sha256
        executable = $package.Executable
        executableSha256 = (Get-FileHash -LiteralPath $exePath -Algorithm SHA256).Hash.ToLowerInvariant()
        verifiedAt = [DateTime]::UtcNow.ToString('o')
    }
    $receipt | ConvertTo-Json | Set-Content -LiteralPath $receiptPath -Encoding utf8
    $manifest += $receipt
    if (-not $KeepArchives -and (Test-Path -LiteralPath $archivePath)) {
        # Delete only this verified downloaded archive; never delete a tool directory.
        if ([IO.Path]::GetDirectoryName($archivePath) -ne $toolsRoot) { throw 'Archive path escaped tools.' }
        Remove-Item -LiteralPath $archivePath
    }
    Write-Host "$($package.Name) ready: $exePath"
}
$manifest | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $toolsRoot 'installed.json') -Encoding utf8
foreach ($command in @('feature_extractor', 'sequential_matcher', 'mapper', 'image_undistorter', 'model_converter', 'model_analyzer')) {
    & (Join-Path $toolsRoot 'colmap/bin/colmap.exe') $command --help 2>&1 |
        Set-Content -LiteralPath (Join-Path $toolsRoot "colmap-$command-help.txt") -Encoding utf8
    if ($LASTEXITCODE -ne 0) { throw "COLMAP $command help check failed." }
}
Write-Host 'COLMAP installed and command-line help verified.'
