#!/usr/bin/env python3
"""Validate a fresh, actual owner-submitted camera frame; pixels remain separate."""
import math
import re
import sys


def require(ok, message):
    if not ok:
        raise ValueError(message)


def validate(log, nonce, stage, requested, expected):
    prefix = 'V85-CAMERA-FRAME '
    matches = [line.split(prefix, 1)[1] for line in log.splitlines()
               if prefix in line and f'nonce={nonce} ' in line]
    require(len(matches) == 1, 'missing or duplicate camera nonce')
    tokens = [token.split('=', 1) for token in matches[0].split()]
    require(all(len(t) == 2 for t in tokens), 'malformed camera token')
    fields = dict(tokens)
    require(len(fields) == len(tokens), 'duplicate camera token')
    required = {'nonce', 'stage', 'requested', 'applied', 'normalized', 'focal', 'eye', 'target', 'pan', 'viewport', 'surface', 'render', 'view', 'culling', 'cullingEnabled', 'measured', 'orbit'}
    require(set(fields) == required, 'camera fields missing or extra')
    require(fields['nonce'] == nonce and fields['stage'] == stage and fields['requested'] == requested, 'camera request identity mismatch')
    require(fields['measured'] in ('true', 'false') and fields['orbit'] == 'false', 'unexpected camera mode')
    def scalar(value):
        n = float(value)
        require(math.isfinite(n), 'nonfinite camera value')
        return n
    def vector(value, n):
        v = tuple(scalar(x) for x in value.split(','))
        require(len(v) == n, 'camera vector length')
        return v
    def close(a, b):
        return math.isclose(a, b, rel_tol=2e-6, abs_tol=2e-6)
    raw = scalar(fields['applied']); normalized = scalar(fields['normalized'])
    require(close(raw, scalar(expected)) and .55 - 1e-6 <= raw <= 4.6 + 1e-6, 'applied zoom differs')
    if requested != 'observe':
        require(close(raw, min(4.6, max(.55, scalar(requested)))), 'clamp mismatch')
    base = .7 if stage == 'CALL' else 1.
    require(close(normalized, raw / base), 'normalized zoom mismatch')
    for key in ('surface', 'render', 'view', 'culling'):
        require(re.fullmatch(r'[0-9]+', fields[key]) is not None, 'invalid camera epoch')
    require(int(fields['culling']) > 0, 'culling guard not applied')
    require(re.fullmatch(r'[1-9][0-9]*,[1-9][0-9]*', fields['viewport']) is not None, 'invalid viewport')
    width, height = map(int, fields['viewport'].split(','))
    measured = fields['measured'] == 'true'
    require(fields['cullingEnabled'] == ('true' if measured else 'false'), 'avatar culling policy mismatch')
    # Mirror the new measured production camera contract, not the pixel gate.
    # All actual nonce, epoch, pose, clamp and screenshot checks remain.
    def call_ramp(values):
        points = (.70, 1.20, 1.35, 1.50)
        if raw <= points[0]:
            return values[0]
        for i in range(1, len(points)):
            if raw <= points[i]:
                t = (raw - points[i-1]) / (points[i] - points[i-1])
                return values[i-1] + t * (values[i] - values[i-1])
        return values[-1]
    focal = (call_ramp((15., 18., 26., 36.)) if stage == 'CALL' else 13.) * min(1., (width / height) / .45) if measured else 7.5
    require(close(scalar(fields['focal']), focal), 'applied focal length differs')
    ref_eye = (-.2, 1.65, -1.3) if measured else (-.45, 1.2, -.77)
    ref_target = (-1.4, call_ramp((1.36, 1.38, 1.53, 1.63)) if stage == 'CALL' else .935, -.24) if measured else (-.05, 1.02, -.3)
    pan = vector(fields['pan'], 2)
    target = vector(fields['target'], 3); eye = vector(fields['eye'], 3)
    predicted_target = (ref_target[0] + pan[0], ref_target[1] + pan[1], ref_target[2])
    predicted_eye = tuple(predicted_target[i] + (ref_eye[i] - ref_target[i]) / normalized for i in range(3))
    require(all(close(a,b) for a,b in zip(target, predicted_target)) and all(close(a,b) for a,b in zip(eye, predicted_eye)), 'applied eye/target mismatch')
    return ' '.join(f'{key}={fields[key]}' for key in sorted(required - {'nonce', 'requested'}))


if __name__ == '__main__':
    try:
        with open(sys.argv[1], encoding='utf-8', errors='strict') as source:
            print(validate(source.read(), *sys.argv[2:]))
    except (OSError, ValueError, IndexError) as error:
        print(f'V85 camera check: {error}', file=sys.stderr)
        sys.exit(1)
