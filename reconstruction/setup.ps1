param([string]$TorchPython)
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
if (-not (Test-Path '.venv/Scripts/python.exe')) { python -m venv .venv }
& '.venv/Scripts/python.exe' -m pip install -r requirements.txt
if ($LASTEXITCODE -ne 0) { throw 'Python dependency installation failed.' }
& './install-tools.ps1'
foreach ($tool in @('ffmpeg', 'ffprobe')) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "$tool missing. Install FFmpeg, for example: winget install Gyan.FFmpeg"
    }
}
if (-not $env:RECONSTRUCTION_GSPLAT_PYTHON) {
    $gpu = Join-Path $PSScriptRoot 'tools/gs-env/Scripts/python.exe'
    if (-not (Test-Path -LiteralPath $gpu)) {
        if ($TorchPython) {
            & $TorchPython -m venv --system-site-packages tools/gs-env
        } elseif (Get-Command uv -ErrorAction SilentlyContinue) {
            uv venv --python 3.11 --seed tools/gs-env
        } else {
            py -3.11 -m venv tools/gs-env
        }
        if ($LASTEXITCODE -ne 0) { throw 'Install Python 3.11 or uv before creating the GPU environment.' }
    }
    & $gpu -m pip install 'torch==2.11.0+cu128' --index-url https://download.pytorch.org/whl/cu128
    if ($LASTEXITCODE -ne 0) { throw 'CUDA PyTorch installation failed.' }
    & $gpu -m pip install -r requirements-gpu.txt
    if ($LASTEXITCODE -ne 0) { throw 'GPU dependency installation failed.' }
    & $gpu build_cuda.py
    if ($LASTEXITCODE -ne 0) { throw 'gsplat compilation failed. Check Visual Studio C++ Build Tools and Windows SDK.' }
}
Write-Output 'Ready. Start with: ./reconstruction/start.ps1'
} finally {
    Pop-Location
}
