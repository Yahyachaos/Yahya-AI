#!/usr/bin/env python3
"""Synthetic negative controls only; never native visual acceptance."""
import subprocess,sys,tempfile
from pathlib import Path
import cv2
import numpy as np

CHECK=Path(__file__).with_name('check-camera-zoom-range.py')
with tempfile.TemporaryDirectory() as d:
    d=Path(d)
    def triplet(case):
        paths=[]
        for i,width in enumerate((100,130,160) if case=='faceless' else (90,120,1080 if case=='clip' else 180)):
            img=np.full((1920,1080,3),20 if case=='faceless' else 75,np.uint8)
            if case!='blank':
                x=540-width//2; y=0 if case=='top' and i==2 else 466
                bottom=700 if case=='top' and i==2 else 505 if case=='faceless' else 565
                img[y:bottom+1,x:x+width]=(71,110,155)
            p=d/f'{case}{i}.png'; assert cv2.imwrite(str(p),img); paths.append(str(p))
        return paths
    for case in ('faceless','clip','top','blank'):
        ps=triplet(case); result=subprocess.run([sys.executable,str(CHECK),*ps],capture_output=True,text=True)
        assert result.returncode==1 and 'ZOOM ERROR' in result.stderr,(case,result.returncode,result.stderr)
        print(case,'REJECTED',result.stderr.strip())
    p=triplet('faceless')[0]
    result=subprocess.run([sys.executable,str(CHECK),p,p,p],capture_output=True,text=True)
    assert result.returncode==1 and 'ZOOM ERROR' in result.stderr
    print('identical REJECTED')
