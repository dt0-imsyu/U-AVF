"""Host-only archive and input-safety tests; no VM tools are invoked."""
import importlib.util
from pathlib import Path
import tempfile
import struct
import unittest

SPEC = importlib.util.spec_from_file_location("compat125_builder", Path(__file__).with_name("build.py"))
builder = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(builder)


class BuilderTests(unittest.TestCase):
    @staticmethod
    def elf(kind=1):
        data = bytearray(120)
        data[:7] = b"\x7fELF\x02\x01\x01"
        struct.pack_into("<HH", data, 16, 2, 183)
        struct.pack_into("<Q", data, 32, 64)
        struct.pack_into("<HH", data, 54, 56, 1)
        struct.pack_into("<IIQQQQQQ", data, 64, kind, 5, 0, 0x400000, 0, 120, 120, 4096)
        return bytes(data)

    def test_static_linux_elf(self):
        self.assertEqual(builder.validate_init(self.elf())["linkage"], "static")

    def test_dynamic_elf_rejected(self):
        for kind in (2, 3):
            with self.assertRaisesRegex(ValueError, "static"):
                builder.validate_init(self.elf(kind))

    def test_ndk_elf_rejected(self):
        with self.assertRaisesRegex(ValueError, "Android"):
            builder.validate_init(self.elf() + b".note.android.ident\0")

    def test_truncated_elf_rejected(self):
        with self.assertRaisesRegex(ValueError, "headers"):
            builder.validate_init(self.elf()[:90])

    def test_non_arm64_elf_rejected(self):
        data = bytearray(self.elf())
        struct.pack_into("<H", data, 18, 62)
        with self.assertRaisesRegex(ValueError, "ARM64"):
            builder.validate_init(data)

    def test_archive_roundtrip(self):
        data = builder.record("dev", directory=True) + builder.record("init", b"sample")
        data += builder.record("TRAILER!!!")
        self.assertEqual([(n, c) for n, m, c in builder.records(data)], [("dev", b""), ("init", b"sample")])

    def test_bad_archive_rejected(self):
        with self.assertRaises(ValueError):
            list(builder.records(b"garbage"))

    def test_archive_requires_trailer(self):
        with self.assertRaisesRegex(ValueError, "trailer"):
            list(builder.records(builder.record("init", b"sample")))

    def test_truncated_archive_rejected(self):
        with self.assertRaisesRegex(ValueError, "Truncated"):
            list(builder.records(builder.record("init", b"sample")[:-5]))

    def test_traversal_archive_rejected(self):
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            list(builder.records(builder.record("../init")))

    def test_witness_gap(self):
        # Only the GPT header/table are needed; last usable LBA bounds the gap.
        disk = bytearray(2048)
        disk[512:520] = b"EFI PART"
        struct.pack_into("<Q", disk, 512 + 48, 262110)
        struct.pack_into("<QII", disk, 512 + 72, 2, 1, 128)
        disk[1024:1040] = bytes([1]) * 16
        struct.pack_into("<QQ", disk, 1024 + 32, 2048, 258000)
        builder.validate_witness_gap(disk)
        struct.pack_into("<Q", disk, 1024 + 40, 262000)
        with self.assertRaisesRegex(ValueError, "overlaps"):
            builder.validate_witness_gap(disk)

    def test_repo_destination_forbidden(self):
        with self.assertRaisesRegex(ValueError, "outside"):
            builder.build(Path("unused"), Path("unused"), Path(__file__).parent / "forbidden")

    def test_invalid_init_does_not_create_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            init = root / "init"
            init.write_bytes(b"not ARM64")
            target = root / "candidate"
            with self.assertRaisesRegex(ValueError, "ARM64"):
                builder.build(Path("unused"), init, target)
            self.assertFalse(target.exists())


if __name__ == "__main__":
    unittest.main()
