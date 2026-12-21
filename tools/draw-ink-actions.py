#!/usr/bin/env python3
"""Regenerate message PNGs with python3-cairo, python3-numpy, python3-pil."""
from pathlib import Path
import math
import cairo
import numpy as np
from PIL import Image

S=24
N=24*S
def mix(a,b,t):return a*(1-t)+b*t
def curve(t,p,q,r,z):return p*(1-t)**3+3*q*t*(1-t)**2+3*r*t*t*(1-t)+z*t**3
class Mask:
 def __init__(self):
  self.sf=cairo.ImageSurface(cairo.FORMAT_A8,N,N);self.c=cairo.Context(self.sf);self.c.scale(S,S);self.c.set_line_cap(cairo.LINE_CAP_ROUND);self.c.set_line_join(cairo.LINE_JOIN_ROUND);self.c.set_source_rgba(1,1,1,1)
 def mark(self,p,width=0,closed=False,cut=False):
  c=self.c;c.set_operator(cairo.OPERATOR_CLEAR if cut else cairo.OPERATOR_OVER);c.new_path();c.move_to(*p[0]);
  for v in p[1:]:
   if len(v)==2:c.line_to(*v)
   else:c.curve_to(*v)
  if closed:c.close_path()
  if width:c.set_line_width(width);c.stroke()
  else:c.fill()
  return self
 def circle(self,x,y,r,w=0,cut=False):
  c=self.c;c.new_path();c.set_operator(cairo.OPERATOR_CLEAR if cut else cairo.OPERATOR_OVER);c.arc(x,y,r,0,math.tau)
  if w:c.set_line_width(w);c.stroke()
  else:c.fill()
  return self
 def box(self,x,y,u,v,r,w=0,cut=False):
  k=r*.55228475
  return self.mark([(x+r,y),(u-r,y),(u-r+k,y,u,y+r-k,u,y+r),(u,v-r),(u,v-r+k,u-r+k,v,u-r,v),(x+r,v),(x+r-k,v,x,v-r+k,x,v-r),(x,y+r),(x,y+r-k,x+r-k,y,x+r,y)],w,True,cut)
 def pen(self,p,width,closed=False):
  # A broad nib follows hand-placed curves at varying pressure.
  pts=[np.array(p[0])]
  for v in p[1:]:
   a=pts[-1];b=np.array(v[-2:]);n=int(np.linalg.norm(b-a)*22+30);t=np.arange(1,n+1)[:,None]/n
   pts.extend(curve(t,a,np.array(v[0:2]),np.array(v[2:4]),b) if len(v)==6 else mix(a,b,t))
  pts=np.asarray(pts);ds=np.linalg.norm(np.diff(pts,axis=0),axis=1);dist=np.cumsum(np.r_[0,ds]);t=dist/dist[-1]
  n=np.gradient(pts,axis=0);n=n/np.linalg.norm(n,axis=1)[:,None];n=np.column_stack([-n[:,1],n[:,0]])
  width=np.interp(t,np.linspace(0,1,len(width)),width);rr=width*(1+.045*(n[:,0]+.5*n[:,1]))*.5
  squig=.009*np.sin(9.1*dist)+.019*np.sin(2*dist+.33);pts+=squig[:,None]*n
  self.mark(np.vstack([pts+rr[:,None]*n,(pts-rr[:,None]*n)[::-1]]))
  if not closed:
   for i in [0,-1]:self.circle(*pts[i],rr[i])
  return self
 def arr(self):
  self.sf.flush();return np.frombuffer(self.sf.get_data(),np.uint8).reshape(N,N).astype('f')/255
def message_masks():
 inks=[]
 a=Mask();b=Mask()
 a.pen([(3.2,10.2),(4.15,5.68,8.31,2.37,13.4,3.11),(18.29,3.65,21.58,7.88,20.96,12.97),(20.41,17.87,15.93,21.85,10.64,20.96),(7.51,20.55,5.35,18.9,4.23,16.82)],[1.6,1.78,1.56,1.78,1.64,1.77,1.4]);a.pen([(3.07,5.35),(3.06,9.16),(3.07,9.94,3.32,10.22,4.07,10.21),(8.1,10.13)],[1.49,1.76,1.73,1.45]);a.pen([(12.04,7.47),(12,11.77),(12,11.99,12,12.1,12.24,12.26),(15.25,14.13)],[1.45,1.63,1.45]);b.mark([(12,12),(12,3),(16.65,3,21,6.5,21,12),(21,13.7,20.4,15.45,19.5,16.9)]);inks.append((a,b))
 a=Mask();b=Mask();a.pen([(6.07,7.95),(6,16.25)],[1.65,1.74,1.63]);a.pen([(6.05,15.97),(6.51,12.33,9.93,12.08,12.51,11.93),(15.8,11.67,17.73,10.49,17.91,7.95)],[1.71,1.68,1.55,1.64,1.72]);
 for x,y in [(6.06,5.67),(17.94,5.62),(6,18.48)]:a.circle(x,y,2.51,1.65);b.circle(x,y,2.55)
 inks.append((a,b));a=Mask();b=Mask();a.pen([(4.12,16.33),(3.1,15.88,2.98,14.6,2.98,13.45),(3.04,6.28),(3.06,3.88,4.1,2.99,6.41,2.99),(13.24,2.94),(14.73,2.94,15.82,3.2,16.32,4.21)],[1.38,1.69,1.65,1.59,1.48]);a.box(7.3,7.25,20.92,21.09,3.08,1.68);b.box(7.3,7.25,20.92,21.09,3.08);inks.append((a,b))
 a=Mask();b=Mask(); a.pen([(3.09,20.81),(4.14,16.38),(4.31,15.78,4.45,15.56,4.9,15.12),(16.26,3.83),(17.49,2.62,18.59,2.73,19.79,3.92),(21.19,5.29,21.42,6.38,20.11,7.67),(8.84,18.95),(8.49,19.3,8.2,19.52,7.64,19.66),(3.09,20.81)],[1.6,1.7,1.58,1.7,1.62,1.73,1.56],True);a.pen([(14.33,5.85),(18.08,9.62)],[1.51,1.56]);b.mark([(4.41,15.61),(14.33,5.85),(18.08,9.62),(8.38,19.45)]);a.mark([(3.09,20.81),(3.76,18.23),(5.75,20.15)]);a.pen([(12.31,20.74),(14.89,20.62,18.55,20.57,20.89,20.68)],[1.3,1.63,1.41]);inks.append((a,b));return inks


def render(directory):
    directory.mkdir(parents=True, exist_ok=True)
    actions = ('rewind', 'fork', 'copy', 'edit')
    for key, (stroke, wash) in zip(actions, message_masks(), strict=True):
        alpha = np.uint8(255 * np.maximum(.91 * stroke.arr(), .15 * wash.arr()))
        image = Image.new('RGBA', (N, N), '#55464D')
        image.putalpha(Image.fromarray(alpha))
        image.resize((256, 256), Image.Resampling.LANCZOS).save(directory / f'message_{key}.png')

if __name__ == '__main__':
    render(Path(__file__).resolve().parents[1] / 'app/src/main/res/drawable-nodpi')
