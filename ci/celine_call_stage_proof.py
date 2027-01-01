#!/usr/bin/env python3
"""Bind existing measured-v85 lifecycle evidence to the live stage, not a substring."""
import re
import sys
import xml.etree.ElementTree as ET

LINE = re.compile(r'^\S+\s+\S+\s+(\d+)\s+\d+\s+[VDIWEF]\s+Celine3D:\s+(V80-430|V80-512|V45-100|V45-121|V45-128|V45-129|V45-190)\s')
TARGET = re.compile(r'\btarget=(CALL|HOME)\b')
GENERATIONS = re.compile(r'\btransitionGeneration=(\d+) surfaceGeneration=(\d+) renderGeneration=(\d+) composedDisplayVerified=false\b')
READY_GENERATIONS = re.compile(r'\bcallGeneration=(\d+) surfaceGeneration=(\d+) renderGeneration=(\d+)\b')
HEADER = '● Live mit Celin'
HANGUP = '✕ Auflegen'
HOME = '📞 Mit Celin videochatten'


def stage_token(lines, pid, expected):
    serial = 0
    transition = None
    direct = None
    entry = ready = ended = 0
    ready_generations = None
    for line in lines:
        m = LINE.match(line)
        if not m or m[1] != pid:
            continue
        serial += 1
        code = m[2]
        if code == 'V80-430':
            target = TARGET.search(line)
            transition = (serial, target[1] if target else None)
        elif code == 'V80-512':
            target, gens = TARGET.search(line), GENERATIONS.search(line)
            direct = (serial, target[1], gens.groups()) if target and gens else None
        elif code == 'V45-100':
            entry = serial
        elif code == 'V45-121':
            ready = serial
            match = READY_GENERATIONS.search(line)
            ready_generations = match.groups() if match else None
        else:
            ended = serial
    if not transition or not direct or transition[1] != expected or direct[1] != expected:
        raise ValueError('latest transition/direct stage mismatch')
    if direct[0] <= transition[0] or ended >= direct[0]:
        raise ValueError('stale direct frame or subsequent CALL end/abort')
    if expected == 'CALL' and not (ready > max(entry, ended, transition[0]) and entry > ended):
        raise ValueError('current CALL visibility has not completed')
    if expected == 'CALL' and (not ready_generations or ready_generations[1:] != direct[2][1:]):
        raise ValueError('CALL visibility/direct generation mismatch')
    if expected == 'HOME' and entry > direct[0]:
        raise ValueError('new CALL entry after HOME frame')
    return ':'.join((pid, expected, str(serial), *direct[2]))


def verify_ui(root, package, expected):
    def nodes(text):
        return [n for n in root.iter('node') if ' '.join(n.get('text', '').split()) == text]

    def unique(text, klass):
        found = nodes(text)
        if len(found) != 1:
            raise ValueError(f'expected unique {text}, found {len(found)}')
        n = found[0]
        b = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds', ''))
        if n.get('package') != package or n.get('enabled') != 'true' or n.get('class') != klass or not b:
            raise ValueError(f'invalid {text} node')
        x1, y1, x2, y2 = map(int, b.groups())
        if x1 >= x2 or y1 >= y2:
            raise ValueError(f'empty {text} bounds')

    if expected == 'CALL':
        unique(HEADER, 'android.widget.TextView')
        unique(HANGUP, 'android.widget.Button')
    else:
        unique(HOME, 'android.widget.Button')
        if nodes(HEADER) or nodes(HANGUP):
            raise ValueError('CALL controls remain in HOME')


def main():
    mode, arg, expected = sys.argv[1:4]
    if expected not in ('CALL', 'HOME'):
        raise ValueError('invalid stage')
    if mode == 'token':
        if not re.fullmatch(r'[1-9][0-9]*', arg):
            raise ValueError('invalid PID')
        print(stage_token(sys.stdin, arg, expected))
    elif mode == 'xml':
        verify_ui(ET.parse(sys.argv[4]).getroot(), arg, expected)
    else:
        raise ValueError('invalid mode')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, ET.ParseError) as e:
        print(f'CALL_STAGE_ERROR: {e}', file=sys.stderr)
        sys.exit(1)
