#!/usr/bin/env python3
"""Measure the actual detected face; brown room pixels are not face evidence."""
import argparse
import hashlib
import re
import struct
import zlib
from pathlib import Path
import xml.etree.ElementTree as ET

import cv2
import numpy as np


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read_png(path):
    raw = Path(path).read_bytes()
    require(raw.startswith(b'\x89PNG\r\n\x1a\n'), 'not PNG')
    pos, ended, first = 8, False, True
    while pos < len(raw):
        require(pos + 12 <= len(raw), 'truncated PNG chunk')
        n, kind = struct.unpack_from('>I4s', raw, pos)
        end = pos + 12 + n
        require(end <= len(raw), 'truncated PNG payload')
        require(zlib.crc32(raw[pos+4:end-4]) == struct.unpack_from('>I', raw, end-4)[0], 'PNG CRC mismatch')
        require(not first or kind == b'IHDR', 'missing first IHDR')
        first = False
        pos = end
        if kind == b'IEND':
            require(n == 0 and pos == len(raw), 'invalid PNG end')
            ended = True
            break
    require(ended, 'missing IEND')
    image = cv2.imdecode(np.frombuffer(raw, np.uint8), cv2.IMREAD_UNCHANGED)
    require(image is not None and image.dtype == np.uint8 and image.ndim == 3 and image.shape[2] in (3, 4), 'invalid RGB(A) PNG')
    if image.shape[2] == 4:
        require(np.all(image[:, :, 3] == 255), 'non-opaque screenshot')
    return raw, np.ascontiguousarray(image[:, :, :3])


def parse_state(line):
    items = line.split()
    pairs = [p.split('=', 1) for p in items]
    require(all(len(p) == 2 for p in pairs), 'invalid camera state')
    fields = dict(pairs)
    require(len(fields) == len(pairs), 'duplicate camera state field')
    require(re.fullmatch(r'[1-9][0-9]*', fields.get('pid', '')) is not None, 'invalid camera PID')
    require(re.fullmatch(r'[a-f0-9]{32}', fields.get('nonce', '')) is not None, 'invalid camera nonce')
    require(fields.get('stage') == 'CALL' and fields.get('measured') == 'true', 'not measured CALL')
    for key in ('render', 'surface', 'view'):
        require(re.fullmatch(r'[1-9][0-9]*', fields.get(key, '')) is not None, 'invalid camera generation ' + key)
    return fields


def stage_evidence(path, digest, width, height, zoom):
    lines = Path(str(path) + '.stage').read_text().splitlines()
    require(len(lines) == 4 and lines[0] == digest, 'missing/mismatched image SHA')
    a, b = map(parse_state, lines[2:])
    require(a['nonce'] != b['nonce'] and float(a['requested']) == zoom and b['requested'] == 'observe', 'wrong camera request sequence')
    require(float(a['applied']) == zoom and float(b['applied']) == zoom, 'wrong applied zoom')
    require({k:v for k,v in a.items() if k not in ('nonce','requested')} == {k:v for k,v in b.items() if k not in ('nonce','requested')}, 'camera changed around screenshot')
    xml = Path(str(path) + '.xml').read_bytes()
    require(hashlib.sha256(xml).hexdigest() == lines[1], 'mismatched UI XML SHA')
    nodes = [n for n in ET.fromstring(xml).iter('node') if n.get('package') == 'de.yahya.ai' and n.get('content-desc') == 'Celin 3D Ansicht']
    require(len(nodes) == 1, 'ambiguous/missing avatar surface')
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', nodes[0].get('bounds',''))
    require(match is not None, 'invalid avatar bounds')
    l,t,r,bottom = map(int, match.groups())
    require(0 <= l < r <= width and 0 <= t < bottom <= height, 'avatar viewport outside screen')
    require(a['viewport'] == f'{r-l},{bottom-t}', 'camera/UI viewport mismatch')
    return (l,t,r,bottom), (a['pid'],a['view'],a['surface'],a['render']), (a['nonce'],b['nonce'])


def detector(name):
    model = cv2.CascadeClassifier(cv2.data.haarcascades + name)
    require(not model.empty(), 'face detector unavailable: ' + name)
    return model


