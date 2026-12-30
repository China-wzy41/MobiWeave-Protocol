"""Check ESP32-S3 segmented image layout and hashes without connecting a board."""
from pathlib import Path
import hashlib
import struct
import argparse

root=Path(__file__).resolve().parents[1]
if not __debug__:
    raise RuntimeError('Run with assertions enabled.')
parser = argparse.ArgumentParser()
parser.add_argument('--compare-build', action='store_true')
parser.add_argument('--build-dir', type=Path, default=root/'build'/'16M')
args = parser.parse_args()
size = 16
directory=root/'bin'/f'{size}M'
files=[(0,'bootloader.bin'),(0x8000,'partitions.bin'),(0xe000,'boot_app0.bin'),(0x10000,'application.bin')]
images={offset:(directory/name).read_bytes() for offset,name in files}
assert len(images[0])<=0x8000 and len(images[0x8000])<=0x1000 and len(images[0xe000])==0x2000
table=images[0x8000]
partitions={}
for i in range(0,len(table),32):
    magic=table[i:i+2]
    if magic==b'\xeb\xeb':
        assert hashlib.md5(table[:i]).digest()==table[i+16:i+32]
        break
    assert magic==b'\xaa\x50'
    offset,n,label=struct.unpack_from('<II16s',table,i+4)
    assert offset+n<=size*1024*1024
    partitions[label.split(b'\0')[0]]=(offset,n)
else:
    raise ValueError('Missing partition table checksum')
assert partitions[b'nvs']==(0x9000,0x5000)
assert partitions[b'otadata']==(0xe000,0x2000)
assert partitions[b'app0']==(0x10000,0x300000) and len(images[0x10000])<=partitions[b'app0'][1]
for offset in [0,0x10000]:
    raw=images[offset]
    assert raw[0]==0xe9 and int.from_bytes(raw[12:14],'little')==9
    assert raw[23]==1 and hashlib.sha256(raw[:-32]).digest()==raw[-32:]
assert images[0][3]>>4==4
if args.compare_build:
    merged=(args.build_dir/'MobiWeaveV2.ino.merged.bin').read_bytes()
    assert len(merged)==size*1024*1024
    for offset,raw in images.items():
        assert merged[offset:offset+len(raw)]==raw
print(f'PASS {size} MB: ESP32-S3 images, hash, partition table, flash offsets, NVS gap')
