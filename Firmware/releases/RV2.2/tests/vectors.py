"""Extract test input directly from the pinned draft, independent of the C++ encoder."""
from pathlib import Path
from hashlib import sha256
import re
import binascii

root = Path(__file__).resolve().parents[1]
draft = (root/'docs/protocol-v2-draft.md').read_bytes().replace(b'\r\n',b'\n')
assert sha256(draft).hexdigest() == 'd7347a9f11693604093b784394ea9b0d725b8beebc11fffdf8b00ca86a109eb4'
blocks = re.findall(r'```text\n(.*?)```', draft.decode(), re.S)
assert len(blocks)==10
names = ['Hi','Split','Sync','Receipt','Position','Ack','Rally','Coord','Chat','Private']
def emit(name, data):
    if data[:2]==b'\xa5\x5a':
        assert int.from_bytes(data[-2:], 'little')==binascii.crc_hqx(data[2:-2],0xffff)
    print('const Bytes v'+name+'={'+','.join(map(str,data))+'};')
for name, block in zip(names,blocks):
    if name in ('Split','Coord'):
        for index,line in enumerate(block.splitlines()):
            emit(name+str(index),bytes.fromhex(line))
    else:
        emit(name,bytes.fromhex(block))
# 2026-12-15 B_hsr V2 多节点配组与群聊草案, updated 2026-12-16.
for i, expected in [(4,0x3632),(5,0x4458)]:
    frame=bytearray.fromhex(blocks[i])
    frame[6]=9
    frame[-2:]=expected.to_bytes(2,'little')
    emit('Foreign'+names[i],frame)
