import contextlib
import importlib.util
import io
import json
import os
import re
import shutil
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "addon-engine/src/main/java/com/droiddeck/addons"
API = ROOT / "tools/addons/kotlin/api/src/com/droiddeck/addon"
JDK = shutil.which("java") is not None or bool(os.environ.get("JAVA_HOME"))
needs_jdk = unittest.skipUnless(JDK, "building add-ons needs a JDK")

spec = importlib.util.spec_from_file_location("dlc", ROOT / "tools/addons/dlc.py")
dlc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dlc)

# The key from RFC 6979, A.2.5.
RFC_KEY = 0xC9AFA9D845BA75166B5C215767B1D6934E50C3DB36E89B127B8A622B120F6721
# FormatTest.signaturesFromTheDeveloperToolVerify checks the same signature with the JCA.
ENGINE_FILES = {"scripts/main.js": b"exports.x = 1;", "manifest.json": b"{}"}
ENGINE_PUBLIC = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEYP7UuiVanTHJYet0xjVtaMBJuJI7Yfps5mliLmDyn7Z5A/4QCLi8maQa6elWKLxk8vGyDC1+n1F3o8KU1EYimQ=="
ENGINE_SIGNATURE = "MEUCIHg3TcW6lWM0U2nsYDycnkk/koLnzqBasTAgbEE5VGzyAiEAn9INte/VPZNasbpa27/+XNiksl12JjnV391uiKhTuWw="


