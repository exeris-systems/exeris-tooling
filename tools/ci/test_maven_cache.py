"""Tests for the two scripts that decide what the Maven cache of a CI job holds."""

import subprocess
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent


def run(script, *arguments):
    return subprocess.run([str(HERE / script), *map(str, arguments)], capture_output=True, text=True)


def put(repository, directory, origins):
    """Writes a version directory; origins maps a file name to the repository id Maven recorded."""
    target = repository / directory
    target.mkdir(parents=True)
    for name in origins:
        (target / name).write_text(f"{directory}/{name}", encoding="utf-8")
    lines = ["#NOTE: This is a Maven Resolver internal implementation file"]
    lines += [f"{name}>{origin}=" for name, origin in origins.items()]
    (target / "_remote.repositories").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return target


class MavenCacheTest(unittest.TestCase):

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.repository = Path(temporary.name) / "repository"
        self.fixtures = Path(temporary.name) / "it-repo"


class PurgeTest(MavenCacheTest):

    def purge(self):
        result = run("purge-unreleased-exeris.sh", self.repository)
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout

    def test_a_version_from_central_is_kept(self):
        kept = put(self.repository, "eu/exeris/exeris-sdk-annotations/1.0.0", {"a.jar": "central", "a.pom": "central"})
        self.assertIn("kept 1 version directories from Central, purged 0", self.purge())
        self.assertTrue((kept / "a.jar").is_file())

    def test_an_installed_version_is_purged(self):
        installed = put(self.repository, "eu/exeris/exeris-kernel-spi/1.0.0", {"a.jar": "", "a.pom": ""})
        self.purge()
        self.assertFalse(installed.exists())

    def test_a_version_of_mixed_origins_is_purged(self):
        installed = put(self.repository, "eu/exeris/exeris-kernel-spi/1.0.0", {"a.jar": "", "a.pom": "central"})
        other = put(self.repository, "eu/exeris/exeris-sdk-root/1.0.0", {"a.jar": "central", "a.pom": "github"})
        self.purge()
        self.assertFalse(installed.exists())
        self.assertFalse(other.exists())

    def test_a_version_with_no_recorded_origin_is_purged(self):
        failed = self.repository / "eu/exeris/exeris-kernel-core/1.0.0"
        failed.mkdir(parents=True)
        (failed / "a.pom.lastUpdated").touch()
        empty = put(self.repository, "eu/exeris/exeris-sdk-root/1.0.0", {})
        self.purge()
        self.assertFalse(failed.exists())
        self.assertFalse(empty.exists())

    def test_other_artefacts_are_left_alone(self):
        other = put(self.repository, "org/example/exeris-kernel-spi/1.0.0", {"a.jar": ""})
        tooling = put(self.repository, "eu/exeris/exeris-processor/1.0.0", {"a.jar": ""})
        self.purge()
        self.assertTrue(other.exists())
        self.assertTrue(tooling.exists())

    def test_an_empty_repository_is_no_failure(self):
        self.assertIn("kept 0 version directories from Central, purged 0", self.purge())


class KeepTest(MavenCacheTest):

    def keep(self):
        result = run("keep-fixture-artefacts.sh", self.fixtures, self.repository)
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout

    def test_a_file_from_central_is_copied_with_its_origin(self):
        put(self.fixtures, "org/example/a/1", {"a.jar": "central"})
        self.assertIn("copied 1 files", self.keep())
        target = self.repository / "org/example/a/1"
        self.assertEqual("org/example/a/1/a.jar", (target / "a.jar").read_text(encoding="utf-8"))
        self.assertEqual("a.jar>central=\n", (target / "_remote.repositories").read_text(encoding="utf-8"))

    def test_a_file_from_elsewhere_is_not_copied(self):
        put(self.fixtures, "org/example/a/1", {"a.jar": "central", "a.pom": "local.central", "b.jar": ""})
        self.keep()
        target = self.repository / "org/example/a/1"
        self.assertTrue((target / "a.jar").is_file())
        self.assertFalse((target / "a.pom").exists())
        self.assertFalse((target / "b.jar").exists())

    def test_a_file_the_repository_holds_is_not_replaced(self):
        held = put(self.repository, "org/example/a/1", {"a.jar": ""})
        (held / "a.jar").write_text("held", encoding="utf-8")
        put(self.fixtures, "org/example/a/1", {"a.jar": "central"})
        self.assertIn("copied 0 files", self.keep())
        self.assertEqual("held", (held / "a.jar").read_text(encoding="utf-8"))
        self.assertNotIn("central", (held / "_remote.repositories").read_text(encoding="utf-8"))

    def test_a_second_run_copies_nothing(self):
        put(self.fixtures, "org/example/a/1", {"a.jar": "central"})
        self.keep()
        self.assertIn("copied 0 files", self.keep())

    def test_a_missing_fixture_repository_fails(self):
        self.assertNotEqual(0, run("keep-fixture-artefacts.sh", self.fixtures, self.repository).returncode)


if __name__ == "__main__":
    unittest.main()