def framing(path, zoom=None):
    raw, image = read_png(path)
    h,w = image.shape[:2]
    digest = hashlib.sha256(raw).hexdigest()
    stage, generation, nonces = stage_evidence(path,digest,w,h,zoom) if zoom is not None else ((0,0,w,h),None,())
    l,t,r,b = stage
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    face_model = detector('haarcascade_frontalface_default.xml')
    eyes_model = detector('haarcascade_eye.xml')
    faces = []
    # Detect on the entire uncropped screenshot; independently confirm two distinct eyes.
    for x,y,fw,fh in face_model.detectMultiScale(gray,1.05,3,minSize=(25,25)):
        if not (l <= x+fw/2 < r and t <= y+fh/2 < b):
            continue
        eyes = eyes_model.detectMultiScale(gray[y:y+fh,x:x+fw],1.1,5)
        centers = [(ex+ew/2,ey+eh/2) for ex,ey,ew,eh in eyes if ey+eh/2 < fh*.65]
        if any(.18*fw <= abs(ax-bx) <= .8*fw and abs(ay-by) <= .22*fh for i,(ax,ay) in enumerate(centers) for bx,by in centers[i+1:]):
            faces.append((int(x),int(y),int(fw),int(fh)))
    require(len(faces)==1, f'{path}: absent/ambiguous detected face ({len(faces)})')
    x,y,fw,fh = faces[0]
    blue,green,red = image.transpose(2,0,1).astype(np.int16)
    mask = ((red>135)&(green>45)&(green<130)&(blue<90)&(red-green>32)).astype(np.uint8)
    # The largest skin component overlapping the identified face must remain in the full
    # viewport; do not trim it before clipping checks. Never measure the ceiling or hands.
    _,labels,stats,_ = cv2.connectedComponentsWithStats(mask,connectivity=8)
    roi = labels[y:y+fh,x:x+fw]
    ids,counts = np.unique(roi[roi>0],return_counts=True)
    require(len(ids)>0, f'{path}: no detected face skin')
    i = int(ids[np.argmax(counts)])
    face = roi == i
    ys,xs = np.nonzero(face)
    require(len(xs)>=500, f'{path}: production Celine face/skin presence too weak: {len(xs)}')
    sx,sy,sw,sh,_ = map(int,stats[i])
    bounds = (min(x,sx),min(y,sy),max(x+fw-1,sx+sw-1),max(y+fh-1,sy+sh-1))
    require(l < bounds[0] and t < bounds[1] and bounds[2] < r-1 and bounds[3] < b-1, f'{path}: face clipped by actual viewport: {bounds}')
    require(bounds[0]>int(w*.08) and bounds[2]<int(w*.92) and bounds[1]>int(h*.08) and bounds[3]<int(h*.74), f'{path}: face clipped/escaped safe CALL viewport: {bounds}')
    return dict(size=(w,h),sha256=digest,pixels=hashlib.sha256(image.tobytes()).hexdigest(),skin=len(xs),peak_row=int(face.sum(axis=1).max()),bounds=bounds,center=(float(xs.mean()+x),float(ys.mean()+y)),generation=generation,nonces=nonces)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--v85-stage-evidence',action='store_true')
    parser.add_argument('images',nargs=3)
    args=parser.parse_args()
    normal,head,face = [framing(p,z if args.v85_stage_evidence else None) for p,z in zip(args.images,(1.2,1.35,1.5))]
    frames=(normal,head,face)
    require(len({v['size'] for v in frames})==1,'zoom image size mismatch')
    require(len({v['sha256'] for v in frames})==3 and len({v['pixels'] for v in frames})==3,'camera framing checkpoints stale-identical')
    if args.v85_stage_evidence:
        require(len({v['generation'] for v in frames})==1 and len({n for v in frames for n in v['nonces']})==6,'stale/different camera generation')
    hr=head['peak_row']/normal['peak_row']; fr=face['peak_row']/head['peak_row']; sr=face['skin']/normal['skin']
    w,h=face['size']; cx,cy=face['center']
    print(f"V80 production CALL camera framing: peakRow={normal['peak_row']}->{head['peak_row']}->{face['peak_row']} ratios={hr:.3f}/{fr:.3f} skin={normal['skin']}->{head['skin']}->{face['skin']} skinRatio={sr:.3f} bounds={normal['bounds']}/{head['bounds']}/{face['bounds']} faceCenter=({cx:.1f},{cy:.1f}) manualVisualAcceptanceRequired=true")
    require(hr>=1.08,'head-and-shoulders checkpoint is not closer than normal CALL')
    require(fr>=1.08,'face-close checkpoint is not materially closer')
    require(sr>=.75,'face-close lost too much person/face evidence')
    require(w*.30<=cx<=w*.70,'face-close drifted away from horizontal center')
    require(h*.18<=cy<=h*.62,'face-close drifted away from conversational vertical center')


if __name__=='__main__':
    try:
        main()
    except (ValueError,OSError,ET.ParseError,KeyError,cv2.error) as error:
        raise SystemExit(f'ZOOM ERROR: {error}')