def run(*argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = dlc.main([str(a) for a in argv])
    return code, out.getvalue(), err.getvalue()


def run_quiet(*argv):
    """As run, for commands whose child processes print: their output is captured too."""
    import subprocess
    r = subprocess.run([sys.executable, str(ROOT / "tools/addons/dlc.py"), *map(str, argv)], capture_output=True, text=True, encoding="utf-8", errors="replace")
    return r.returncode, r.stdout, r.stderr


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
        self.assertFalse(dlc.verify(dlc.payload({**files, "scripts/main.js": dlc.sha256(b"exports.x = 2;")}), ENGINE_SIGNATURE, ENGINE_PUBLIC))
        other = dlc.encode_public(dlc._mul(RFC_KEY + 1, dlc.G))
        self.assertFalse(dlc.verify(dlc.payload(files), ENGINE_SIGNATURE, other))
        self.assertFalse(dlc.verify(dlc.payload(files), "not base64!", ENGINE_PUBLIC))

    def test_payload_is_sorted_lines(self):
        self.assertEqual(dlc.payload({"b": "2", "a": "1"}), b"1  a\n2  b\n")


@needs_jdk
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
                dst.writestr(info, b"for (;;) {}" if info.filename == "scripts/main.js" else data)
        code, _, err = run("validate", tampered)
        self.assertEqual(code, 1)
        self.assertIn("scripts/main.js", err)

    def test_build_declares_the_manifest_in_kotlin(self):
        folder = self.new()
        manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
        manifest["settings"] = [{"key": "mode", "type": "choice", "title": "Mode", "default": "a",
                                 "options": [{"value": "a", "label": "A"}, {"value": "b", "label": "B"}]}]
        manifest["storage"] = "storage/schema.json"
        (folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (folder / "storage").mkdir()
        (folder / "storage/schema.json").write_text(json.dumps({"version": 1, "tables": {"items": {"columns": {"label": "text"}}}}), encoding="utf-8")
        (folder / "src/Extra.kt").write_text(
            "import com.droiddeck.addon.app\n\n"
            "@JsExport\n"
            "fun first(): String? {\n"
            "    val mode: String = app.settings.get(Settings.mode)\n"
            "    return app.db.query(Tables.items, orderBy = Tables.items.label).firstOrNull()?.label ?: mode\n"
            "}\n", encoding="utf-8")
        code, out, err = run_quiet("build", folder)
        self.assertEqual(code, 0, out + err)
        self.assertEqual(sorted(p.name for p in (folder / "scripts").iterdir()), ["main.js", "main.js.map"])
        self.assertIn("first", (folder / "scripts/main.js").read_text(encoding="utf-8"))
        self.assertTrue((folder / ".droiddeck/schemas/manifest.schema.json").is_file())
        generated = (folder / dlc.GENERATED).read_text(encoding="utf-8")
        self.assertIn('val mode = Setting<String>("mode")', generated)
        self.assertIn("external interface ItemsRow : Row {\n    var label: String?\n}", generated)

        (folder / "src/Extra.kt").write_text(
            "import com.droiddeck.addon.app\n\n@JsExport\nfun mode(): Int = app.settings.get(Settings.mode)\n", encoding="utf-8")
        code, out, err = run_quiet("build", folder)
        self.assertEqual(code, 1)
        self.assertIn("Extra.kt", out + err)

    def test_pack_leaves_out_the_sources(self):
        folder = self.new()
        for hidden in (".gradle/x", ".kotlin/y"):
            (folder / hidden).mkdir(parents=True)
        (folder / "tools").mkdir()
        (folder / "tools/build_index.py").write_text("print('index')\n", encoding="utf-8")
        out = self.tmp / "out.dlc"
        self.assertEqual(run_quiet("pack", folder, "-o", out)[0], 0)
        names = set(dlc.read_dlc(out).files)
        self.assertIn("scripts/main.js", names)
        self.assertIn("scripts/main.js.map", names)
        sources = {"src", "tests", "tools", "settings.gradle.kts", "build.gradle.kts", ".droiddeck", ".gitignore", ".gradle", ".kotlin"}
        self.assertFalse({n for n in names if n.split("/")[0] in sources})

    def test_tests_run_in_node(self):
        folder = self.new()
        code, out, err = run_quiet("test", folder)
        self.assertEqual(code, 0, out + err)
        broken = folder / "tests/BrokenTest.kt"
        broken.write_text(
            "import kotlin.test.Test\nimport kotlin.test.assertEquals\n\n"
            "class BrokenTest {\n    @Test\n    fun fails() = assertEquals(3, 1 + 1)\n}\n", encoding="utf-8")
        self.assertEqual(run_quiet("test", folder)[0], 1)
        broken.write_text(
            "import kotlin.test.Test\n\nclass BrokenTest {\n    @Test\n    fun typed() {\n        val n: Int = \"x\"\n    }\n}\n",
            encoding="utf-8")
        self.assertEqual(run_quiet("test", folder)[0], 1)

    def test_regular_expressions_rhino_lacks_are_reported_at_their_kotlin_line(self):
        scripts = self.tmp / "scripts"
        scripts.mkdir()
        module = scripts / "main.js"
        module.write_text(
            "var a = toRegex('(?<![0-9])1');\n"
            "var b = toRegex('(?<y>1)');\n"
            "var c = toRegex('\\\\p{L}');\n"
            "var d = toRegex('(?:1|2)');\n"
            "var e = toRegex('(?<=x)');\n", encoding="utf-8")
        (scripts / "main.js.map").write_text(json.dumps({
            "version": 3, "sources": ["../src/Main.kt", "../../kotlin/stdlib.kt"], "mappings": "AAAA;AACA;AACA;AACA;ACAA",
        }), encoding="utf-8")
        problems = dlc.rhino_problems(module)
        self.assertEqual(["src/Main.kt:1", "src/Main.kt:2", "src/Main.kt:3"], [p.rsplit(":", 1)[0] for p in problems])
        self.assertIn("lookbehind", problems[0])
        self.assertIn("named groups", problems[1])
        self.assertIn("Unicode property", problems[2])

    def test_game_actions_need_an_export_and_library_read(self):
        base = {"id": "com.example.a", "name": "A", "version": "1.0.0", "apiVersion": 1, "entryPoint": "scripts/main.js"}
        self.assertIn("gameActions must name a function listed under exports", dlc.check_manifest({**base, "gameActions": "actions"}))
        self.assertIn("gameActions needs the library.read permission", dlc.check_manifest({**base, "exports": ["actions"], "gameActions": "actions"}))
        self.assertEqual([], dlc.check_manifest({**base, "exports": ["actions"], "permissions": ["library.read"], "gameActions": "actions"}))

    def test_programs_need_process_native_and_live_under_bin(self):
        base = {"id": "com.example.a", "name": "A", "version": "1.0.0", "apiVersion": 1, "entryPoint": "scripts/main.js"}
        self.assertIn("programs needs the process.native permission", dlc.check_manifest({**base, "programs": ["tool"]}))
        self.assertIn("programs has an invalid name 'Tool'", dlc.check_manifest({**base, "permissions": ["process.native"], "programs": ["Tool"]}))
        self.assertEqual([], dlc.check_manifest({**base, "permissions": ["process.native"], "programs": ["tool"]}))

        folder = self.new()
        manifest = folder / "manifest.json"
        m = json.loads(manifest.read_text(encoding="utf-8"))
        manifest.write_text(json.dumps({**m, "permissions": ["process.native"], "programs": ["tool", "helper"]}), encoding="utf-8")
        (folder / "scripts").mkdir(exist_ok=True)
        (folder / "scripts/main.js").write_text("", encoding="utf-8")
        for rel in ("bin/arm64-v8a/tool", "bin/arm64-v8a/other", "bin/mips/tool"):
            (folder / rel).parent.mkdir(parents=True, exist_ok=True)
            (folder / rel).write_bytes(b"\x7fELF")
        errors, warnings, _ = dlc.validate(dlc.read_folder(folder))
        self.assertEqual(sorted(e for e in errors if "bin/" in e), [
            "'bin/arm64-v8a/other' is not bin/<abi>/<program> for a program manifest.json lists",
            "'bin/mips/tool' is not bin/<abi>/<program> for a program manifest.json lists",
        ])
        self.assertIn("the program 'helper' is in no bin/<abi>/ folder: app.process.start fails for it", warnings)

    def test_screen_and_manifest_problems_are_reported(self):
        folder = self.new()
        screen = folder / "ui/main.json"
        doc = json.loads(screen.read_text(encoding="utf-8"))
        doc["children"] += [{"type": "Marquee"}, {"type": "Text"}]
        screen.write_text(json.dumps(doc), encoding="utf-8")
        errors = "\n".join(dlc.validate(dlc.read_folder(folder))[0])
        self.assertIn("unknown node type 'Marquee'", errors)
        self.assertIn("Text: missing 'text'", errors)

        doc["children"] = [
            {"type": "Button", "text": "Hi ${count}", "onClick": {"set": "state.mode", "value": "open"}},
            {"type": "Button", "text": "${len(state.items)} ok", "enabled": "blink(1)", "onClick": {"set": "state.mode", "value": "'open'"}},
        ]
        screen.write_text(json.dumps(doc), encoding="utf-8")
        errors = dlc.validate(dlc.read_folder(folder))[0]
        self.assertEqual(sorted(e.split(": ", 1)[1].split(":")[0] for e in errors),
                         ["unknown function 'blink'", "unknown name 'count'", "unknown name 'open'"])
        doc["children"] = []
        screen.write_text(json.dumps(doc), encoding="utf-8")

        manifest = folder / "manifest.json"
        m = json.loads(manifest.read_text(encoding="utf-8"))
        m["permissions"] = ["root"]
        manifest.write_text(json.dumps(m), encoding="utf-8")
        self.assertEqual(dlc.validate(dlc.read_folder(folder))[0], ["unknown permission 'root'"])


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)

    def test_archives_cannot_escape_or_bomb(self):
        for name in ("../evil.js", "/abs.js", "a/../b.js", ".hidden", "a\\b.js"):
            bad = self.tmp / "bad.dlc"
            with zipfile.ZipFile(bad, "w") as z:
                z.writestr("manifest.json", "{}")
                info = zipfile.ZipInfo("x")
                info.filename = name
                z.writestr(info, "x")
            self.assertTrue(any(name in p for p in dlc.read_dlc(bad).problems), name)
        dup = self.tmp / "dup.dlc"
        with zipfile.ZipFile(dup, "w") as z:
            z.writestr("Main.js", "a")
            z.writestr("main.js", "b")
        self.assertTrue(any("twice" in p for p in dlc.read_dlc(dup).problems))
        bomb = self.tmp / "bomb.dlc"
        with zipfile.ZipFile(bomb, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("big.txt", b"\0" * (1 << 20))
        self.assertTrue(any("compressed" in p for p in dlc.read_dlc(bomb).problems))


@needs_jdk
class RepositoryTest(unittest.TestCase):
    def test_every_addon_in_the_repository_builds_and_validates(self):
        folders = [f for f in sorted((ROOT / "addons").iterdir()) if (f / "manifest.json").is_file()]
        self.assertTrue(folders)
        for folder in folders:
            code, out, err = run("build", folder)
            self.assertEqual(code, 0, out + err)
            errors, _, _ = dlc.validate(dlc.read_folder(folder))
            self.assertEqual(errors, [], folder.name)
            if (folder / "tests").is_dir():
                code, out, err = run_quiet("test", folder)
                self.assertEqual(code, 0, f"{folder.name}: {out}{err}")

    def test_the_template_validates_once_filled_in(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, _, err = run("new", Path(tmp) / "a", "--id", "x.y")
            self.assertEqual(code, 0, err)


class SchemaTest(unittest.TestCase):
    def test_the_published_schemas_are_current(self):
        for name, schema in dlc.schemas().items():
            published = json.loads((ROOT / "docs/addons/schemas" / name).read_text(encoding="utf-8"))
            self.assertEqual(published, schema, f"{name} is stale; run: python tools/addons/dlc.py schemas docs/addons/schemas")

    def test_schemas_cover_every_manifest_field_and_node(self):
        s = dlc.schemas()
        self.assertEqual(set(s["manifest.schema.json"]["properties"]), dlc.TOP)
        self.assertEqual(set(s["screen.schema.json"]["$defs"]) - {"node", "action"}, set(dlc.SPECS))
        for kind, (_, required, props) in dlc.SPECS.items():
            node = s["screen.schema.json"]["$defs"][kind]
            self.assertTrue(required <= set(node["required"]), kind)
            self.assertTrue(set(props) | set(dlc.COMMON) <= set(node["properties"]), kind)


class IndexTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)

    def package(self, version, name="@locale:name"):
        manifest = {"id": "com.example.hello", "name": name, "version": version, "apiVersion": 1,
                    "minAppVersion": "0.8.0", "entryPoint": "scripts/main.js", "defaultLocale": "en"}
        files = {"manifest.json": json.dumps(manifest).encode(), "scripts/main.js": b"exports.onEnable = function () {};",
                 "locales/en.json": b'{"name": "Hello"}', "locales/de.json": b'{"name": "Hallo"}'}
        out = self.tmp / "packs" / f"hello-{version}.dlc"
        dlc.write_dlc(out, files, None)
        return out

    def test_index_lists_releases_newest_first(self):
        index = self.tmp / "index.json"
        first = self.package("1.0.0")
        code, _, err = run("index", index, first, "--name", "Examples", "--category", "tools", "--changelog", "First")
        self.assertEqual(code, 0, err)
        newer = self.package("1.2.0", "Hello 2")
        older = self.package("1.1.0")
        self.assertEqual(run("index", index, newer, older)[0], 0)
        self.assertEqual(run("index", index, first)[0], 0)
        doc = json.loads(index.read_text(encoding="utf-8"))
        self.assertEqual((doc["format"], doc["name"]), (1, "Examples"))
        listing = doc["addons"][0]
        self.assertEqual(list(listing)[:2], ["id", "name"])
        self.assertEqual(listing["name"], "Hello 2")
        self.assertEqual(listing["categories"], ["tools"])
        self.assertEqual([r["version"] for r in listing["releases"]], ["1.2.0", "1.1.0", "1.0.0"])
        release = listing["releases"][2]
        self.assertEqual(release["url"], "packs/hello-1.0.0.dlc")
        self.assertEqual(release["sha256"], dlc.sha256(first.read_bytes()))
        self.assertEqual((release["size"], release["apiVersion"], release["minAppVersion"]), (first.stat().st_size, 1, "0.8.0"))
        self.assertNotIn("changelog", release)
        self.assertNotIn("signer", release)

        localized = self.package("1.3.0")
        run("index", index, localized)
        self.assertEqual(json.loads(index.read_text(encoding="utf-8"))["addons"][0]["name"], {"de": "Hallo", "en": "Hello"})

    def test_index_needs_https_and_packages_beside_it(self):
        pkg = self.package("1.0.0")
        self.assertEqual(run("index", self.tmp / "sub/index.json", pkg)[0], 1)
        self.assertEqual(run("index", self.tmp / "index.json", pkg, "--url-prefix", "http://x.example")[0], 1)
        self.assertEqual(run("index", self.tmp / "sub/index.json", pkg, "--url-prefix", "https://x.example/p/")[0], 0)
        url = json.loads((self.tmp / "sub/index.json").read_text(encoding="utf-8"))["addons"][0]["releases"][0]["url"]
        self.assertEqual(url, "https://x.example/p/hello-1.0.0.dlc")
        self.assertEqual(run("index", self.tmp / "index.json", pkg, "--category", "Bad")[0], 1)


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
        self.assertEqual(strings(call(text, "ABIS = setOf(")), dlc.ABIS)
        self.assertEqual(regex(text, "PROGRAM"), dlc.PROGRAM.pattern)
        self.assertIn("parts[1] in Manifest.ABIS && parts[2] in manifest.programs", kotlin("format/PackageVerifier.kt"))
        for name in ("ID", "KEY", "EVENT", "HOST", "LOCALE", "SEGMENT"):
            self.assertEqual(regex(text, name), getattr(dlc, name).pattern, name)
        self.assertEqual(regex(text, "EXPORT_NAME"), dlc.NAME.pattern)
        self.assertIn('startsWith("scripts/") && it.endsWith(".js")', text)
        self.assertEqual(dlc.SCRIPTS, "scripts/")
        version = int(re.search(r"const val VERSION = (\d+)", text)[1])
        self.assertEqual(set(range(1, version + 1)), dlc.API_VERSIONS)

    def test_repository_index(self):
        text = kotlin("store/Repository.kt")
        self.assertEqual(int(re.search(r"const val FORMAT = (\d+)", text)[1]), dlc.INDEX_FORMAT)
        self.assertEqual(int(re.search(r"const val MAX_RELEASES = (\d+)", text)[1]), dlc.MAX_RELEASES)
        self.assertEqual(regex(text, "CATEGORY"), dlc.CATEGORY.pattern)

    def test_source_folders(self):
        self.assertEqual(strings(call(kotlin("format/Archive.kt"), "SOURCE_ONLY = setOf(")), dlc.SOURCE_ONLY)

    def test_api_library(self):
        text = "".join(p.read_text(encoding="utf-8") for p in sorted(API.glob("*.kt")))
        named = set(re.findall(r"[Nn]eeds `([a-z.]+)`|`([a-z.]+)` (?:permission|too)", text))
        self.assertTrue(named)
        self.assertLessEqual({a or b for a, b in named}, set(dlc.PERMISSIONS))
        events = re.findall(r'const val \w+ = "([a-z]+\.[a-z]+)"', kotlin("events/EventBus.kt"))
        for event in events:
            self.assertIn(f"`{event}`", text)
        template = json.loads((ROOT / "tools/addons/template/manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(template["apiVersion"], max(dlc.API_VERSIONS))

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
        self.assertEqual(regex(text, "NAME"), dlc.NAME.pattern)
        expr = kotlin("ui/Expr.kt")
        self.assertEqual(strings(call(expr, "FUNCTIONS = setOf(")), dlc.EXPR_FUNCTIONS)
        self.assertEqual(strings(call(expr, "ROOTS = setOf(")), dlc.EXPR_ROOTS)

    def test_storage_rules(self):
        text = kotlin("storage/SchemaDatabase.kt")
        self.assertEqual(strings(call(text, "TYPES = setOf(")), dlc.COLUMN_TYPES)
        self.assertEqual(strings(call(text, "STEPS = setOf(")), dlc.MIGRATION_STEPS)
        self.assertEqual(regex(text, "NAME"), dlc.TABLE_NAME.pattern)


if __name__ == "__main__":
    unittest.main()
