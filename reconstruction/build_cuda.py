"""Build the native gsplat kernels for the installed Windows GPU and PyTorch.

The compiler inputs are from NVIDIA's CUDA 12.8.1 redistributable manifest
and Microsoft's Visual Studio 17 release channel (VC 14.39). They are unpacked
under tools/ so other Python and CUDA installations keep their configuration.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
from urllib.parse import unquote
from urllib.request import urlopen
import zipfile

ROOT = Path(__file__).resolve().parent
TOOLS = ROOT / "tools"
CUDA = TOOLS / "cuda128"
MSVC = TOOLS / "vs17"
NATIVE = TOOLS / "native"


def install_compilers():
    sources = json.loads((ROOT / "native-sources.json").read_text(encoding="utf-8"))
    for package, record in sources.items():
        is_cuda = package.startswith("cuda_")
        root = CUDA if is_cuda else MSVC
        receipt = root / (package + ".sha256")
        if receipt.is_file() and receipt.read_text() == record["sha256"]:
            continue
        print(f"Downloading {package}", flush=True)
        root.mkdir(exist_ok=True, parents=True)
        with tempfile.TemporaryFile(dir=TOOLS) as temp:
            with urlopen(record["url"], timeout=120) as source:
                shutil.copyfileobj(source, temp)
            temp.seek(0)
            if hashlib.file_digest(temp, "sha256").hexdigest() != record["sha256"]:
                raise ValueError(f"{package}: SHA-256 mismatch")
            with zipfile.ZipFile(temp) as archive:
                for item in archive.infolist():
                    if item.is_dir():
                        continue
                    if not is_cuda and not item.filename.startswith("Contents/VC/Tools/MSVC/"):
                        continue
                    relative = unquote(item.filename.split("/", 1 if is_cuda else 5)[-1])
                    target = (root / relative).resolve()
                    if not target.is_relative_to(root.resolve()):
                        raise ValueError(f"Invalid archive path: {item.filename}")
                    target.parent.mkdir(exist_ok=True, parents=True)
                    with archive.open(item) as source, target.open("wb") as dest:
                        shutil.copyfileobj(source, dest)
        receipt.write_text(record["sha256"])


def configure_build_environment():
    # Use the installed Windows SDK, with an MSVC toolset supported by nvcc 12.8.
    from setuptools._distutils._msvccompiler import _get_vc_env
    env = _get_vc_env("x64")
    os.environ.update({name.upper(): value for name, value in env.items()})
    vc_directory = Path(env["vcinstalldir"]) / "Auxiliary/Build"
    local_vc = MSVC / "VC/Auxiliary/Build"
    local_vc.mkdir(parents=True, exist_ok=True)
    for path in vc_directory.glob("vcvars*.bat"):
        shutil.copyfile(path, local_vc / path.name)
    for key, prefix in [("INCLUDE", MSVC / "include"), ("LIB", MSVC / "lib/x64"),
                        ("PATH", MSVC / "bin/Hostx64/x64"), ("PATH", CUDA / "bin"),
                        ("PATH", Path(sys.executable).parent)]:
        os.environ[key] = str(prefix) + os.pathsep + os.environ[key]
    os.environ.update(CUDA_HOME=str(CUDA), CUDA_PATH=str(CUDA), DISTUTILS_USE_SDK="1",
                      NVCC_PREPEND_FLAGS="-DWIN32_LEAN_AND_MEAN -D_ENABLE_EXTENDED_ALIGNED_STORAGE "
                                         "-diag-suppress=20012 --use-local-env")
    os.environ.setdefault("MAX_JOBS", "5")


def build(force):
    import torch
    if not torch.cuda.is_available() or torch.version.cuda != "12.8":
        raise RuntimeError("The training interpreter needs a CUDA 12.8 PyTorch build and an NVIDIA GPU.")
    capability = ".".join(map(str, torch.cuda.get_device_capability()))
    print(f"PyTorch {torch.__version__}, {torch.cuda.get_device_name()}, CUDA architecture {capability}")
    native = NATIVE / "gsplat_cuda.pyd"
    if native.is_file() and not force:
        sys.path.insert(0, str(NATIVE))
        import gsplat_cuda
        print("Existing extension loaded:", gsplat_cuda.__file__)
        return
    install_compilers()
    configure_build_environment()
    os.environ["TORCH_CUDA_ARCH_LIST"] = capability
    from torch.utils.cpp_extension import load
    package = Path(importlib.util.find_spec("gsplat").origin).parent / "cuda"
    src = package / "csrc"
    files = [*sorted(src.glob("*.cu")), *sorted(src.glob("*.cpp")), package / "ext.cpp"]
    build_dir = TOOLS / "build"
    build_dir.mkdir(exist_ok=True)
    extension = load(
        name="gsplat_cuda", sources=list(map(str, files)), build_directory=str(build_dir),
        extra_cflags=["/O2", "/bigobj", "/DWIN32_LEAN_AND_MEAN"],
        extra_cuda_cflags=["-O3", "-use_fast_math"],
        extra_include_paths=[str(package / "include"), str(src / "third_party/glm")],
        verbose=True,
    )
    NATIVE.mkdir(exist_ok=True)
    shutil.copyfile(extension.__file__, native)
    print("Compiled", native)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--force", action="store_true", help="Rebuild after changing GPU or Python")
    build(parser.parse_args().force)
