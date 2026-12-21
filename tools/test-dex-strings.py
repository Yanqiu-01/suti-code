#!/usr/bin/env python3
"""Regression tests for exact APK command-string verification."""
import struct
import unittest
from dex_strings import read_dex_strings


def fixture(*entries):
    header = bytearray(112)
    header[:8] = b'dex\n039\x00'
    table = bytearray(4 * len(entries))
    payload = bytearray()
    for index, entry in enumerate(entries):
        struct.pack_into('<I', table, index * 4, len(header) + len(table) + len(payload))
        length = len(entry)
        while length >= 128:
            payload.append((length & 0x7f) | 0x80)
            length >>= 7
        payload.append(length)
        payload.extend(entry + b'\x00')
    data = header + table + payload
    struct.pack_into('<III', data, 32, len(data), 112, 0x12345678)
    struct.pack_into('<II', data, 56, len(entries), 112 if entries else 0)
    return data


class DexStringTableTest(unittest.TestCase):
    def test_class_descriptors_are_not_removed_commands(self):
        strings = read_dex_strings(fixture(
            b'Landroidx/activity/contextaware/ContextAware;',
            b'Landroidx/compose/foundation/contextmenu/ContextMenuColors;',
            b'Landroid/service/settings/preferences/SettingsPreferenceService;',
            b'/compact', b'/help'))
        self.assertNotIn(b'/context', strings)
        self.assertNotIn(b'/settings', strings)
        self.assertIn(b'/compact', strings)
        self.assertIn(b'/help', strings)

    def test_actual_removed_command_is_detected(self):
        for command in (b'/prompt', b'/context', b'/settings', b'/history',
                        b'/files', b'/changes', b'/browse'):
            with self.subTest(command=command):
                self.assertIn(command, read_dex_strings(fixture(command)))

    def test_multibyte_length_empty_and_duplicate_strings(self):
        value = b'x' * 200
        self.assertEqual(read_dex_strings(fixture(b'', value, value)), {b'', value})

    def test_empty_table(self):
        self.assertEqual(read_dex_strings(fixture()), frozenset())

    def test_invalid_header_and_file_size(self):
        for data in (b'', b'not a dex', fixture() + b'x'):
            with self.subTest(size=len(data)), self.assertRaises(ValueError):
                read_dex_strings(data)

    def test_out_of_bounds_table_and_string_offsets(self):
        for offset in (0, 10000):
            data = fixture(b'/context')
            struct.pack_into('<I', data, 60, offset)
            with self.assertRaises(ValueError):
                read_dex_strings(data)
            data = fixture(b'/context')
            struct.pack_into('<I', data, 112, offset)
            with self.assertRaises(ValueError):
                read_dex_strings(data)

    def test_unterminated_string(self):
        data = fixture(b'/context')
        data[-1] = ord('x')
        with self.assertRaises(ValueError):
            read_dex_strings(data)

    def test_invalid_or_truncated_uleb128(self):
        data = fixture(b'/context')
        data[116:121] = b'\xff' * 5
        with self.assertRaises(ValueError):
            read_dex_strings(data)
        data = fixture(b'')
        data[-2:] = b'\x80\x80'
        with self.assertRaises(ValueError):
            read_dex_strings(data)


if __name__ == '__main__':
    unittest.main(verbosity=2)
