"""Check segmented ESP32-S3 Arduino builds without connecting a board."""
import hashlib
from pathlib import Path
import struct


def check(size):
    directory = Path(__file__).resolve().parents[3] / 'build/MobiWeaveV2' / f'{size}M'
    prefix = 'MobiWeaveV2.ino'
    images = {
        0: (directory / (prefix + '.bootloader.bin')).read_bytes(),
        0x8000: (directory / (prefix + '.partitions.bin')).read_bytes(),
        0x10000: (directory / (prefix + '.bin')).read_bytes(),
    }
    merged = (directory / (prefix + '.merged.bin')).read_bytes()
    assert len(images[0]) <= 0x8000 and len(images[0x8000]) <= 0x1000
    table = images[0x8000]
    partitions = {}
    for i in range(0, len(table), 32):
        magic = table[i:i + 2]
        if magic == b'\xeb\xeb':
            assert hashlib.md5(table[:i]).digest() == table[i + 16:i + 32]
            break
        assert magic == b'\xaa\x50'
        offset, n, label = struct.unpack_from('<II16s', table, i + 4)
        assert offset + n <= size * 1024 * 1024
        partitions[label.split(b'\0')[0]] = (offset, n)
    else:
        raise ValueError('Missing partition table checksum')
    assert partitions[b'nvs'] == (0x9000, 0x5000)
    assert partitions[b'otadata'] == (0xe000, 0x2000)
    assert partitions[b'app0'][0] == 0x10000
    assert len(images[0x10000]) <= partitions[b'app0'][1]
    for offset in (0, 0x10000):
        raw = images[offset]
        assert raw[0] == 0xe9 and int.from_bytes(raw[12:14], 'little') == 9
        assert raw[23] == 1 and hashlib.sha256(raw[:-32]).digest() == raw[-32:]
    assert images[0][3] >> 4 == {8: 3, 16: 4}[size]
    for offset, raw in images.items():
        assert merged[offset:offset + len(raw)] == raw
    assert merged[0x9000:0xe000] == b'\xff' * 0x5000
    print(f'PASS {size} MB: ESP32-S3 images, hash, partition table, flash offsets, NVS gap')


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Run without Python optimization for image checks')
    for capacity in (8, 16):
        check(capacity)
