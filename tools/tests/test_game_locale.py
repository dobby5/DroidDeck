import runpy
import subprocess
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
GAME_ENV = runpy.run_path(str(BIN / "droiddeck-game-env"))
INSTALLED = ["C", "C.utf8", "POSIX", "de_DE.utf8", "en_US.utf8", "pt_BR.utf8"]


class GameLocaleTest(unittest.TestCase):
    def locale(self, env, available=INSTALLED):
        env = dict(env)
        note = GAME_ENV["game_locale"](env, available)
        return env, note

    def test_an_installed_device_language_becomes_the_games_language(self):
        env, note = self.locale({"DD_GAME_LANG": "de_DE.UTF-8", "LANG": "C.UTF-8"})
        self.assertEqual("de_DE.UTF-8", env["LANG"])
        self.assertEqual("game language de_DE.UTF-8", note)
        env, _ = self.locale({"DD_GAME_LANG": "pt_BR.UTF-8"})
        self.assertEqual("pt_BR.UTF-8", env["LANG"])

    def test_a_language_the_guest_lacks_keeps_the_neutral_locale(self):
        env, note = self.locale({"DD_GAME_LANG": "ja_JP.UTF-8", "LANG": "C.UTF-8"})
        self.assertEqual("C.UTF-8", env["LANG"])
        self.assertIn("not installed", note)

    def test_the_players_own_locale_wins(self):
        for own in ({"LANG": "fr_FR.UTF-8"}, {"LC_ALL": "en_US.UTF-8"}):
            with self.subTest(own=own):
                env, note = self.locale(dict(own, DD_GAME_LANG="de_DE.UTF-8"))
                self.assertIsNone(note)
                self.assertEqual(own.get("LANG"), env.get("LANG"))

    def test_no_or_neutral_device_language_changes_nothing(self):
        for wanted in ("", "C.UTF-8", "POSIX"):
            with self.subTest(wanted=wanted):
                env, note = self.locale({"DD_GAME_LANG": wanted, "LANG": "C.UTF-8"})
                self.assertIsNone(note)
                self.assertEqual({"DD_GAME_LANG": wanted, "LANG": "C.UTF-8"}, env)

    def test_installed_locales_match_whatever_spelling_locale_prints(self):
        run = mock.Mock(return_value=mock.Mock(stdout="C.utf8\nde_DE.utf8\n\nen_US.UTF-8\n"))
        self.assertEqual(["C.utf8", "de_DE.utf8", "en_US.UTF-8"], GAME_ENV["installed_locales"](run))
        key = GAME_ENV["locale_key"]
        self.assertEqual(key("de_DE.UTF-8"), key("de_DE.utf8"))
        self.assertNotEqual(key("de_DE.UTF-8"), key("de_AT.utf8"))
        failing = mock.Mock(side_effect=subprocess.TimeoutExpired("locale", 5))
        self.assertEqual([], GAME_ENV["installed_locales"](failing))
        self.assertEqual([], GAME_ENV["installed_locales"](mock.Mock(side_effect=FileNotFoundError)))


if __name__ == "__main__":
    unittest.main()
