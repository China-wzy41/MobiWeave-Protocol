"""Build the C++ fixtures from the protocol and the cross-group acceptance log."""
import binascii
from pathlib import Path
import re

root = Path(__file__).resolve().parents[3]
draft = root / 'docs/protocol/protocol-v2-draft.md'
negative = root / 'docs/ProjectLog/B_hsr/2026-12-15-V2多节点配组与群聊草案.md'


def samples(path):
    return re.findall(r'```text\n(.*?)```', path.read_text(encoding='utf-8'), re.S)


def emit(name, data):
    if data[:2] == b'\xa5\x5a':
        actual = int.from_bytes(data[-2:], 'little')
        if actual != binascii.crc_hqx(data[2:-2], 0xffff):
            raise ValueError(f'Bad V2 CRC in {name}')
    print('const Bytes v' + name + '={' + ','.join(map(str, data)) + '};')


blocks = samples(draft)
names = ('Hi', 'Split', 'Sync', 'Receipt', 'Position', 'Ack', 'Rally', 'Coord', 'Chat', 'Private')
if len(blocks) != len(names):
    raise ValueError('Check the V2 sample list against the current draft')
for name, block in zip(names, blocks):
    if name in ('Split', 'Coord'):
        for index, line in enumerate(block.splitlines()):
            emit(name + str(index), bytes.fromhex(line))
    else:
        emit(name, bytes.fromhex(block))

foreign = samples(negative)
for index, name in enumerate(('Position', 'Ack')):
    sample = bytearray.fromhex(blocks[4 + index])
    sample[6] = 9
    data = bytes.fromhex(foreign[index])
    if data[:-2] != sample[:-2]:
        raise ValueError(f'Unexpected cross-group sample {name}')
    emit('Foreign' + name, data)
