"""Exercise KeePass fixture replacement with real files and stubbed database operations."""

from contextlib import redirect_stderr, redirect_stdout
import io
from pathlib import Path
import runpy
import sys
import tempfile
import unittest
from unittest import mock

from scripts.keepass import create_test_db as generator


class GenerateDatabaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.output = Path(directory.name) / "fixture.kdbx"
        self.output.write_bytes(b"original")
        self.database = mock.Mock()
        self.database.save.side_effect = lambda: self.temp_path.write_bytes(b"generated")
        self.create_entries = mock.Mock()
        self.validate = mock.Mock()

    def generate(self, *, overwrite=True):
        def create_database(path, password):
            self.temp_path = Path(path)
            self.temp_path.write_bytes(b"empty database")
            return self.database

        preset = generator.PRESETS["10k-small-fields"]
        with mock.patch.multiple(
            generator,
            load_pykeepass=lambda: (mock.Mock(), create_database),
            create_entries=self.create_entries,
            validate_database=self.validate,
        ):
            generator.generate_database(
                output_path=self.output,
                password="test",
                preset=preset,
                seed=preset.default_seed,
                overwrite=overwrite,
            )

    def assert_only_fixture(self, contents):
        self.assertEqual(list(self.output.parent.iterdir()), [self.output])
        self.assertEqual(self.output.read_bytes(), contents)

    def test_interruption_removes_temporary_database(self):
        self.create_entries.side_effect = KeyboardInterrupt
        with self.assertRaises(KeyboardInterrupt):
            self.generate()
        self.assert_only_fixture(b"original")

    def test_interrupted_cli_exits_with_130(self):
        pykeepass = mock.Mock()
        pykeepass.create_database.side_effect = KeyboardInterrupt
        args = [
            generator.__file__, "--preset", "10k-small-fields",
            "--output", str(self.output), "--overwrite",
        ]
        with mock.patch.dict(sys.modules, pykeepass=pykeepass), mock.patch.object(sys, "argv", args):
            with self.assertRaises(SystemExit) as exit_error:
                runpy.run_path(generator.__file__, run_name="__main__")
        self.assertEqual(exit_error.exception.code, 130)
        self.assert_only_fixture(b"original")

    def test_interrupted_save_removes_pykeepass_temporary_file(self):
        def interrupt_save():
            self.temp_path.with_suffix(".tmp").write_bytes(b"partial save")
            raise KeyboardInterrupt

        self.database.save.side_effect = interrupt_save
        with self.assertRaises(KeyboardInterrupt):
            self.generate()
        self.assert_only_fixture(b"original")

    def test_failed_validation_preserves_original(self):
        self.validate.side_effect = ValueError("invalid database")
        with self.assertRaisesRegex(ValueError, "invalid database"):
            self.generate()
        self.assert_only_fixture(b"original")

    def test_failed_replace_preserves_original(self):
        with mock.patch.object(generator.os, "replace", side_effect=PermissionError):
            with self.assertRaises(PermissionError):
                self.generate()
        self.assert_only_fixture(b"original")

    def test_cleanup_failure_does_not_hide_interruption(self):
        self.create_entries.side_effect = KeyboardInterrupt
        stderr = io.StringIO()
        with mock.patch.object(generator.shutil, "rmtree", side_effect=PermissionError("busy")):
            with redirect_stderr(stderr), self.assertRaises(KeyboardInterrupt):
                self.generate()
        self.assertIn("busy", stderr.getvalue())
        self.assertEqual(self.output.read_bytes(), b"original")

    def test_closed_stderr_does_not_mask_the_original_error(self):
        self.validate.side_effect = ValueError("invalid database")
        stderr = io.StringIO()
        stderr.close()
        with mock.patch.object(generator.shutil, "rmtree", side_effect=PermissionError):
            with redirect_stderr(stderr), self.assertRaisesRegex(ValueError, "invalid database"):
                self.generate()

    def test_missing_stderr_does_not_send_cleanup_warnings_to_stdout(self):
        self.create_entries.side_effect = KeyboardInterrupt
        stdout = io.StringIO()
        with mock.patch.object(generator.shutil, "rmtree", side_effect=PermissionError):
            with redirect_stderr(None), redirect_stdout(stdout), self.assertRaises(KeyboardInterrupt):
                self.generate()
        self.assertEqual(stdout.getvalue(), "")

    def test_overwrite_publishes_only_after_validation(self):
        def validate(path, **kwargs):
            self.assertTrue(path.is_relative_to(self.output.parent))
            self.assertEqual(path.read_bytes(), b"generated")
            self.assertEqual(self.output.read_bytes(), b"original")

        self.validate.side_effect = validate
        self.generate()
        self.validate.assert_called_once()
        self.assert_only_fixture(b"generated")

    def test_existing_output_requires_overwrite_before_allocation(self):
        with mock.patch.object(tempfile, "mkdtemp") as allocate:
            with self.assertRaises(FileExistsError):
                self.generate(overwrite=False)
        allocate.assert_not_called()
        self.assert_only_fixture(b"original")


if __name__ == "__main__":
    unittest.main()
