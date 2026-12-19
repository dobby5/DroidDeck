import contextlib
import importlib.util
import io
import json
import re
import shutil
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "addon-engine/src/main/java/com/droiddeck/addons"

spec = importlib.util.spec_from_file_location("dlc", ROOT / "tools/addons/dlc.py")
dlc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dlc)

# The key from RFC 6979, A.2.5.
RFC_KEY = 0xC9AFA9D845BA75166B5C215767B1D6934E50C3DB36E89B127B8A622B120F6721
# FormatTest.signaturesFromTheDeveloperToolVerify checks the same signature with the JCA.
ENGINE_FILES = {"main.lua": b"return 1", "manifest.json": b"{}"}
ENGINE_PUBLIC = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEYP7UuiVanTHJYet0xjVtaMBJuJI7Yfps5mliLmDyn7Z5A/4QCLi8maQa6elWKLxk8vGyDC1+n1F3o8KU1EYimQ=="
ENGINE_SIGNATURE = "MEUCIEONWj5UnhVaUzK4vUacza7OEEF+2Fl2n2NShsXwVmJCAiEAlxNTyhaCZCY7uoF/MK3m0TCdVWMKxoVM1HLwvGFi3wo="


def run(*argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = dlc.main([str(a) for a in argv])
    return code, out.getvalue(), err.getvalue()


def kotlin(rel):
    return (ENGINE / rel).read_text(encoding="utf-8")


def call(text, start):
    """The argument list of the call that `start` opens, up to its closing parenthesis."""
    i = text.index(start) + len(start)
    depth, j = 1, i
    while depth:
        depth += {"(": 1, ")": -1}.get(text[j], 0)
        j += 1
    return text[i:j - 1]


def strings(text):
    return {s.replace("\\$", "$") for s in re.findall(r'"((?:\\.|[^"\\])*)"', text)}


def regex(text, name):
    m = re.search(rf'val {name} = Regex\((?:"""(.*?)"""|"((?:\\.|[^"\\])*)")\)', text)
    return m[1] if m[1] is not None else m[2].replace("\\\\", "\\")


class SignatureTest(unittest.TestCase):
    def test_rfc6979_vector(self):
        r, s = dlc.sign_raw(RFC_KEY, b"sample")
        self.assertEqual(r, 0xEFD48B2AACB6A8FD1140DD9CD45E81D69D2C877B56AAF991C34D0EA84EAF3716)
        self.assertEqual(s, 0xF7CB1C942D657C41D436C7A1B6E29F65F3E900DBB9AFF4064DC4AB2F843ACDA8)

    def test_the_engine_vector(self):
        public = dlc.encode_public(dlc._mul(RFC_KEY, dlc.G))
        files = {p: dlc.sha256(b) for p, b in ENGINE_FILES.items()}
        self.assertEqual(public, ENGINE_PUBLIC)
        self.assertEqual(dlc.sign(RFC_KEY, dlc.payload(files)), ENGINE_SIGNATURE)
        self.assertEqual(dlc.key_id(public), "5a7a78cca4a0f420d9bc62bb669c3c2759e39f723d3ae10dcbe0f0815a07ecd4")

    def test_verify_refuses_other_payloads_and_keys(self):
        files = {p: dlc.sha256(b) for p, b in ENGINE_FILES.items()}
        self.assertTrue(dlc.verify(dlc.payload(files), ENGINE_SIGNATURE, ENGINE_PUBLIC))
        self.assertFalse(dlc.verify(dlc.payload({**files, "main.lua": dlc.sha256(b"return 2")}), ENGINE_SIGNATURE, ENGINE_PUBLIC))
        other = dlc.encode_public(dlc._mul(RFC_KEY + 1, dlc.G))
        self.assertFalse(dlc.verify(dlc.payload(files), ENGINE_SIGNATURE, other))
        self.assertFalse(dlc.verify(dlc.payload(files), "not base64!", ENGINE_PUBLIC))

    def test_payload_is_sorted_lines(self):
        self.assertEqual(dlc.payload({"b": "2", "a": "1"}), b"1  a\n2  b\n")


class ToolTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)

    def new(self, addon_id="com.example.tool"):
        folder = self.tmp / "src"
        code, out, err = run("new", folder, "--id", addon_id)
        self.assertEqual(code, 0, err)
        return folder

    def test_new_pack_sign_validate_inspect(self):
        folder = self.new()
        self.assertEqual(json.loads((folder / "manifest.json").read_text(encoding="utf-8"))["navigation"][0]["id"], "com_example_tool")
        key = self.tmp / "keys/dev.json"
        self.assertEqual(run("keygen", key, "--name", "Test")[0], 0)
        self.assertEqual(run("keygen", key)[0], 1)
        public = json.loads(key.read_text(encoding="utf-8"))["publicKey"]
        trust = self.tmp / "trusted-keys.json"
        trust.write_text(json.dumps({"keys": [{"name": "Test", "publicKey": public, "privileged": False}]}), encoding="utf-8")

        signed = self.tmp / "signed.dlc"
        self.assertEqual(run("pack", folder, "-o", signed, "--key", key)[0], 0)
        code, out, err = run("validate", signed, "--trust", trust)
        self.assertEqual(code, 0, err)
        code, out, _ = run("inspect", signed, "--trust", trust)
        self.assertIn(f"signed by {dlc.key_id(public)}, trusted", out)
        self.assertIn("com.example.tool 0.1.0: Tool", out)

        again = self.tmp / "again.dlc"
        run("pack", folder, "-o", again, "--key", key)
        self.assertEqual(signed.read_bytes(), again.read_bytes())

        unsigned = self.tmp / "unsigned.dlc"
        self.assertEqual(run("pack", folder, "-o", unsigned)[0], 0)
        _, out, _ = run("validate", unsigned)
        self.assertIn("unsigned", out)
        self.assertEqual(run("sign", unsigned, "--key", key)[0], 0)
        self.assertEqual(run("validate", unsigned, "--trust", trust)[0], 0)

    def test_untrusted_and_tampered_packages_fail(self):
        folder = self.new()
        key = self.tmp / "dev.json"
        run("keygen", key)
        signed = self.tmp / "signed.dlc"
        run("pack", folder, "-o", signed, "--key", key)
        other = self.tmp / "other.json"
        run("keygen", other)
        trust = self.tmp / "trusted-keys.json"
        trust.write_text(json.dumps({"keys": [{"publicKey": json.loads(other.read_text(encoding="utf-8"))["publicKey"]}]}), encoding="utf-8")
        code, out, _ = run("validate", signed, "--trust", trust)
        self.assertEqual(code, 0)
        self.assertIn("not in the trust store", out)

        tampered = self.tmp / "tampered.dlc"
        with zipfile.ZipFile(signed) as src, zipfile.ZipFile(tampered, "w") as dst:
            for info in src.infolist():
                data = src.read(info)
                dst.writestr(info, b"os.exit()" if info.filename == "main.lua" else data)
        code, _, err = run("validate", tampered)
        self.assertEqual(code, 1)
        self.assertIn("main.lua", err)

    def test_archives_cannot_escape_or_bomb(self):
        for name in ("../evil.lua", "/abs.lua", "a/../b.lua", ".hidden", "a\\b.lua"):
            bad = self.tmp / "bad.dlc"
            with zipfile.ZipFile(bad, "w") as z:
                z.writestr("manifest.json", "{}")
                info = zipfile.ZipInfo("x")
                info.filename = name
                z.writestr(info, "x")
            self.assertTrue(any(name in p for p in dlc.read_dlc(bad).problems), name)
        dup = self.tmp / "dup.dlc"
        with zipfile.ZipFile(dup, "w") as z:
            z.writestr("Main.lua", "a")
            z.writestr("main.lua", "b")
        self.assertTrue(any("twice" in p for p in dlc.read_dlc(dup).problems))
        bomb = self.tmp / "bomb.dlc"
        with zipfile.ZipFile(bomb, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("big.txt", b"\0" * (1 << 20))
        self.assertTrue(any("compressed" in p for p in dlc.read_dlc(bomb).problems))

    def test_screen_and_manifest_problems_are_reported(self):
        folder = self.new()
        screen = folder / "ui/main.json"
        doc = json.loads(screen.read_text(encoding="utf-8"))
        doc["children"] += [{"type": "Marquee"}, {"type": "Text"}]
        screen.write_text(json.dumps(doc), encoding="utf-8")
        errors = "\n".join(dlc.validate(dlc.read_folder(folder))[0])
        self.assertIn("unknown node type 'Marquee'", errors)
        self.assertIn("Text: missing 'text'", errors)

        manifest = folder / "manifest.json"
        m = json.loads(manifest.read_text(encoding="utf-8"))
        m["permissions"] = ["root"]
        manifest.write_text(json.dumps(m), encoding="utf-8")
        self.assertEqual(dlc.validate(dlc.read_folder(folder))[0], ["unknown permission 'root'"])


class RepositoryTest(unittest.TestCase):
    def test_every_addon_in_the_repository_validates(self):
        folders = [f for f in sorted((ROOT / "addons").iterdir()) if (f / "manifest.json").is_file()]
        self.assertTrue(folders)
        for folder in folders:
            errors, _, _ = dlc.validate(dlc.read_folder(folder))
            self.assertEqual(errors, [], folder.name)

    def test_the_template_validates_once_filled_in(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, _, err = run("new", Path(tmp) / "a", "--id", "x.y")
            self.assertEqual(code, 0, err)


class EngineDriftTest(unittest.TestCase):
    """dlc.py repeats the engine's rules; these fail when one side changes alone."""

    def test_permissions(self):
        found = dict(re.findall(r'Permission\("([^"]+)", Level\.(\w+)', kotlin("format/Permissions.kt")))
        self.assertEqual({k: v.lower() for k, v in found.items()}, dlc.PERMISSIONS)

    def test_manifest_rules(self):
        text = kotlin("format/Manifest.kt")
        self.assertEqual(strings(call(text, "TOP = setOf(")), dlc.TOP)
        self.assertEqual(strings(call(text, "SETTING_TYPES = setOf(")), dlc.SETTING_TYPES)
        self.assertEqual(strings(call(text, "PLACEMENTS = setOf(")), dlc.PLACEMENTS)
        for name in ("ID", "KEY", "LUA_NAME", "EVENT", "HOST", "LOCALE", "SEGMENT"):
            self.assertEqual(regex(text, name), getattr(dlc, name).pattern, name)
        version = int(re.search(r"const val VERSION = (\d+)", text)[1])
        self.assertEqual(set(range(1, version + 1)), dlc.API_VERSIONS)

    def test_version_and_locale_patterns(self):
        self.assertEqual(regex(kotlin("format/Version.kt"), "PATTERN"), dlc.VERSION.pattern)
        self.assertEqual(regex(kotlin("locale/Locales.kt"), "NAME"), dlc.LOCALE_FILE.pattern)

    def test_archive_limits(self):
        text = call(kotlin("format/Archive.kt"), "class ArchiveLimits(")
        number = lambda name: eval(re.search(rf"val {name}: \w+ = ([^,\n]+)", text)[1].replace("L shl", "<<"))
        self.assertEqual(number("maxEntries"), dlc.MAX_ENTRIES)
        self.assertEqual(number("maxTotalBytes"), dlc.MAX_TOTAL)
        self.assertEqual(number("maxFileBytes"), dlc.MAX_FILE)
        self.assertEqual(number("maxRatio"), dlc.MAX_RATIO)

    def test_screen_specs(self):
        text = kotlin("ui/Screen.kt")
        body = call(text, "val SPECS: Map<String, Spec> = mapOf(")
        parts = re.split(r'"(\w+)" to spec\(', body)[1:]
        specs = {}
        for name, args in zip(parts[::2], parts[1::2]):
            m = re.match(r"\s*(true|false)\s*(?:,\s*(setOf\(([^)]*)\)|emptySet\(\)))?", args)
            props = {k: v.lower() for k, v in re.findall(r'"(\w+)" to Kind\.(\w+)', args)}
            specs[name] = (m[1] == "true", strings(m[3] or ""), props)
        self.assertEqual(specs, dlc.SPECS)
        common = {k: v.lower() for k, v in re.findall(r'"(\w+)" to Kind\.(\w+)', call(text, "COMMON = mapOf("))}
        self.assertEqual(common, dlc.COMMON)
        choices = {k.lower(): strings(v) for k, v in re.findall(r"Kind\.(\w+) to setOf\(([^)]*)\)", call(text, "CHOICES: Map<Kind, Set<String>> = mapOf("))}
        self.assertEqual(choices, dlc.CHOICES)
        self.assertEqual(strings(call(text, "STRUCTURE = setOf(")), dlc.STRUCTURE)
        self.assertEqual(int(re.search(r"const val MAX_NODES = (\d+)", text)[1]), dlc.MAX_NODES)
        self.assertEqual(int(re.search(r"const val MAX_DEPTH = (\d+)", text)[1]), dlc.MAX_DEPTH)
        self.assertEqual(regex(text, "ID"), dlc.NODE_ID.pattern)

    def test_storage_rules(self):
        text = kotlin("storage/SchemaDatabase.kt")
        self.assertEqual(strings(call(text, "TYPES = setOf(")), dlc.COLUMN_TYPES)
        self.assertEqual(strings(call(text, "STEPS = setOf(")), dlc.MIGRATION_STEPS)
        self.assertEqual(regex(text, "NAME"), dlc.TABLE_NAME.pattern)


if __name__ == "__main__":
    unittest.main()
