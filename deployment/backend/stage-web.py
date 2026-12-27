"""Stage the public Flutter assets from a backend image for the Caddy sidecar."""
import gzip
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def stage(image):
    root = Path(__file__).resolve().parent / "caddy" / "web" / "_build"
    root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root.parent) as work:
        web = Path(work) / "web"
        container = subprocess.check_output(
            ["sudo", "-n", "docker", "create", "--network", "none", "--pull", "never", image],
            text=True,
        ).strip()
        try:
            with (Path(work) / "web.tar").open("wb") as archive:
                subprocess.run(["sudo", "-n", "docker", "cp", container + ":/app/web", "-"],
                               stdout=archive, check=True)
        finally:
            subprocess.run(["sudo", "-n", "docker", "rm", "-v", container], check=True, stdout=subprocess.DEVNULL)
        shutil.unpack_archive(Path(work) / "web.tar", work, filter="data")
        if not (web / "main.dart.js").is_file() or not (web / "index.html").is_file():
            raise ValueError("Missing Flutter build")
        # Same path order and bytes as StaticFileHandler on Linux, before adding sidecars.
        digest = hashlib.sha256()
        files = []
        for path in sorted(web.rglob("*"), key=os.fsencode):
            if path.is_symlink():
                raise ValueError("Unexpected symbolic link in web build")
            if path.is_file():
                files.append(path)
                digest.update(os.fsencode(path.relative_to(web)))
                digest.update(path.read_bytes())
        destination = root / digest.hexdigest()[:24]
        if destination.exists():
            raise FileExistsError(destination)
        brotli = shutil.which("brotli")
        for path in files:
            if path.suffix not in {".wasm", ".js", ".css", ".json", ".ttf", ".otf", ".svg"}:
                continue
            if path.stat().st_size < 512:
                continue
            with path.open("rb") as source, gzip.open(str(path) + ".gz", "xb") as output:
                shutil.copyfileobj(source, output)
            if brotli:
                subprocess.run([brotli, "-q", "9", str(path)], check=True)
        web.rename(destination)
        print(f"Staged {len(files)} files at /_build/{destination.name}/ (brotli={bool(brotli)})")


if __name__ == "__main__":
    if len(sys.argv) != 2 or not sys.argv[1].startswith("mmr/backend:"):
        raise SystemExit("Usage: python3 stage-web.py mmr/backend:VERSION")
    stage(sys.argv[1])
