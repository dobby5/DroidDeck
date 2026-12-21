#!/usr/bin/env python3
"""Make, check, pack, sign and inspect DroidDeck add-ons (.dlc).

  dlc.py new <folder> --id <id> [--name <name>]   start an add-on from the template
  dlc.py build <folder> [--watch]                 compile src/ into scripts/main.js, once or on every change
  dlc.py test <folder>                            run the Kotlin tests of tests/ in Node against an in-memory app
  dlc.py validate <folder|file.dlc>               check it the way DroidDeck does before it installs
  dlc.py pack <folder> [-o out.dlc] [--key key]   build, then write a .dlc, signed when a key is given
  dlc.py sign <file.dlc> --key <key> [-o out]     sign (or re-sign) a packed add-on
  dlc.py keygen <key.json> [--name <name>]        make a signing key and print its trust-store entry
  dlc.py inspect <file.dlc> [--trust keys.json]   show what a package holds and who signed it
  dlc.py index <index.json> <file.dlc>...          add releases to a repository index
  dlc.py schemas <folder>                         write JSON schemas of the manifest, screens, storage and locales

A .dlc is a ZIP archive. signature.json lists the SHA-256 of every other file; a signed package adds an ECDSA P-256
signature (SHA-256, DER) of the lines "<sha256>  <path>\\n", sorted by path, and the signer's public key as Base64
X.509 SubjectPublicKeyInfo.

Add-ons are written in Kotlin. `build` and `test` run the add-on's Gradle build, which applies the plugin in kotlin/ and
compiles src/ with the API library in kotlin/api/ and the declarations `generate` writes from the manifest. They run
through the repository's Gradle wrapper and need JDK 17 or newer; Gradle fetches the Kotlin compiler, and for tests
Node.js, on first use. Everything else needs only the Python standard library.

The rules below mirror addon-engine (format/Manifest.kt, format/Permissions.kt, ui/Screen.kt, storage/SchemaDatabase.kt,
locale/Locales.kt). tools/tests/test_addons_dlc.py fails when they drift apart. Expressions inside ${...} are checked by
the app only.
"""

from __future__ import annotations

import argparse
import base64
import binascii
import hashlib
import hmac
import io
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

API_VERSIONS = {1}
SIGNATURE_FILE = "signature.json"
MANIFEST_FILE = "manifest.json"
MAX_ENTRIES = 4000
MAX_TOTAL = 256 << 20
MAX_FILE = 128 << 20
MAX_RATIO = 200
SCRIPTS = "scripts/"
# Top-level entries of a source folder that a package never holds; addon-engine's Archive.SOURCE_ONLY.
SOURCE_ONLY = {"src", "tests", "tools", "settings.gradle.kts", "build.gradle.kts"}
ZIP_TIME = (1980, 1, 1, 0, 0, 0)

PERMISSIONS = {
    "notifications": "normal",
    "network": "dangerous",
    "downloads": "dangerous",
    "packages.query": "normal",
    "packages.launch": "normal",
    "packages.install": "dangerous",
    "folders": "dangerous",
    "files.share": "dangerous",
    "media.playback": "normal",
    "library.read": "dangerous",
    "library.manage": "dangerous",
    "library.entries": "normal",
    "session.mounts": "dangerous",
    "session.run": "dangerous",
    "desktop.packages": "dangerous",
    "background.service": "dangerous",
    "web.view": "normal",
    "process.native": "privileged",
}

ID = re.compile(r"[a-z][a-z0-9]*([._-][a-z0-9]+)*")
KEY = re.compile(r"[a-z][A-Za-z0-9_]{0,63}")
NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,63}")
EXPR_FUNCTIONS = {"len", "empty", "str", "num", "contains", "lower", "upper", "round", "join", "min", "max", "t", "asset"}
EXPR_ROOTS = {"state", "settings", "params", "item", "index", "addon", "screen"}
EXPR_STRING = re.compile(r"'(?:[^'\\]|\\.)*'")
EXPR_WORD = re.compile(r"(?<![\w.])([A-Za-z_]\w*)(\s*\()?")
TEMPLATE_PART = re.compile(r"\$\{(.*?)\}")
EVENT = re.compile(r"[a-z][a-z0-9_.-]{0,63}")
HOST = re.compile(r"(\*\.)?([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)*[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
LOCALE = re.compile(r"[a-z]{2,3}([-_][A-Za-z0-9]{2,8})?")
LOCALE_FILE = re.compile(r"locales/([a-z]{2,3}([-_][A-Za-z0-9]{2,8})?)\.json")
VERSION = re.compile(r"(\d{1,9})(\.\d{1,9}){0,3}(-[0-9A-Za-z.]{1,32})?")
SEGMENT = re.compile(r"[A-Za-z0-9_@+-][A-Za-z0-9._@+-]{0,99}")
SETTING_TYPES = {"text", "toggle", "number", "choice"}
PLACEMENTS = {"bar", "more", "hidden"}
TOP = {
    "$schema", "id", "name", "description", "version", "author", "apiVersion", "minAppVersion", "entryPoint", "icon",
    "permissions", "dependencies", "enabledByDefault", "network", "exports", "events", "settings", "navigation",
    "defaultLocale", "storage", "settingsScreen", "gameActions", "programs",
}
# Android ABIs a package may ship programs for, as bin/<abi>/<name>; Manifest.ABIS.
ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}
PROGRAM = re.compile(r"[a-z][a-z0-9_-]{0,31}")

# Screen nodes: (container, required properties, {property: kind}), as ui/Screen.kt's SPECS.
SPECS = {
    "Screen": (True, set(), {"title": "text", "onOpen": "action", "scroll": "value", "spacing": "number"}),
    "Column": (True, set(), {"spacing": "number", "arrangement": "arrange"}),
    "Row": (True, set(), {"spacing": "number", "arrangement": "arrange", "scroll": "value"}),
    "Box": (True, set(), {"contentAlign": "align"}),
    "Card": (True, set(), {"onClick": "action", "spacing": "number"}),
    "Text": (False, {"text"}, {"text": "text", "style": "style", "color": "style", "maxLines": "number"}),
    "Button": (False, {"text"}, {"text": "text", "onClick": "action", "enabled": "value", "style": "style", "icon": "text"}),
    "Icon": (False, {"name"}, {"name": "text", "size": "number", "color": "style", "description": "text"}),
    "Image": (False, {"src"}, {"src": "asset", "size": "number", "scale": "scale", "shape": "shape", "description": "text"}),
    "Chip": (False, {"text"}, {"text": "text", "selected": "value", "tone": "value", "onClick": "action", "enabled": "value"}),
    "Tile": (False, {"title"}, {
        "title": "text", "image": "asset", "wide": "asset", "shape": "shape", "subtitle": "text", "badge": "text",
        "badgeTone": "value", "corner": "text", "onClick": "action",
    }),
    "TextField": (False, {"value"}, {
        "value": "binding", "label": "text", "placeholder": "text", "onChange": "action", "onSubmit": "action",
        "validate": "rules", "keyboard": "keyboard", "singleLine": "value", "enabled": "value",
    }),
    "Checkbox": (False, {"checked"}, {"checked": "binding", "label": "text", "onChange": "action", "enabled": "value"}),
    "Switch": (False, {"checked"}, {"checked": "binding", "label": "text", "summary": "text", "onChange": "action", "enabled": "value"}),
    "Slider": (False, {"value"}, {
        "value": "binding", "label": "text", "min": "number", "max": "number", "steps": "number", "onChange": "action", "enabled": "value",
    }),
    "Dropdown": (False, {"selected", "options"}, {"selected": "binding", "options": "value", "label": "text", "icon": "text", "onChange": "action", "enabled": "value"}),
    "Header": (True, {"title", "query"}, {"title": "text", "count": "text", "query": "binding", "placeholder": "text", "onQuery": "action", "display": "value"}),
    "Group": (True, set(), {"title": "text", "detail": "text"}),
    "Setting": (True, {"title"}, {"title": "text", "summary": "text", "stacked": "value"}),
    "Check": (True, {"state", "title"}, {"state": "value", "title": "text", "detail": "text", "divider": "value"}),
    "Readiness": (True, {"passing", "total", "open"}, {
        "passing": "value", "total": "value", "line": "text", "title": "text", "ready": "value", "open": "binding",
    }),
    "Choice": (False, {"label"}, {
        "label": "text", "status": "text", "selected": "value", "enabled": "value", "onClick": "action", "copy": "text",
    }),
    "LazyColumn": (False, {"items"}, {"items": "value", "key": "text", "spacing": "number", "resetOn": "value"}),
    "LazyGrid": (False, {"items"}, {"items": "value", "key": "text", "spacing": "number", "minWidth": "number", "resetOn": "value"}),
    "Spacer": (False, set(), {"size": "number"}),
    "Divider": (False, set(), {}),
    "Dialog": (True, {"visible"}, {"title": "text", "text": "text", "confirm": "button", "dismiss": "button", "onDismiss": "action", "wide": "value"}),
    "ProgressIndicator": (False, set(), {"progress": "value", "style": "style"}),
    "Qr": (False, {"value"}, {"value": "text", "size": "number", "description": "text"}),
}
COMMON = {"visible": "value", "padding": "padding", "width": "size", "height": "size", "weight": "number", "align": "align"}
STRUCTURE = {"type", "children", "item", "empty", "id"}
CHOICES = {
    "style": {"title", "headline", "body", "label", "caption", "primary", "secondary", "compact", "text", "linear", "circular", "muted", "error", "accent", "ok", "warn"},
    "align": {"start", "center", "end"},
    "arrange": {"start", "center", "end", "spaceBetween", "spaceAround"},
    "size": {"fill", "wrap"},
    "keyboard": {"text", "number", "email", "password", "uri"},
    "scale": {"fit", "crop", "fill"},
    "shape": {"capsule", "wide"},
}
LISTS = {"LazyColumn", "LazyGrid"}
NODE_ID = re.compile(r"[A-Za-z_][A-Za-z0-9_-]{0,63}")
MAX_NODES = 2000
MAX_DEPTH = 32
COLUMN_TYPES = {"integer", "real", "text", "boolean", "json"}
TABLE_NAME = re.compile(r"[a-z][a-z0-9_]{0,31}")
MIGRATION_STEPS = {"createTable", "addColumn", "dropTable", "addIndex", "dropIndex"}


