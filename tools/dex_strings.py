"""Read complete MUTF-8 string-table entries from a standard DEX file.

Keep entries as bytes: release checks compare ASCII command tokens exactly,
without mistaking class descriptors such as /contextmenu for /context.
"""
import struct


def read_dex_strings(data: bytes) -> frozenset[bytes]:
    if len(data) < 112 or data[:4] != b'dex\n' or data[7] != 0:
        raise ValueError('Invalid or truncated DEX header')
    file_size, header_size, endian = struct.unpack_from('<III', data, 32)
    if file_size != len(data) or header_size != 112 or endian != 0x12345678:
        raise ValueError('Unsupported DEX size, header or byte order')
    count, table_offset = struct.unpack_from('<II', data, 56)
    if count and (table_offset < header_size or table_offset + count * 4 > len(data)):
        raise ValueError('DEX string ID table is out of bounds')
    strings = set()
    for index in range(count):
        position = struct.unpack_from('<I', data, table_offset + index * 4)[0]
        if position < header_size or position >= len(data):
            raise ValueError('DEX string data offset is out of bounds')
        # string_data_item starts with its UTF-16 length encoded as ULEB128.
        for byte_index in range(5):
            if position >= len(data):
                raise ValueError('Truncated DEX string length')
            value = data[position]
            position += 1
            if byte_index == 4 and value > 0x0f:
                raise ValueError('Invalid DEX string length')
            if not value & 0x80:
                break
        else:
            raise ValueError('Invalid DEX string length')
        end = data.find(b'\x00', position)
        if end < 0:
            raise ValueError('Unterminated DEX string')
        strings.add(bytes(data[position:end]))
    return frozenset(strings)
