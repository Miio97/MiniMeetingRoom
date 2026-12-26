"""Prepare Coturn 4.19.2 and its monitor key over SSH. No service is restarted."""

import argparse
import ipaddress
from pathlib import Path
import re
import shlex
import socket
import subprocess


BACKEND = "cd ~/mmr-backend-v1/deployment/backend && "
TURN = "cd ~/mmr-turn-v4/deployment/stun-turn && "


def ssh(key, host, command, data=b""):
    # Secret values only travel through private pipes, never command arguments or logs.
    result = subprocess.run(
        ["ssh.exe", "-T", "-i", str(key), "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
         "-o", "StrictHostKeyChecking=yes", "-o", "ForwardAgent=no", "-o", "ConnectTimeout=10",
         f"ubuntu@{host}", command],
        input=data, capture_output=True, timeout=35,
    )
    if result.returncode:
        reason = {
            21: "kiem tra thu muc config va quyen 0:65534:750",
            22: "turnserver.conf da ton tai va khac cau hinh moi",
            23: "monitor.key.stun da co gia tri khac hoac bi lap",
            24: "kiem tra quyen cua config/server.properties",
            25: "IP rieng khong khop card mang tren VPS04",
            255: "kiem tra ket noi SSH, key pair va known_hosts",
        }.get(result.returncode, f"kiem tra thu muc deploy, Docker va sudo (ma {result.returncode})")
        raise SystemExit(f"{host}: {reason}.")
    return result.stdout


def coturn_config(domain, public, private, secret):
    template = Path(__file__).with_name("turnserver.conf.example").read_text(encoding="utf-8")
    # Coturn 4.19 uses TLS 1.2 as its minimum and renamed the CLI and software flags.
    legacy = {"no-tlsv1", "no-tlsv1_1", "no-cli", "no-software-attribute"}
    text = "\n".join(row for row in template.splitlines() if row not in legacy and not row.startswith("#"))
    text = text.replace("realm=turn.example.org", f"realm={domain}")
    text = text.replace("static-auth-secret=REPLACE_WITH_RANDOM_SECRET", f"static-auth-secret={secret}")
    if not {"use-auth-secret", f"realm={domain}", f"static-auth-secret={secret}"}.issubset(text.splitlines()):
        raise SystemExit("Kiem tra mau turnserver.conf.example.")
    return (text.rstrip() + f"""
listening-ip={private}
relay-ip={private}
external-ip={public}/{private}
no-tcp-relay
dtls=off
cli=off
software-attribute=off
prometheus
prometheus-address=127.0.0.1
prometheus-port=9641
""").encode()


INSTALL_TURN = r"""
import os, pathlib, socket, stat, sys, tempfile
data = sys.stdin.buffer.read()
directory = pathlib.Path("config")
info = directory.lstat()
if not stat.S_ISDIR(info.st_mode) or (info.st_uid, info.st_gid, stat.S_IMODE(info.st_mode)) != (0, 65534, 0o750):
    sys.exit(21)
try:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.bind((sys.argv[1], 0))
except OSError:
    sys.exit(25)
target = directory / "turnserver.conf"
if target.is_symlink() or (target.exists() and target.read_bytes() != data):
    sys.exit(22)
if not target.exists():
    with tempfile.NamedTemporaryFile(dir=directory) as f:
        f.write(data)
        f.flush()
        os.fchown(f.fileno(), 0, 65534)
        os.fchmod(f.fileno(), 0o640)
        os.link(f.name, target)
info = target.stat()
if target.read_bytes() != data or (info.st_uid, info.st_gid, stat.S_IMODE(info.st_mode)) != (0, 65534, 0o640):
    sys.exit(21)
"""


INSTALL_MONITOR = r"""
import os, pathlib, re, stat, subprocess, sys, tempfile
os.umask(0o077)
key = sys.stdin.buffer.read()
path = pathlib.Path("config/server.properties")
info = path.lstat()
if not stat.S_ISREG(info.st_mode) or (info.st_uid, info.st_gid, stat.S_IMODE(info.st_mode)) != (os.getuid(), 10001, 0o640):
    sys.exit(24)
old = path.read_bytes()
setting = b"monitor.key.stun=" + key
pattern = rb"(?m)^[ \t]*monitor\.key\.stun\b[^\r\n]*"
matches = re.findall(pattern, old)
if matches == [setting]:
    sys.exit(0)
if matches and (len(matches) != 1 or not re.fullmatch(rb"\s*monitor\.key\.stun\s*=\s*", matches[0])):
    sys.exit(23)
new = re.sub(pattern, setting, old) if matches else old + b"\n" + setting + b"\n"
backup = pathlib.Path(tempfile.mkdtemp(prefix="pre-turn-", dir=pathlib.Path.cwd().parents[1]))
(backup / "server.properties").write_bytes(old)
stage = backup / "server.properties.new"
stage.write_bytes(new)
subprocess.run(["sudo", "-n", "chgrp", "10001", str(stage)], check=True)
stage.chmod(0o640)
if path.read_bytes() != old:
    sys.exit(24)
os.replace(stage, path)
if path.read_bytes() != new:
    sys.exit(24)
print(backup.name)
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--key", type=Path, required=True)
    for name in ("backend", "turn", "private"):
        parser.add_argument("--" + name, type=ipaddress.IPv4Address, required=True)
    parser.add_argument("--domain", required=True)
    args = parser.parse_args()
    if not args.key.is_file() or not re.fullmatch(r"[a-zA-Z0-9.-]+", args.domain):
        parser.error("Kiem tra duong dan key va ten mien.")
    if args.backend == args.turn or str(args.turn) not in socket.gethostbyname_ex(args.domain)[2]:
        parser.error("Kiem tra IP Backend, VPS04 va ban ghi DNS cua TURN.")

    ssh(args.key, args.turn, TURN + "sudo -n docker compose config --quiet")
    secret = ssh(args.key, args.backend, BACKEND +
                 """sudo -n docker compose exec -T backend sh -ec 'printf %s "$MMR_TURN_SECRET"'""")
    agent = ssh(args.key, args.turn, TURN + """sed -n 's/^AGENT_KEY=//p' .env""").strip()
    if not re.fullmatch(rb"[a-zA-Z0-9_+./=-]{32,256}", secret):
        raise SystemExit("Kiem tra TURN_SECRET tren Backend. Khong gui gia tri khoa.")
    if not re.fullmatch(rb"[a-fA-F0-9]{64}", agent) or agent == secret:
        raise SystemExit("Kiem tra AGENT_KEY tren VPS04. Hai khoa phai khac nhau.")

    config = coturn_config(args.domain, args.turn, args.private, secret.decode("ascii"))
    ssh(args.key, args.turn, TURN + "sudo -n python3 -I -c " + shlex.quote(INSTALL_TURN)
        + " " + str(args.private), config)
    print("VPS04: turnserver.conf OK")
    backup = ssh(args.key, args.backend, BACKEND + "python3 -I -c " + shlex.quote(INSTALL_MONITOR), agent)
    if re.fullmatch(rb"pre-turn-[a-z0-9_]+\n", backup):
        print("Backup: ~/mmr-backend-v1/" + backup.decode().strip() + "/server.properties")
    print("VPS01: monitor.key.stun OK")


if __name__ == "__main__":
    try:
        main()
    except (OSError, subprocess.TimeoutExpired):
        raise SystemExit("Khong the ket noi. Kiem tra DNS, SSH va IP cua hai may.") from None