class DlcError(Exception):
    pass


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def valid_path(path: str) -> bool:
    if not path or len(path) > 200:
        return False
    parts = path.split("/")
    return len(parts) <= 8 and all(p not in (".", "..") and SEGMENT.fullmatch(p) for p in parts)


def parse_version(text) -> tuple | None:
    if not isinstance(text, str) or not VERSION.fullmatch(text):
        return None
    core, _, pre = text.partition("-")
    parts = [int(p) for p in core.split(".")]
    return tuple(parts + [0] * (4 - len(parts))), pre


# ECDSA P-256 with SHA-256 and deterministic nonces (RFC 6979).

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
G = (0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296,
     0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5)
SPKI_PREFIX = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")


def _add(p1, p2):
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    (x1, y1), (x2, y2) = p1, p2
    if x1 == x2 and (y1 + y2) % P == 0:
        return None
    if p1 == p2:
        m = (3 * x1 * x1 + A) * pow(2 * y1, -1, P) % P
    else:
        m = (y2 - y1) * pow(x2 - x1, -1, P) % P
    x3 = (m * m - x1 - x2) % P
    return x3, (m * (x1 - x3) - y1) % P


def _mul(k: int, point):
    result = None
    while k:
        if k & 1:
            result = _add(result, point)
        point = _add(point, point)
        k >>= 1
    return result


def _on_curve(point) -> bool:
    x, y = point
    return 0 <= x < P and 0 <= y < P and (y * y - x * x * x - A * x - B) % P == 0


def _nonce(d: int, digest: bytes) -> int:
    x = d.to_bytes(32, "big")
    h = (int.from_bytes(digest, "big") % N).to_bytes(32, "big")
    v, k = b"\x01" * 32, b"\x00" * 32
    k = hmac.new(k, v + b"\x00" + x + h, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    k = hmac.new(k, v + b"\x01" + x + h, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    while True:
        v = hmac.new(k, v, hashlib.sha256).digest()
        candidate = int.from_bytes(v, "big")
        if 1 <= candidate < N:
            return candidate
        k = hmac.new(k, v + b"\x00", hashlib.sha256).digest()
        v = hmac.new(k, v, hashlib.sha256).digest()


def _der_int(value: int) -> bytes:
    raw = value.to_bytes((value.bit_length() + 8) // 8, "big")
    return b"\x02" + bytes([len(raw)]) + raw


def sign_raw(d: int, message: bytes) -> tuple[int, int]:
    digest = hashlib.sha256(message).digest()
    e = int.from_bytes(digest, "big")
    k = _nonce(d, digest)
    r = _mul(k, G)[0] % N
    s = pow(k, -1, N) * (e + r * d) % N
    return r, s


def sign(d: int, message: bytes) -> str:
    r, s = sign_raw(d, message)
    body = _der_int(r) + _der_int(s)
    return base64.b64encode(b"\x30" + bytes([len(body)]) + body).decode()


def _read_der_signature(data: bytes) -> tuple[int, int]:
    if len(data) < 8 or data[0] != 0x30 or data[1] != len(data) - 2:
        raise ValueError("not a DER signature")
    values, i = [], 2
    for _ in range(2):
        if data[i] != 0x02:
            raise ValueError("not a DER signature")
        n = data[i + 1]
        values.append(int.from_bytes(data[i + 2:i + 2 + n], "big"))
        i += 2 + n
    if i != len(data):
        raise ValueError("not a DER signature")
    return values[0], values[1]


def public_point(encoded: str):
    der = base64.b64decode(encoded, validate=True)
    if len(der) != len(SPKI_PREFIX) + 65 or not der.startswith(SPKI_PREFIX) or der[len(SPKI_PREFIX)] != 4:
        raise ValueError("not an uncompressed P-256 public key")
    raw = der[len(SPKI_PREFIX) + 1:]
    point = int.from_bytes(raw[:32], "big"), int.from_bytes(raw[32:], "big")
    if not _on_curve(point):
        raise ValueError("the public key is not on P-256")
    return point


def encode_public(point) -> str:
    return base64.b64encode(SPKI_PREFIX + b"\x04" + point[0].to_bytes(32, "big") + point[1].to_bytes(32, "big")).decode()


def verify(message: bytes, signature: str, public_key: str) -> bool:
    try:
        q = public_point(public_key)
        r, s = _read_der_signature(base64.b64decode(signature, validate=True))
    except (ValueError, binascii.Error):
        return False
    if not (1 <= r < N and 1 <= s < N):
        return False
    e = int.from_bytes(hashlib.sha256(message).digest(), "big")
    w = pow(s, -1, N)
    point = _add(_mul(e * w % N, G), _mul(r * w % N, q))
    return point is not None and point[0] % N == r


def key_id(public_key: str) -> str:
    return sha256(base64.b64decode(public_key))


def payload(files: dict[str, str]) -> bytes:
    return "".join(f"{files[p]}  {p}\n" for p in sorted(files)).encode()


@dataclass
class Key:
    private: int
    public: str
    name: str

    @staticmethod
    def load(path: Path) -> "Key":
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            d = int(data["privateKey"], 16)
        except (OSError, ValueError, KeyError, TypeError) as e:
            raise DlcError(f"{path} is not a key made by 'dlc.py keygen': {e}")
        if not 1 <= d < N:
            raise DlcError(f"{path} holds an invalid private key")
        public = encode_public(_mul(d, G))
        if data.get("publicKey") not in (None, public):
            raise DlcError(f"{path}: the public key does not belong to the private key")
        return Key(d, public, data.get("name", ""))


# Reading packages


@dataclass
class Package:
    """An add-on's files, from a folder or a .dlc, with signature.json kept apart."""
    source: Path
    files: dict[str, bytes]
    signature: dict | None = None
    problems: list[str] = field(default_factory=list)

    def text(self, path: str) -> str | None:
        data = self.files.get(path)
        return None if data is None else data.decode("utf-8")

    def digests(self) -> dict[str, str]:
        return {p: sha256(b) for p, b in self.files.items()}


def read_folder(folder: Path) -> Package:
    if not (folder / MANIFEST_FILE).is_file():
        raise DlcError(f"{folder} has no {MANIFEST_FILE}")
    files, problems, lower = {}, [], set()
    for f in sorted(folder.rglob("*")):
        rel = f.relative_to(folder).as_posix()
        parts = rel.split("/")
        if any(part.startswith(".") for part in parts) or parts[0] in SOURCE_ONLY or not f.is_file() or rel == SIGNATURE_FILE:
            continue
        if rel.lower() in lower:
            problems.append(f"{rel}: listed twice, ignoring case")
            continue
        lower.add(rel.lower())
        if f.is_symlink():
            problems.append(f"{rel}: links are not allowed")
            continue
        if not valid_path(rel):
            problems.append(f"{rel}: not a valid package path (ASCII letters, digits, ._@+-; at most 8 levels)")
            continue
        if f.stat().st_size > MAX_FILE:
            problems.append(f"{rel}: larger than 128 MiB")
            continue
        files[rel] = f.read_bytes()
    if len(files) >= MAX_ENTRIES:
        problems.append(f"more than {MAX_ENTRIES - 1} files")
    if sum(len(b) for b in files.values()) > MAX_TOTAL:
        problems.append("more than 256 MiB of files")
    return Package(folder, files, None, problems)


def read_dlc(path: Path) -> Package:
    problems, files, signature = [], {}, None
    try:
        archive = zipfile.ZipFile(path)
    except (OSError, zipfile.BadZipFile) as e:
        raise DlcError(f"{path} is not a ZIP archive: {e}")
    with archive:
        infos = archive.infolist()
        if len(infos) > MAX_ENTRIES:
            raise DlcError(f"{path} has more than {MAX_ENTRIES} entries")
        total, lower = 0, set()
        for info in infos:
            # zipfile turns backslashes into slashes on Windows; the engine sees, and refuses, the stored name.
            name = info.orig_filename
            if info.is_dir():
                continue
            if name.lower() in lower:
                problems.append(f"{name}: listed twice, ignoring case")
                continue
            lower.add(name.lower())
            if not valid_path(name):
                problems.append(f"{name}: not a valid package path")
                continue
            if (info.external_attr >> 16) & 0o170000 == 0o120000:
                problems.append(f"{name}: links are not allowed")
                continue
            if info.file_size > MAX_FILE:
                problems.append(f"{name}: larger than 128 MiB")
                continue
            total += info.file_size
            if total > MAX_TOTAL:
                raise DlcError(f"{path} unpacks to more than 256 MiB")
            if info.compress_size and info.file_size / info.compress_size > MAX_RATIO:
                problems.append(f"{name}: compressed more than {MAX_RATIO} to 1")
                continue
            data = archive.read(info)
            if name == SIGNATURE_FILE:
                try:
                    signature = json.loads(data.decode("utf-8"))
                except ValueError as e:
                    problems.append(f"signature.json is not JSON: {e}")
            else:
                files[name] = data
    return Package(path, files, signature, problems)


def read(path: Path) -> Package:
    return read_folder(path) if path.is_dir() else read_dlc(path)


# Checks


def check_signature(pkg: Package, trust: dict[str, dict] | None = None) -> tuple[list[str], dict]:
    """Problems with signature.json, and what it says about the signer."""
    info = {"signed": False, "keyId": None, "trusted": None}
    sig = pkg.signature
    if sig is None:
        return ([] if pkg.source.is_dir() else ["the package has no signature.json"]), info
    problems = []
    if not isinstance(sig, dict):
        return ["signature.json is not a JSON object"], info
    for k in set(sig) - {"format", "files", "signer", "signature"}:
        problems.append(f"signature.json has unknown field '{k}'")
    if sig.get("format") != 1:
        problems.append("signature.json has an unknown format")
    listed = sig.get("files")
    if not isinstance(listed, dict):
        return problems + ["signature.json lists no files"], info
    digests = pkg.digests()
    for p in sorted(set(digests) - set(listed)):
        problems.append(f"'{p}' is not listed in signature.json")
    for p in sorted(set(listed) - set(digests)):
        problems.append(f"'{p}' is listed in signature.json but missing")
    for p in sorted(set(listed) & set(digests)):
        if listed[p] != digests[p]:
            problems.append(f"'{p}' does not match its digest")
    public = (sig.get("signer") or {}).get("publicKey") if isinstance(sig.get("signer"), dict) else None
    signature = sig.get("signature")
    if (public is None) != (signature is None):
        problems.append("signature.json needs both signer and signature, or neither")
    elif public is not None:
        info["signed"] = True
        try:
            info["keyId"] = key_id(public)
        except (ValueError, binascii.Error):
            problems.append("the signer's public key is not Base64")
        if not verify(payload(listed), signature, public):
            problems.append("the signature is invalid")
        if trust is not None and info["keyId"]:
            entry = trust.get(info["keyId"])
            info["trusted"] = entry is not None
            info["signerName"] = entry.get("name") if entry else None
            info["privileged"] = bool(entry and entry.get("privileged"))
    return problems, info


def check_manifest(m) -> list[str]:
    problems = []
    if not isinstance(m, dict):
        return ["manifest.json is not a JSON object"]
    for k in sorted(set(m) - TOP):
        problems.append(f"unknown field '{k}'")
    if not (isinstance(m.get("id"), str) and 2 <= len(m["id"]) <= 64 and ID.fullmatch(m["id"])):
        problems.append("id must be 2–64 lowercase letters and digits, separated by '.', '_' or '-'")
    if not (isinstance(m.get("name"), str) and 1 <= len(m["name"].strip()) <= 80):
        problems.append("name must be 1–80 characters")
    if "description" in m and not (isinstance(m["description"], str) and len(m["description"]) <= 500):
        problems.append("description must be text of at most 500 characters")
    if parse_version(m.get("version")) is None:
        problems.append("version must look like 1.0.0")
    if "author" in m and not (isinstance(m["author"], str) and len(m["author"]) <= 80):
        problems.append("author must be text of at most 80 characters")
    if not (isinstance(m.get("apiVersion"), int) and not isinstance(m.get("apiVersion"), bool) and m["apiVersion"] in API_VERSIONS):
        problems.append(f"apiVersion must be one of {', '.join(map(str, sorted(API_VERSIONS)))}")
    if "minAppVersion" in m and parse_version(m["minAppVersion"]) is None:
        problems.append("minAppVersion must look like 0.8.0")
    entry = m.get("entryPoint")
    if not (isinstance(entry, str) and valid_path(entry) and entry.startswith(SCRIPTS) and entry.endswith(".js")):
        problems.append("entryPoint must be a compiled module under scripts/, such as scripts/main.js")
    if "icon" in m and not (isinstance(m["icon"], str) and valid_path(m["icon"])):
        problems.append("icon must be a path inside the package")
    perms = m.get("permissions", [])
    if not isinstance(perms, list):
        problems.append("permissions must be a list")
        perms = []
    for p in perms:
        if p not in PERMISSIONS:
            problems.append(f"unknown permission '{p}'")
    if len(perms) != len(set(map(str, perms))):
        problems.append("permissions are listed twice")
    network = m.get("network")
    hosts = []
    if network is not None:
        if not isinstance(network, dict):
            problems.append("network must be an object")
        else:
            for k in set(network) - {"hosts"}:
                problems.append(f"unknown field 'network.{k}'")
            for h in network.get("hosts") or []:
                if isinstance(h, str) and len(h) <= 253 and HOST.fullmatch(h.lower()):
                    hosts.append(h)
                else:
                    problems.append(f"network.hosts has an invalid host '{h}'")
    if "network" in perms and not hosts:
        problems.append("the network permission needs network.hosts")
    if "network" not in perms and hosts:
        problems.append("network.hosts needs the network permission")
    deps = m.get("dependencies", [])
    if not isinstance(deps, list):
        problems.append("dependencies must be a list")
        deps = []
    for d in deps:
        if isinstance(d, str):
            dep_id = d.split("@", 1)[0]
        elif isinstance(d, dict):
            dep_id = d.get("id")
        else:
            problems.append("a dependency must be \"id@range\" or an object")
            continue
        if not (isinstance(dep_id, str) and ID.fullmatch(dep_id)):
            problems.append(f"dependency has an invalid id '{dep_id}'")
        elif dep_id == m.get("id"):
            problems.append("an add-on cannot depend on itself")
    for name, pattern in (("exports", NAME), ("events", EVENT), ("programs", PROGRAM)):
        value = m.get(name, [])
        if not isinstance(value, list):
            problems.append(f"{name} must be a list")
            continue
        for v in value:
            if not (isinstance(v, str) and pattern.fullmatch(v)):
                problems.append(f"{name} has an invalid name '{v}'")
    keys = []
    for s in m.get("settings") or []:
        problems += check_setting(s)
        if isinstance(s, dict):
            keys.append(s.get("key"))
    if len(keys) != len(set(map(str, keys))):
        problems.append("settings keys must be unique")
    navs = []
    for n in m.get("navigation") or []:
        problems += check_nav(n)
        if isinstance(n, dict):
            navs.append(n.get("id"))
    if len(navs) != len(set(map(str, navs))):
        problems.append("navigation ids must be unique")
    if "enabledByDefault" in m and not isinstance(m["enabledByDefault"], bool):
        problems.append("enabledByDefault must be true or false")
    if "defaultLocale" in m and not (isinstance(m["defaultLocale"], str) and LOCALE.fullmatch(m["defaultLocale"])):
        problems.append("defaultLocale must be a language code")
    for name in ("storage", "settingsScreen"):
        if name in m and not (isinstance(m[name], str) and valid_path(m[name]) and m[name].endswith(".json")):
            problems.append(f"{name} must be a .json file inside the package")
    if "gameActions" in m:
        exports = m.get("exports") if isinstance(m.get("exports"), list) else []
        if not (isinstance(m["gameActions"], str) and m["gameActions"] in exports):
            problems.append("gameActions must name a function listed under exports")
        elif "library.read" not in perms:
            problems.append("gameActions needs the library.read permission")
    programs = m.get("programs") if isinstance(m.get("programs"), list) else []
    if len(programs) != len(set(map(str, programs))):
        problems.append("programs are listed twice")
    if programs and "process.native" not in perms:
        problems.append("programs needs the process.native permission")
    return problems


def check_setting(s) -> list[str]:
    if not isinstance(s, dict):
        return ["each setting must be an object"]
    key = s.get("key")
    if not (isinstance(key, str) and KEY.fullmatch(key)):
        return [f"setting key '{key}' is invalid"]
    kind = s.get("type")
    if kind not in SETTING_TYPES:
        return [f"setting {key} needs a type: {', '.join(sorted(SETTING_TYPES))}"]
    if not (isinstance(s.get("title"), str) and s["title"].strip()):
        return [f"setting {key} needs a title"]
    problems = [f"unknown field '{k}' in setting {key}" for k in sorted(set(s) - {"key", "type", "title", "summary", "default", "options", "min", "max"})]
    options = []
    for o in s.get("options") or []:
        v = o.get("value") if isinstance(o, dict) else None
        if v is None or not isinstance(o.get("label"), str) or isinstance(v, bool) or not isinstance(v, (str, int, float)):
            problems.append(f"setting {key} has an invalid option")
        else:
            options.append(v)
    default = s.get("default")
    fits = {
        "text": default is None or isinstance(default, str),
        "toggle": default is None or isinstance(default, bool),
        "number": default is None or (isinstance(default, (int, float)) and not isinstance(default, bool)),
        "choice": bool(options) and (default is None or default in options),
    }[kind]
    if not fits:
        problems.append(f"setting {key} has a default or options that do not fit type {kind}")
    return problems


def check_nav(n) -> list[str]:
    if not isinstance(n, dict):
        return ["each navigation entry must be an object"]
    nav_id = n.get("id")
    if not (isinstance(nav_id, str) and KEY.fullmatch(nav_id)):
        return [f"navigation id '{nav_id}' is invalid"]
    problems = [f"unknown field '{k}' in navigation {nav_id}" for k in sorted(set(n) - {"id", "title", "icon", "screen", "placement", "after"})]
    if not (isinstance(n.get("title"), str) and n["title"].strip()):
        problems.append(f"navigation {nav_id} needs a title")
    screen = n.get("screen")
    if not (isinstance(screen, str) and valid_path(screen) and screen.endswith(".json")):
        problems.append(f"navigation {nav_id} needs a screen .json file")
    if n.get("placement", "more") not in PLACEMENTS:
        problems.append(f"navigation {nav_id} has placement other than {', '.join(sorted(PLACEMENTS))}")
    return problems


class ScreenCheck:
    def __init__(self, files: set[str], locale_keys: set[str]):
        self.files = files
        self.locale_keys = locale_keys
        self.problems: list[str] = []
        self.nodes = 0
        self.navigates: set[str] = set()

    def problem(self, message: str):
        self.problems.append(message)

    def run(self, path: str, text: str) -> list[str]:
        try:
            root = json.loads(text)
        except ValueError as e:
            return [f"{path} is not valid JSON: {e}"]
        self.node(root, f"{path}:", 0)
        if isinstance(root, dict) and root.get("type") != "Screen":
            self.problem(f"{path}: the root node must be a Screen")
        return self.problems

    def node(self, value, at: str, depth: int):
        if depth > MAX_DEPTH:
            return self.problem(f"{at} nested deeper than {MAX_DEPTH} nodes")
        self.nodes += 1
        if self.nodes > MAX_NODES:
            return self.problem(f"{at} more than {MAX_NODES} nodes")
        if not isinstance(value, dict):
            return self.problem(f"{at} a node must be an object")
        kind = value.get("type")
        if not isinstance(kind, str):
            return self.problem(f"{at} a node needs a type")
        if kind not in SPECS:
            return self.problem(f"{at} unknown node type '{kind}'")
        container, required, props = SPECS[kind]
        here = at + kind
        for key, raw in value.items():
            if key in STRUCTURE:
                continue
            prop = props.get(key) or COMMON.get(key)
            if prop is None:
                self.problem(f"{here}: unknown property '{key}'")
            else:
                self.prop(prop, raw, f"{here}.{key}")
        for key in sorted(required - set(value)):
            self.problem(f"{here}: missing '{key}'")
        children = value.get("children")
        if children is not None:
            if not isinstance(children, list):
                self.problem(f"{here}: children must be a list")
            elif not container:
                self.problem(f"{here}: cannot have children")
            else:
                for i, c in enumerate(children):
                    self.node(c, f"{here}[{i}].", depth + 1)
        for part in ("item", "empty"):
            if part in value:
                if kind not in LISTS:
                    self.problem(f"{here}: only LazyColumn and LazyGrid have an {part} {'template' if part == 'item' else 'node'}")
                else:
                    self.node(value[part], f"{here}.{part}.", depth + 1)
        if kind in LISTS and "item" not in value:
            self.problem(f"{here}: needs an item template")
        if "id" in value and not (isinstance(value["id"], str) and NODE_ID.fullmatch(value["id"])):
            self.problem(f"{here}: invalid id '{value['id']}'")

    def prop(self, kind: str, raw, at: str):
        if kind == "text":
            self.text(raw, at)
        elif kind == "value":
            self.expression(raw, at)
        elif kind == "binding":
            self.binding(raw, at)
        elif kind == "action":
            self.action(raw, at)
        elif kind == "number":
            if isinstance(raw, bool) or not isinstance(raw, (int, float)):
                self.problem(f"{at} must be a number")
        elif kind == "padding":
            if isinstance(raw, dict):
                for side in sorted(set(raw) - {"horizontal", "vertical", "start", "top", "end", "bottom"}):
                    self.problem(f"{at}: unknown side '{side}'")
            elif isinstance(raw, bool) or not isinstance(raw, (int, float)):
                self.problem(f"{at} must be a number or an object")
        elif kind in CHOICES:
            if raw not in CHOICES[kind]:
                self.problem(f"{at} must be one of {', '.join(sorted(CHOICES[kind]))}")
        elif kind == "button":
            if not isinstance(raw, dict):
                self.problem(f"{at} must be an object with text and onClick")
            else:
                self.text(raw.get("text"), f"{at}.text")
                if "onClick" in raw:
                    self.action(raw["onClick"], f"{at}.onClick")
        elif kind == "rules":
            if not isinstance(raw, dict):
                self.problem(f"{at} must be an object")
            else:
                for rule in sorted(set(raw) - {"required", "minLength", "maxLength", "pattern", "min", "max", "message"}):
                    self.problem(f"{at}: unknown rule '{rule}'")
                if isinstance(raw.get("pattern"), str) and len(raw["pattern"]) > 200:
                    self.problem(f"{at}: pattern longer than 200 characters")
                if "message" in raw:
                    self.text(raw["message"], f"{at}.message")
        elif kind == "asset":
            if not isinstance(raw, str):
                self.problem(f"{at} must be @asset:path or an expression")
            elif raw.startswith("@asset:") and raw[len("@asset:"):] not in self.files:
                self.problem(f"{at}: asset '{raw[len('@asset:'):]}' is not in the package")

    def text(self, raw, at: str):
        if isinstance(raw, (int, float, bool)):
            return
        if not isinstance(raw, str):
            return self.problem(f"{at} must be text")
        if raw.startswith("@locale:") and raw[len("@locale:"):] not in self.locale_keys:
            self.problem(f"{at} uses missing locale key '{raw[len('@locale:'):]}'")
        elif not raw.startswith(("@locale:", "@asset:")):
            for part in TEMPLATE_PART.findall(raw.replace("$$", "")):
                self.expression(part, at)

    def expression(self, raw, at: str):
        """The names an expression reads, as the engine's parser checks them; the engine reports the rest on load."""
        if not isinstance(raw, str) or raw.startswith(("@locale:", "@asset:")):
            return
        for name, call in EXPR_WORD.findall(EXPR_STRING.sub("''", raw)):
            if call:
                if name not in EXPR_FUNCTIONS:
                    self.problem(f"{at}: unknown function '{name}'")
            elif name not in EXPR_ROOTS | {"true", "false", "null"}:
                self.problem(f"{at}: unknown name '{name}': paths start at {', '.join(sorted(EXPR_ROOTS))}, and text is quoted, as in '{name}'")

    def binding(self, raw, at: str):
        parts = raw.split(".") if isinstance(raw, str) else []
        if len(parts) < 2 or parts[0] not in ("state", "settings") or not all(NAME.fullmatch(p) for p in parts[1:]):
            self.problem(f"{at} must be a path under state. or settings.")

    def action(self, raw, at: str):
        if isinstance(raw, str):
            if not NAME.fullmatch(raw):
                self.problem(f"{at}: '{raw}' is not a function name")
        elif isinstance(raw, list):
            for i, a in enumerate(raw):
                self.action(a, f"{at}[{i}]")
        elif isinstance(raw, dict):
            if "call" in raw:
                if not (isinstance(raw["call"], str) and NAME.fullmatch(raw["call"])):
                    self.problem(f"{at}: call needs a function name")
                self.args(raw.get("args"), at)
            elif "navigate" in raw:
                screen = raw["navigate"]
                if not (isinstance(screen, str) and valid_path(screen) and screen in self.files):
                    self.problem(f"{at}: screen '{screen}' is not in the package")
                else:
                    self.navigates.add(screen)
                self.args(raw.get("params"), at)
            elif "back" in raw:
                pass
            elif "set" in raw:
                self.binding(raw["set"], f"{at}.set")
                self.expression(raw.get("value"), f"{at}.value")
            elif "toggle" in raw:
                self.binding(raw["toggle"], f"{at}.toggle")
            elif "open" in raw:
                if not (isinstance(raw["open"], str) and 1 <= len(raw["open"]) <= 200):
                    self.problem(f"{at}: open needs a route")
            else:
                self.problem(f"{at}: unknown action")
        else:
            self.problem(f"{at} must be an action")

    def args(self, raw, at: str):
        if raw is None:
            return
        if not isinstance(raw, dict):
            return self.problem(f"{at}: arguments must be an object")
        for k, v in raw.items():
            if not NAME.fullmatch(str(k)):
                self.problem(f"{at}: invalid argument name '{k}'")
            self.expression(v, f"{at}.{k}")


def check_storage(text: str, path: str) -> list[str]:
    try:
        s = json.loads(text)
    except ValueError as e:
        return [f"{path} is not valid JSON: {e}"]
    if not isinstance(s, dict):
        return [f"{path} must be an object"]
    problems = [f"{path}: unknown field '{k}'" for k in sorted(set(s) - {"$schema", "version", "tables", "migrations"})]
    version = s.get("version")
    if not (isinstance(version, int) and not isinstance(version, bool) and 1 <= version <= 100_000):
        problems.append(f"{path}: version must be a positive number")
        version = 1
    tables = s.get("tables") or {}
    if not isinstance(tables, dict):
        return problems + [f"{path}: tables must be an object"]
    if len(tables) > 64:
        problems.append(f"{path}: more than 64 tables")
    for name, table in tables.items():
        if not TABLE_NAME.fullmatch(name):
            problems.append(f"{path}: invalid table name '{name}'")
        if not isinstance(table, dict):
            problems.append(f"{path}: table {name} must be an object")
            continue
        columns = table.get("columns") or {}
        for column, kind in columns.items():
            if not TABLE_NAME.fullmatch(column) or column == "id":
                problems.append(f"{path}: invalid column '{column}' in {name}")
            if kind not in COLUMN_TYPES:
                problems.append(f"{path}: column {name}.{column} needs a type: {', '.join(sorted(COLUMN_TYPES))}")
        for index in table.get("indexes") or []:
            if not isinstance(index, list):
                problems.append(f"{path}: each index of {name} must be a list of columns")
                continue
            for c in index:
                if c not in columns and c != "id":
                    problems.append(f"{path}: index on {name} names unknown column '{c}'")
    seen = set()
    for m in s.get("migrations") or []:
        if not isinstance(m, dict):
            problems.append(f"{path}: each migration must be an object")
            continue
        v = m.get("version")
        if not (isinstance(v, int) and 2 <= v <= version):
            problems.append(f"{path}: a migration needs a version from 2 to {version}")
        if v in seen:
            problems.append(f"{path}: two migrations have the same version")
        seen.add(v)
        for step in m.get("steps") or []:
            if not (isinstance(step, dict) and len(step) == 1 and next(iter(step)) in MIGRATION_STEPS):
                problems.append(f"{path}: migration {v} has an invalid step")
    return problems


def locales(pkg: Package) -> tuple[dict[str, dict], list[str]]:
    tables, problems = {}, []
    for path in sorted(pkg.files):
        match = LOCALE_FILE.fullmatch(path)
        if not match:
            continue
        try:
            table = json.loads(pkg.text(path))
        except ValueError as e:
            problems.append(f"{path} is not valid JSON: {e}")
            continue
        if not isinstance(table, dict):
            problems.append(f"{path} must be an object")
            continue
        if len(table) > 5000:
            problems.append(f"{path} has more than 5000 entries")
        for k, v in table.items():
            if not isinstance(v, str):
                problems.append(f"{path}: '{k}' must be text")
        tables[match.group(1)] = table
    return tables, problems


def validate(pkg: Package, trust: dict[str, dict] | None = None) -> tuple[list[str], list[str], dict]:
    """Errors that keep the package from installing, warnings, and the signature details."""
    errors, warnings = list(pkg.problems), []
    sig_problems, sig_info = check_signature(pkg, trust)
    errors += sig_problems
    text = pkg.text(MANIFEST_FILE)
    if text is None:
        return errors + ["the package has no manifest.json"], warnings, sig_info
    try:
        manifest = json.loads(text)
    except ValueError as e:
        return errors + [f"manifest.json is not a JSON object: {e}"], warnings, sig_info
    manifest_problems = check_manifest(manifest)
    errors += manifest_problems
    if manifest_problems:
        return errors, warnings, sig_info
    files = set(pkg.files)
    needed = [manifest["entryPoint"], manifest.get("icon"), manifest.get("storage"), manifest.get("settingsScreen")]
    needed += [n["screen"] for n in manifest.get("navigation") or []]
    for path in needed:
        if path and path not in files:
            hint = "; run dlc.py build first" if path == manifest["entryPoint"] and pkg.source.is_dir() else ""
            errors.append(f"manifest.json names '{path}', which is not in the package{hint}")
    programs = set(manifest.get("programs") or [])
    for path in sorted(files):
        parts = path.split("/")
        if parts[0] == "bin" and not (len(parts) == 3 and parts[1] in ABIS and parts[2] in programs):
            errors.append(f"'{path}' is not bin/<abi>/<program> for a program manifest.json lists")
    for program in sorted(programs):
        if not any(f"bin/{abi}/{program}" in files for abi in ABIS):
            warnings.append(f"the program '{program}' is in no bin/<abi>/ folder: app.process.start fails for it")
    tables, locale_problems = locales(pkg)
    errors += locale_problems
    default = manifest.get("defaultLocale", "en")
    if tables and default not in tables:
        warnings.append(f"there is no locales/{default}.json for the default language")
    keys = {k.removesuffix(".one").removesuffix(".other") for t in tables.values() for k in t}
    for lang, table in tables.items():
        if lang != default and default in tables:
            for k in sorted(set(table) - set(tables[default])):
                warnings.append(f"locales/{lang}.json: '{k}' is not in locales/{default}.json")
    for value in [manifest.get("name"), manifest.get("description")] + [s.get("title") for s in manifest.get("settings") or []] + \
            [n.get("title") for n in manifest.get("navigation") or []]:
        if isinstance(value, str) and value.startswith("@locale:") and value[len("@locale:"):] not in keys:
            errors.append(f"manifest.json uses missing locale key '{value[len('@locale:'):]}'")
    if manifest.get("storage") in files:
        errors += check_storage(pkg.text(manifest["storage"]), manifest["storage"])
    screens = [s for s in files if s.endswith(".json") and (s.startswith("ui/") or s == manifest.get("settingsScreen"))]
    for screen in sorted(set(screens + [n["screen"] for n in manifest.get("navigation") or [] if n["screen"] in files])):
        errors += ScreenCheck(files, keys).run(screen, pkg.text(screen))
    privileged = [p for p in manifest.get("permissions") or [] if PERMISSIONS.get(p) == "privileged"]
    if privileged and sig_info["trusted"] is not None and not sig_info.get("privileged"):
        errors.append(f"'{privileged[0]}' needs a signer the trust store marks as privileged")
    elif privileged:
        warnings.append(f"'{privileged[0]}' installs only from a package signed by a key the app trusts as privileged")
    if not sig_info["signed"] and not pkg.source.is_dir():
        warnings.append("the package is unsigned: DroidDeck installs it only in developer mode or bundled in the APK")
    elif sig_info["trusted"] is False:
        warnings.append("the signer is not in the trust store: DroidDeck installs it only in developer mode")
    return errors, warnings, sig_info


def load_trust(path: Path | None) -> dict[str, dict] | None:
    if path is None:
        return None
    data = json.loads(path.read_text(encoding="utf-8"))
    return {key_id(k["publicKey"]): k for k in data.get("keys", [])}


# Building Kotlin


TOOLS = Path(__file__).resolve().parent
KOTLIN_TOOLS = TOOLS / "kotlin"
GENERATED = ".droiddeck/generated/Declarations.kt"
SCHEMA_FOLDER = ".droiddeck/schemas"
GRADLE_FILES = ("settings.gradle.kts", "build.gradle.kts")
SETTING_KT = {"text": "String", "toggle": "Boolean", "number": "Double", "choice": "String"}
COLUMN_KT = {"integer": "Double", "real": "Double", "text": "String", "boolean": "Boolean", "json": "dynamic"}
PLURALS = (".zero", ".one", ".two", ".few", ".many", ".other")
KOTLIN_KEYWORDS = {
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null", "object",
    "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
}


def kt_string(text: str) -> str:
    return json.dumps(text, ensure_ascii=False).replace("$", "\\$")


def kt_name(text: str) -> str:
    name = re.sub(r"[^A-Za-z0-9_]", "_", text)
    if not name or name[0].isdigit():
        name = "_" + name
    return f"`{name}`" if name in KOTLIN_KEYWORDS else name


def pascal(text: str) -> str:
    return "".join(part[:1].upper() + part[1:] for part in re.split(r"[^A-Za-z0-9]+", text) if part)


def default_locale(folder: Path, manifest: dict) -> dict:
    default = manifest.get("defaultLocale", "en")
    for candidate in [default] + sorted(p.stem for p in (folder / "locales").glob("*.json")):
        path = folder / "locales" / f"{candidate}.json"
        if path.is_file():
            try:
                table = json.loads(path.read_text(encoding="utf-8"))
            except ValueError:
                return {}
            return table if isinstance(table, dict) else {}
    return {}


def declarations(folder: Path, manifest: dict) -> str:
    """Kotlin declarations of this add-on's settings, tables, locale keys, screens and events, in the root package."""
    lines = ["// Generated by dlc.py from manifest.json, the storage schema, the screens and the default locale. Do not edit.",
             "@file:Suppress(\"ClassName\", \"ObjectPropertyName\", \"unused\")", "",
             "import com.droiddeck.addon.Column", "import com.droiddeck.addon.EventName", "import com.droiddeck.addon.LocaleKey",
             "import com.droiddeck.addon.Row", "import com.droiddeck.addon.ScreenPath", "import com.droiddeck.addon.Setting",
             "import com.droiddeck.addon.Table", "", "/** The settings of manifest.json. */", "object Settings {"]
    for s in manifest.get("settings") or []:
        if isinstance(s, dict) and isinstance(s.get("key"), str):
            kind = SETTING_KT.get(s.get("type"), "dynamic") + ("" if s.get("default") is not None else "?")
            lines.append(f"    val {kt_name(s['key'])} = Setting<{kind}>({kt_string(s['key'])})")
    lines += ["}", "", "/** The tables of the storage schema. */", "object Tables {"]
    tables = []
    schema_path = manifest.get("storage")
    if isinstance(schema_path, str) and (folder / schema_path).is_file():
        try:
            schema = json.loads((folder / schema_path).read_text(encoding="utf-8"))
        except ValueError:
            schema = {}
        for name, table in (schema.get("tables") or {}).items() if isinstance(schema, dict) else ():
            columns = (table.get("columns") or {}) if isinstance(table, dict) else {}
            tables.append((name, {c: k for c, k in columns.items() if isinstance(c, str)}))
    lines += [f"    val {kt_name(name)} = {pascal(name)}Table()" for name, _ in tables]
    lines.append("}")
    for name, columns in tables:
        row = f"{pascal(name)}Row"
        lines += ["", f"/** A row of the table `{name}`. */", f"external interface {row} : Row {{"]
        lines += [f"    var {kt_name(c)}: {COLUMN_KT.get(k, 'dynamic')}{'' if COLUMN_KT.get(k) == 'dynamic' else '?'}" for c, k in columns.items()]
        lines += ["}", "", f"class {pascal(name)}Table internal constructor() : Table<{row}>({kt_string(name)}) {{"]
        lines += [f"    val {kt_name(c)} = Column<{row}, {COLUMN_KT.get(k, 'Any?').replace('dynamic', 'Any?')}>({kt_string(c)})" for c, k in columns.items()]
        lines.append("}")
    lines += ["", "/** The keys of the default locale. */", "object Strings {"]
    keys = {}
    for key in default_locale(folder, manifest):
        base = next((key.removesuffix(p) for p in PLURALS if key.endswith(p)), key)
        keys.setdefault(kt_name(base), base)
    lines += [f"    val {name} = LocaleKey({kt_string(key)})" for name, key in sorted(keys.items())]
    lines += ["}", "", "/** The screens of the package. */", "object Screens {"]
    screens = {p.relative_to(folder).as_posix() for p in (folder / "ui").rglob("*.json")}
    if isinstance(manifest.get("settingsScreen"), str):
        screens.add(manifest["settingsScreen"])
    names = {}
    for path in sorted(screens):
        names.setdefault(kt_name(re.sub(r"^ui/|\.json$", "", path)), path)
    lines += [f"    val {name} = ScreenPath({kt_string(path)})" for name, path in sorted(names.items())]
    lines += ["}", "", "/** The events of manifest.json. */", "object Events {"]
    lines += [f"    val {kt_name(e)} = EventName({kt_string(e)})" for e in manifest.get("events") or [] if isinstance(e, str)]
    lines += ["}", ""]
    return "\n".join(lines)


def prepare(folder: Path) -> dict:
    """Checks the source folder and writes its generated declarations and schemas; returns the manifest."""
    missing = [f for f in GRADLE_FILES if not (folder / f).is_file()]
    if missing:
        raise DlcError(f"{folder} has no {' or '.join(missing)}; 'dlc.py new' writes both")
    if not (folder / "src").is_dir():
        raise DlcError(f"{folder} has no src/ folder with the add-on's Kotlin")
    try:
        manifest = json.loads((folder / MANIFEST_FILE).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise DlcError(f"{folder / MANIFEST_FILE}: {e}")
    if not isinstance(manifest, dict):
        raise DlcError(f"{folder / MANIFEST_FILE} is not a JSON object")
    files = {GENERATED: declarations(folder, manifest)}
    files.update({f"{SCHEMA_FOLDER}/{name}": json.dumps(schema, indent=2, ensure_ascii=False) + "\n" for name, schema in schemas().items()})
    for rel, text in files.items():
        out = folder / rel
        if not out.is_file() or out.read_text(encoding="utf-8") != text:
            out.parent.mkdir(parents=True, exist_ok=True)
            out.write_text(text, encoding="utf-8", newline="\n")
    return manifest


def gradle(folder: Path, *tasks: str, continuous: bool = False) -> int:
    """Runs the add-on's Gradle build with the repository's wrapper; Gradle's own files stay under .droiddeck/."""
    wrapper = TOOLS.parents[1] / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not wrapper.is_file():
        raise DlcError(f"{wrapper} is missing; dlc.py builds through the repository's Gradle wrapper")
    state = folder.resolve() / ".droiddeck"
    command = [str(wrapper), "-p", str(folder.resolve()), "--project-cache-dir", str(state / "gradle"), "--console=plain", "--warn",
               f"-Pdroiddeck.python={sys.executable}", f"-Pkotlin.project.persistent.dir={state / 'kotlin'}", *tasks]
    if continuous:
        command.append("--continuous")
    try:
        return subprocess.run(command).returncode
    except KeyboardInterrupt:
        return 0


# Regular expression syntax Rhino 1.7.15 lacks, in the string literals of the compiled module. The engine refuses such
# a pattern when it is built; this finds it at build time, at the Kotlin line the source map names.
RHINO_REGEX = [
    (re.compile(r"\(\?<[=!]"), "lookbehind ((?<= and (?<!)"),
    (re.compile(r"\(\?<[A-Za-z_]|\\\\k<"), "named groups"),
    (re.compile(r"\\\\[pP]\{"), "Unicode property escapes (\\p{…})"),
    (re.compile(r"\\\\u\{"), "code point escapes (\\u{…})"),
]
BASE64 = {c: i for i, c in enumerate("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/")}


def vlq(segment: str) -> list[int]:
    values, value, shift = [], 0, 0
    for c in segment:
        digit = BASE64[c]
        value += (digit & 31) << shift
        if digit & 32:
            shift += 5
        else:
            values.append(-(value >> 1) if value & 1 else value >> 1)
            value, shift = 0, 0
    return values


def source_lines(map_path: Path) -> list[list[tuple[int, str, int]]]:
    """For each compiled line, its mapped segments as (column, source, 1-based source line)."""
    data = json.loads(map_path.read_text(encoding="utf-8"))
    sources = data.get("sources") or []
    out, source, line = [], 0, 0
    for group in (data.get("mappings") or "").split(";"):
        column, segments = 0, []
        for segment in group.split(","):
            if not segment:
                continue
            fields = vlq(segment)
            column += fields[0]
            if len(fields) >= 4:
                source += fields[1]
                line += fields[2]
                segments.append((column, sources[source] if 0 <= source < len(sources) else "", line + 1))
        out.append(segments)
    return out


def rhino_problems(module: Path) -> list[str]:
    """Patterns in the add-on's own code that the engine cannot run, as `src/<file>:<line>: …`."""
    map_path = module.with_name(module.name + ".map")
    mapped = source_lines(map_path) if map_path.is_file() else []
    problems = []
    for n, text in enumerate(module.read_text(encoding="utf-8", errors="replace").splitlines()):
        for pattern, what in RHINO_REGEX:
            for match in pattern.finditer(text):
                segments = [s for s in (mapped[n] if n < len(mapped) else []) if s[0] <= match.start()]
                if not segments or not segments[-1][1].startswith("../src/"):
                    continue
                problems.append(f"{segments[-1][1][3:]}:{segments[-1][2]}: DroidDeck's script engine does not support {what} in regular expressions")
    return sorted(set(problems))


def build(folder: Path, watch: bool = False):
    """Compiles src/ into scripts/main.js and its source map, once or on every change."""
    manifest = prepare(folder)
    if gradle(folder, "addonScripts", continuous=watch) != 0:
        raise DlcError(f"{folder}: the build failed")
    if watch:
        return
    entry = manifest.get("entryPoint")
    if isinstance(entry, str) and not (folder / entry).is_file():
        raise DlcError(f"{folder}: the build wrote no {entry}; the manifest's entryPoint is normally scripts/main.js")
    problems = rhino_problems(folder / SCRIPTS / "main.js")
    if problems:
        raise DlcError("\n".join(problems))


def run_tests(folder: Path) -> int:
    """Compiles src/ and tests/ together and runs every @Test of tests/ in Node, each with a fresh in-memory `app`."""
    prepare(folder)
    if not any((folder / "tests").rglob("*.kt")):
        raise DlcError(f"{folder} has no tests/*.kt")
    return gradle(folder, "addonTest")


# JSON schemas for editors


SCHEMA_DRAFT = "https://json-schema.org/draft/2020-12/schema"


def _anchored(pattern: re.Pattern) -> str:
    return f"^(?:{pattern.pattern})$"


def schemas() -> dict[str, dict]:
    """JSON schemas of the files an add-on holds, from the rules above. Editors use them; validate stays the check."""
    path = {"type": "string", "maxLength": 200, "pattern": f"^{SEGMENT.pattern}(/{SEGMENT.pattern}){{0,7}}$"}
    json_path = {**path, "pattern": path["pattern"][:-1] + r"\.json$"}
    text = {"type": "string", "description": "Text, or @locale:key"}
    version = {"type": "string", "pattern": _anchored(VERSION)}
    number = {"type": "number"}
    expression = {"description": "A literal, or a string holding an expression such as state.count > 0"}
    binding = {"type": "string", "pattern": rf"^(state|settings)(\.{NAME.pattern})+$"}
    name = {"type": "string", "pattern": _anchored(NAME)}
    args = {"type": "object", "propertyNames": {"pattern": _anchored(NAME)}}
    action = {"anyOf": [
        {**name, "description": "An export of the entry module"},
        {"type": "array", "items": {"$ref": "#/$defs/action"}},
        {"type": "object", "properties": {"call": name, "args": args}, "required": ["call"], "additionalProperties": False},
        {"type": "object", "properties": {"navigate": json_path, "params": args}, "required": ["navigate"], "additionalProperties": False},
        {"type": "object", "properties": {"back": {"const": True}}, "required": ["back"], "additionalProperties": False},
        {"type": "object", "properties": {"set": binding, "value": expression}, "required": ["set"], "additionalProperties": False},
        {"type": "object", "properties": {"toggle": binding}, "required": ["toggle"], "additionalProperties": False},
        {"type": "object", "properties": {"open": {"type": "string", "minLength": 1, "maxLength": 200}}, "required": ["open"], "additionalProperties": False},
    ]}
    sides = {"type": "object", "properties": {k: number for k in ("horizontal", "vertical", "start", "top", "end", "bottom")}, "additionalProperties": False}
    kinds = {
        "text": {"anyOf": [text, {"type": ["number", "boolean"]}]},
        "binding": binding,
        "action": {"$ref": "#/$defs/action"},
        "number": number,
        "value": expression,
        "padding": {"anyOf": [number, sides]},
        "button": {"type": "object", "properties": {"text": text, "onClick": {"$ref": "#/$defs/action"}}, "required": ["text"], "additionalProperties": False},
        "rules": {"type": "object", "properties": {"required": {"type": "boolean"}, "minLength": number, "maxLength": number,
                                                    "pattern": {"type": "string", "maxLength": 200}, "min": number, "max": number,
                                                    "message": text}, "additionalProperties": False},
        "asset": {"type": "string", "description": "@asset:path, or an expression"},
        **{k: {"enum": sorted(v)} for k, v in CHOICES.items()},
    }
    nodes = {}
    for kind, (container, required, props) in SPECS.items():
        properties = {"type": {"const": kind}, "id": {"type": "string", "pattern": _anchored(NODE_ID)}}
        properties.update({k: kinds[v] for k, v in {**COMMON, **props}.items()})
        if container:
            properties["children"] = {"type": "array", "items": {"$ref": "#/$defs/node"}}
        if kind in LISTS:
            properties["item"] = {"$ref": "#/$defs/node"}
            properties["empty"] = {"$ref": "#/$defs/node"}
        nodes[kind] = {"type": "object", "properties": properties,
                       "required": ["type"] + sorted(required) + (["item"] if kind in LISTS else []),
                       "additionalProperties": False}
    screen = {
        "$schema": SCHEMA_DRAFT, "title": "DroidDeck add-on screen", "$ref": "#/$defs/node",
        "$defs": {"node": {"anyOf": [{"$ref": f"#/$defs/{k}"} for k in SPECS]}, "action": action, **nodes},
    }
    setting = {
        "type": "object",
        "properties": {"key": {"type": "string", "pattern": _anchored(KEY)}, "type": {"enum": sorted(SETTING_TYPES)}, "title": text,
                       "summary": text, "default": {"type": ["string", "number", "boolean"]},
                       "options": {"type": "array", "items": {"type": "object", "properties": {"value": {"type": ["string", "number"]}, "label": text},
                                                              "required": ["value", "label"], "additionalProperties": False}},
                       "min": number, "max": number},
        "required": ["key", "type", "title"], "additionalProperties": False,
    }
    navigation = {
        "type": "object",
        "properties": {"id": {"type": "string", "pattern": _anchored(KEY)}, "title": text, "icon": {"type": "string", "description": "A Material icon name"},
                       "screen": json_path, "placement": {"enum": sorted(PLACEMENTS)}, "after": {"type": "string", "description": "The route of the tab it follows"}},
        "required": ["id", "title", "screen"], "additionalProperties": False,
    }
    dependency = {"anyOf": [
        {"type": "string", "description": "id or id@range, such as com.example.base@^1.2.0"},
        {"type": "object", "properties": {"id": {"type": "string", "pattern": _anchored(ID)}, "version": {"type": "string"}, "optional": {"type": "boolean"}},
         "required": ["id"], "additionalProperties": False},
    ]}
    manifest_props = {
        "$schema": {"type": "string"},
        "id": {"type": "string", "minLength": 2, "maxLength": 64, "pattern": _anchored(ID)},
        "name": {**text, "minLength": 1, "maxLength": 80},
        "description": {**text, "maxLength": 500},
        "version": version,
        "author": {"type": "string", "maxLength": 80},
        "apiVersion": {"enum": sorted(API_VERSIONS)},
        "minAppVersion": version,
        "entryPoint": {**path, "pattern": rf"^{SCRIPTS}.*\.js$", "description": "The compiled entry module, such as scripts/main.js"},
        "icon": path,
        "permissions": {"type": "array", "uniqueItems": True, "items": {"enum": sorted(PERMISSIONS)}},
        "dependencies": {"type": "array", "items": dependency},
        "enabledByDefault": {"type": "boolean"},
        "network": {"type": "object", "properties": {"hosts": {"type": "array", "items": {"type": "string", "pattern": _anchored(HOST)}}},
                    "additionalProperties": False},
        "exports": {"type": "array", "items": name},
        "events": {"type": "array", "items": {"type": "string", "pattern": _anchored(EVENT)}},
        "settings": {"type": "array", "items": setting},
        "navigation": {"type": "array", "items": navigation},
        "defaultLocale": {"type": "string", "pattern": _anchored(LOCALE)},
        "storage": json_path,
        "settingsScreen": json_path,
        "gameActions": name,
        "programs": {"type": "array", "uniqueItems": True, "items": {"type": "string", "pattern": _anchored(PROGRAM)},
                     "description": "Native programs shipped as bin/<abi>/<name>; needs process.native"},
    }
    assert set(manifest_props) == TOP
    manifest = {"$schema": SCHEMA_DRAFT, "title": "DroidDeck add-on manifest", "type": "object", "properties": manifest_props,
                "required": ["id", "name", "version", "apiVersion", "entryPoint"], "additionalProperties": False}
    table_name = {"type": "string", "pattern": _anchored(TABLE_NAME)}
    columns = {"type": "array", "items": table_name}
    step = {"anyOf": [
        {"type": "object", "properties": {"createTable": table_name}, "required": ["createTable"], "additionalProperties": False},
        {"type": "object", "properties": {"dropTable": table_name}, "required": ["dropTable"], "additionalProperties": False},
        {"type": "object", "properties": {"addColumn": {"type": "object", "properties": {"table": table_name, "column": table_name,
                                                                                       "type": {"enum": sorted(COLUMN_TYPES)}, "default": {}},
                                                        "required": ["table", "column", "type"], "additionalProperties": False}},
         "required": ["addColumn"], "additionalProperties": False},
        *({"type": "object", "properties": {k: {"type": "object", "properties": {"table": table_name, "columns": columns},
                                                "required": ["table", "columns"], "additionalProperties": False}},
           "required": [k], "additionalProperties": False} for k in ("addIndex", "dropIndex")),
    ]}
    assert len(step["anyOf"]) == len(MIGRATION_STEPS)
    storage = {
        "$schema": SCHEMA_DRAFT, "title": "DroidDeck add-on storage schema", "type": "object",
        "properties": {
            "$schema": {"type": "string"},
            "version": {"type": "integer", "minimum": 1, "maximum": 100000},
            "tables": {"type": "object", "maxProperties": 64, "propertyNames": table_name, "additionalProperties": {
                "type": "object", "properties": {
                    "columns": {"type": "object", "propertyNames": {**table_name, "not": {"const": "id"}},
                                "additionalProperties": {"enum": sorted(COLUMN_TYPES)}},
                    "indexes": {"type": "array", "items": {"type": "array", "items": {"type": "string"}}},
                }, "additionalProperties": False}},
            "migrations": {"type": "array", "items": {"type": "object", "properties": {
                "version": {"type": "integer", "minimum": 2}, "steps": {"type": "array", "items": step}},
                "required": ["version", "steps"], "additionalProperties": False}},
        },
        "required": ["version", "tables"], "additionalProperties": False,
    }
    locale = {"$schema": SCHEMA_DRAFT, "title": "DroidDeck add-on translations", "type": "object", "maxProperties": 5000,
              "description": "key: text. {1}, {2}, … take arguments; key.one and key.other pick by the first number.",
              "additionalProperties": {"type": "string"}}
    return {"manifest.schema.json": manifest, "screen.schema.json": screen, "storage.schema.json": storage, "locale.schema.json": locale}


def cmd_schemas(args) -> int:
    folder = Path(args.folder)
    folder.mkdir(parents=True, exist_ok=True)
    for file, schema in schemas().items():
        (folder / file).write_text(json.dumps(schema, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    print(f"{folder}: {', '.join(schemas())}")
    return 0


# Writing packages


def signature_json(files: dict[str, str], key: Key | None) -> bytes:
    doc = {"format": 1, "files": dict(sorted(files.items()))}
    if key is not None:
        doc["signer"] = {"publicKey": key.public}
        doc["signature"] = sign(key.private, payload(files))
    return json.dumps(doc, indent=2, ensure_ascii=False).encode() + b"\n"


def write_dlc(out: Path, files: dict[str, bytes], key: Key | None):
    sig = signature_json({p: sha256(b) for p, b in files.items()}, key)
    entries = dict(files)
    entries[SIGNATURE_FILE] = sig
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, entries[name])
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(buffer.getvalue())


def report(errors: list[str], warnings: list[str]) -> bool:
    for w in warnings:
        print(f"warning: {w}")
    for e in errors:
        print(f"error: {e}", file=sys.stderr)
    return not errors


def cmd_validate(args) -> int:
    pkg = read(Path(args.path))
    errors, warnings, _ = validate(pkg, load_trust(Path(args.trust) if args.trust else None))
    if report(errors, warnings):
        print(f"{args.path}: ok")
        return 0
    return 1


def cmd_build(args) -> int:
    folder = Path(args.folder)
    build(folder, watch=args.watch)
    if not args.watch:
        size = (folder / SCRIPTS / "main.js").stat().st_size
        print(f"{folder}: built {SCRIPTS}main.js ({size // 1024} KiB)")
    return 0


def cmd_generate(args) -> int:
    prepare(Path(args.folder))
    return 0


def cmd_test(args) -> int:
    return run_tests(Path(args.folder))


def cmd_pack(args) -> int:
    folder = Path(args.folder)
    if (folder / "build.gradle.kts").is_file():
        build(folder)
    pkg = read_folder(folder)
    errors, warnings, _ = validate(pkg)
    warnings = [w for w in warnings if not w.startswith("the package is unsigned")]
    if not report(errors, warnings):
        return 1
    manifest = json.loads(pkg.text(MANIFEST_FILE))
    out = Path(args.output) if args.output else folder.parent / f"{manifest['id']}-{manifest['version']}.dlc"
    key = Key.load(Path(args.key)) if args.key else None
    write_dlc(out, pkg.files, key)
    print(f"{out}: {len(pkg.files)} files, {'signed by ' + key_id(key.public)[:16] if key else 'unsigned'}")
    return 0


def cmd_sign(args) -> int:
    path = Path(args.dlc)
    pkg = read_dlc(path)
    problems = list(pkg.problems)
    if pkg.signature is not None:
        problems += [p for p in check_signature(pkg)[0] if p != "the signature is invalid"]
    if not report(problems, []):
        return 1
    key = Key.load(Path(args.key))
    out = Path(args.output) if args.output else path
    write_dlc(out, pkg.files, key)
    print(f"{out}: signed by {key_id(key.public)[:16]}")
    return 0


def cmd_keygen(args) -> int:
    path = Path(args.key)
    if path.exists():
        print(f"error: {path} exists; it may be a key you still need", file=sys.stderr)
        return 1
    d = secrets.randbelow(N - 1) + 1
    public = encode_public(_mul(d, G))
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump({"name": args.name or "", "curve": "P-256", "privateKey": f"{d:064x}", "publicKey": public}, f, indent=2)
        f.write("\n")
    print(f"{path}: key {key_id(public)[:16]}; keep this file secret.")
    print("Add this entry to a trust store (assets/addons/trusted-keys.json, or addons/trusted-keys.json in this repository):")
    print(json.dumps({"name": args.name or "", "publicKey": public, "privileged": False}, indent=2))
    return 0


def cmd_inspect(args) -> int:
    path = Path(args.dlc)
    pkg = read(path)
    errors, warnings, sig = validate(pkg, load_trust(Path(args.trust) if args.trust else None))
    manifest = {}
    try:
        manifest = json.loads(pkg.text(MANIFEST_FILE) or "{}")
    except ValueError:
        pass
    tables, _ = locales(pkg)
    table = tables.get(manifest.get("defaultLocale", "en"), {})

    def text(value):
        return table.get(value[len("@locale:"):], value) if isinstance(value, str) and value.startswith("@locale:") else value

    print(f"{manifest.get('id', '?')} {manifest.get('version', '?')}: {text(manifest.get('name', ''))}")
    if manifest.get("description"):
        print(f"  {text(manifest['description'])}")
    if manifest.get("author"):
        print(f"  author: {manifest['author']}")
    print(f"  api {manifest.get('apiVersion', '?')}, app {manifest.get('minAppVersion', 'any')} or newer")
    for p in manifest.get("permissions") or []:
        print(f"  permission {p} ({PERMISSIONS.get(p, 'unknown')})")
    for n in manifest.get("navigation") or []:
        print(f"  tab {n.get('id')} \"{text(n.get('title'))}\": {n.get('screen')} ({n.get('placement', 'more')})")
    if sig["signed"]:
        trusted = {True: ", trusted" + (" and privileged" if sig.get("privileged") else ""), False: ", not in the trust store", None: ""}[sig["trusted"]]
        print(f"  signed by {sig['keyId']}{trusted}")
    else:
        print("  unsigned")
    for name in sorted(pkg.files):
        print(f"  {len(pkg.files[name]):>10}  {name}")
    report(errors, warnings)
    return 1 if errors else 0


INDEX_FORMAT = 1
MAX_RELEASES = 50
CATEGORY = re.compile(r"[a-z0-9][a-z0-9-]{0,31}")


def localized(value, tables: dict[str, dict]):
    """A manifest text as the index carries it: plain text, or one text per language for an @locale: key."""
    if not (isinstance(value, str) and value.startswith("@locale:")):
        return value
    key = value[len("@locale:"):]
    texts = {lang: t[key] for lang, t in sorted(tables.items()) if isinstance(t.get(key), str)}
    return texts or value


def cmd_index(args) -> int:
    """Adds releases to a repository's index.json, which the app reads from the https address the user adds."""
    path = Path(args.index)
    try:
        index = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {"format": INDEX_FORMAT, "addons": []}
    except ValueError as e:
        raise DlcError(f"{path} is not JSON: {e}")
    if not isinstance(index, dict) or index.get("format") != INDEX_FORMAT or not isinstance(index.get("addons"), list):
        raise DlcError(f"{path} is not a repository index of format {INDEX_FORMAT}")
    if args.name:
        index["name"] = args.name
    bad = [c for c in args.category or [] if not CATEGORY.fullmatch(c)]
    if bad:
        raise DlcError(f"categories are lowercase letters, digits and '-': {', '.join(bad)}")
    if args.url_prefix and not args.url_prefix.startswith("https://"):
        raise DlcError("--url-prefix must start with https://")
    listings = {a.get("id"): a for a in index["addons"] if isinstance(a, dict)}
    for dlc in args.dlc:
        file = Path(dlc)
        pkg = read_dlc(file)
        errors, warnings, sig = validate(pkg, load_trust(Path(args.trust) if args.trust else None))
        if not report(errors, warnings):
            return 1
        manifest = json.loads(pkg.text(MANIFEST_FILE))
        tables, _ = locales(pkg)
        if args.url_prefix:
            url = args.url_prefix.rstrip("/") + "/" + file.name
        else:
            url = Path(os.path.relpath(file.resolve(), path.resolve().parent)).as_posix()
            if url.startswith("../"):
                raise DlcError(f"{file} is not under the index's folder; pass --url-prefix")
        data = file.read_bytes()
        release = {"version": manifest["version"], "url": url, "sha256": sha256(data), "size": len(data), "apiVersion": manifest["apiVersion"]}
        if manifest.get("minAppVersion"):
            release["minAppVersion"] = manifest["minAppVersion"]
        if sig["signed"]:
            release["signer"] = sig["keyId"]
        if args.changelog:
            release["changelog"] = args.changelog
        listing = listings.setdefault(manifest["id"], {"id": manifest["id"], "releases": []})
        releases = [r for r in listing.get("releases") or [] if isinstance(r, dict) and parse_version(str(r.get("version"))) != parse_version(manifest["version"])]
        releases.append(release)
        releases.sort(key=lambda r: parse_version(str(r.get("version"))) or (), reverse=True)
        listing["releases"] = releases[:MAX_RELEASES]
        if releases[0] is release:
            listing["name"] = localized(manifest["name"], tables)
            if manifest.get("description"):
                listing["description"] = localized(manifest["description"], tables)
            if manifest.get("author"):
                listing["author"] = manifest["author"]
        if args.category:
            listing["categories"] = sorted(set(args.category))
        print(f"{path}: {manifest['id']} {manifest['version']} at {url}")
    order = ["id", "name", "description", "author", "categories", "homepage", "releases"]
    addons = [{**{k: a[k] for k in order if k in a}, **a} for a in sorted(listings.values(), key=lambda a: str(a.get("id")))]
    index = {**{k: index[k] for k in ("format", "name") if k in index}, **index, "addons": addons}
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(index, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return 0


TEMPLATE = TOOLS / "template"


def cmd_new(args) -> int:
    folder = Path(args.folder)
    if not ID.fullmatch(args.id) or not 2 <= len(args.id) <= 64:
        print("error: the id must be 2–64 lowercase letters and digits, separated by '.', '_' or '-'", file=sys.stderr)
        return 1
    if folder.exists() and any(folder.iterdir()):
        print(f"error: {folder} is not empty", file=sys.stderr)
        return 1
    name = args.name or args.id.split(".")[-1].replace("-", " ").replace("_", " ").title()
    tab = re.sub(r"[^a-z0-9_]", "_", args.id)
    folder.mkdir(parents=True, exist_ok=True)
    inside = folder.resolve().is_relative_to(TOOLS.parents[1])
    tools = Path(os.path.relpath(TOOLS, folder.resolve())).as_posix() if inside else TOOLS.as_posix()
    values = {"{{id}}": args.id, "{{tab}}": tab, "{{name}}": name, "{{tools}}": tools}
    for src in sorted(TEMPLATE.rglob("*")):
        if src.is_dir() or src.name == "__pycache__" or any(part in (".droiddeck", ".gradle", ".kotlin", "scripts") for part in src.relative_to(TEMPLATE).parts):
            continue
        dst = folder / src.relative_to(TEMPLATE)
        dst.parent.mkdir(parents=True, exist_ok=True)
        if src.suffix in (".json", ".kt", ".kts", ".md") or src.name == ".gitignore":
            text = src.read_text(encoding="utf-8")
            for k, v in values.items():
                text = text.replace(k, v)
            dst.write_text(text, encoding="utf-8")
        else:
            shutil.copyfile(src, dst)
    try:
        build(folder)
    except DlcError as e:
        print(f"warning: {e}")
        print(f"{folder}: new add-on {args.id}. Build it with: dlc.py build {folder}")
        return 0
    errors, _, _ = validate(read_folder(folder))
    if not report(errors, []):
        return 1
    print(f"{folder}: new add-on {args.id}. Edit src/, then run: dlc.py build {folder} --watch")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("new", help="start an add-on from the template")
    p.add_argument("folder")
    p.add_argument("--id", required=True)
    p.add_argument("--name")
    p.set_defaults(run=cmd_new)
    p = sub.add_parser("build", help="compile an add-on's Kotlin into scripts/main.js")
    p.add_argument("folder")
    p.add_argument("--watch", action="store_true", help="recompile on every change until interrupted")
    p.set_defaults(run=cmd_build)
    p = sub.add_parser("test", help="run an add-on's Kotlin tests in Node")
    p.add_argument("folder")
    p.set_defaults(run=cmd_test)
    p = sub.add_parser("generate", help="write the Kotlin declarations and JSON schemas into .droiddeck/ (the build runs it)")
    p.add_argument("folder")
    p.set_defaults(run=cmd_generate)
    p = sub.add_parser("validate", help="check a folder or a .dlc")
    p.add_argument("path")
    p.add_argument("--trust", help="a trusted-keys.json to check the signer against")
    p.set_defaults(run=cmd_validate)
    p = sub.add_parser("pack", help="pack a folder into a .dlc")
    p.add_argument("folder")
    p.add_argument("-o", "--output")
    p.add_argument("--key", help="a key from 'keygen' to sign with")
    p.set_defaults(run=cmd_pack)
    p = sub.add_parser("sign", help="sign a .dlc")
    p.add_argument("dlc")
    p.add_argument("--key", required=True)
    p.add_argument("-o", "--output")
    p.set_defaults(run=cmd_sign)
    p = sub.add_parser("keygen", help="make a signing key")
    p.add_argument("key")
    p.add_argument("--name")
    p.set_defaults(run=cmd_keygen)
    p = sub.add_parser("inspect", help="show what a .dlc holds")
    p.add_argument("dlc")
    p.add_argument("--trust")
    p.set_defaults(run=cmd_inspect)
    p = sub.add_parser("index", help="add .dlc releases to a repository's index.json")
    p.add_argument("index", help="the index.json to create or update")
    p.add_argument("dlc", nargs="+")
    p.add_argument("--name", help="the repository's name")
    p.add_argument("--url-prefix", help="the https folder the packages are served from; default: relative to the index")
    p.add_argument("--changelog", help="what changed in these releases")
    p.add_argument("--category", action="append", help="a category of the add-ons; repeat for more")
    p.add_argument("--trust")
    p.set_defaults(run=cmd_index)
    p = sub.add_parser("schemas", help="write JSON schemas for editors")
    p.add_argument("folder")
    p.set_defaults(run=cmd_schemas)
    args = parser.parse_args(argv)
    try:
        return args.run(args)
    except DlcError as e:
        print(f"error: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
