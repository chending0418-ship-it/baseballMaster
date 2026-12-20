"""Original stereo instrumental, 120 bpm. Synthesize and mix at the final sample rate."""
from pathlib import Path
import sys,wave,json
import numpy as np
from scipy import signal as sf
folder=Path(sys.argv[1])
xhs=sys.argv[2]=='xhs'
R=48000
L=R*32
TAU=np.pi*2
rng=np.random.default_rng(311 if xhs else 930)
main=np.zeros((L,2))
echo=main.copy()
def time(d):
    return np.arange(round(d*R))/R
def sound(sec,v,gain,pan=0.,send=.12):
    start=round(R*sec)
    k=min(len(v),L-start)
    if start<0 or k<=0:return
    if isinstance(pan,np.ndarray): pan=pan[:k]
    w=np.stack([v[:k]*np.sqrt(.5-.5*pan),v[:k]*np.sqrt(.5+.5*pan)],axis=-1)*gain
    main[start:start+k]+=w
    echo[start:start+k]+=w*send
def sine(phase):
    return np.sin(phase*TAU)
def n(t,lo,hi):
    z=sf.sosfilt(sf.butter(2,[lo,hi],btype='bandpass',fs=R,output='sos'),rng.normal(size=t.size))
    return z/(1.e-10+z.std())
def env(t,a,d,r=.035):
    return np.clip(t/a,0,1)*np.exp(-d*t)*np.clip((t[-1]-t)/r,0,1)
def note(m):
    return 440*2**((m-69)/12)
def drum(s,a):
    t=time(.51)
    m=47*t+1.96*(1-np.exp(-42*t))+.37*(1-np.exp(-165*t))
    sound(s,np.tanh(1.68*sine(m))*env(t,.001,10)+.09*n(t,1500,7200)*env(t,.0002,143),a*.88,send=.015)
def snap(s,a):
    t=time(.33)
    sound(s,(.41*sine(189*t)+.28*sine(359*t))*env(t,.0008,24)+n(t,1080,9700)*env(t,.0002,16)*.24,a,.054,.29)
    for r in [0,.014,.024]:
        sound(s+r,n(t,1270,8300)*env(t,.001,48),.118*a,40*r-.53,.22)
def hit(s,q):
    t=time(.69)
    ping=sine(t*627)+.6*sine(938*t)+.41*sine(1389*t)
    y=ping*env(t,.0003,53)+n(t,400,10740)*env(t,.0001,135)*.68
    sound(s,y,q,0,.66)
    sound(s+.071,y,q*.136,-.6,.15)
def strings(sec,key,pan,duration=.39,volume=.153):
    t=time(duration)
    w=note(key)*t
    k=1.+.7*np.exp(-19*t)
    a=sine(w+sine(2*w)*k*.11)+.38*sine(2.005*w)+.124*sine(3*w)+.08*sine(4.006*w)
    sound(sec,a*env(t,.005,5.5),volume,pan,.3)
    sound(sec+.375,a*env(t,.009,6),volume*.174,-pan,.31)
def pad(sec,notes,vol):
    t=time(2.29)
    e=env(t,.18,.35,.5)*(.59+.41*np.minimum(np.remainder(t,.5)*5,1.0))
    for i,pitch in enumerate(notes):
        q=t*note(pitch)
        u=sum((sine(q*h+h*.05)+.75*sine(q*h*1.0026))*(1/h**1.54) for h in range(1,7))
        sound(sec,u*e,vol,(i-1.5)*.42,.29)
def sub(sec,key,d):
    t=time(d)
    u=t*note(key)+.063*(1-np.exp(-22*t))
    v=np.tanh(1.3*sine(u)+.36*sine(2*u)+.19*sine(3*u))
    sound(sec,v*env(t,.022,2.46),.44,send=.019)
def fly(s,d,a,pan=1):
    t=time(d)
    q=t/d
    y=.44*n(t,110,800)*np.exp(-44*(q-.56)**2)+.39*n(t,970,9100)*np.sin(np.pi*q)**4
    y+=sine(t*(246-126*q))*.47*np.exp(-57*(q-.53)**2)
    sound(s-.55*d,y,a,(2*q-1)*pan,.19)
def glass(s,f):
    t=time(.69)
    y=sum(sine(f*h*t)*env(t,.001,7+h*2)/h for h in [1,1.99,2.66,4.12])
    sound(s,y,.22,.27,.41)

# Three distinct pitched receipts resolve on beat eleven, then a new register for the reveal.
for j in range(3):
    hit(.11+j*.406,.59)
    fly(.16+j*.411,.28,.32,1 if j!=1 else -1)
    fly(3.57+.42*j,1.19,.279,1 if j!=1 else -1)
    glass(4.11+.42*j,note(69+[0,3,7][j]))
    drum(4.12+.42*j,.74)
for p in (4.92,7.65,14.98,18.88,22.74,25,27.53,29.93):
    fly(p,.82,.206)
for p in (4.97,12.49,22.74,27.55,30.01):
    hit(p,.36)
t=time(2.3)
sound(3.01,n(t,350,7011)*np.exp(-3.35*(2.3-t)),.11,.09,.35)
sound(5.06,n(t,250,9200)*env(t,.003,2.7),.153,-.17,.17)
for p in [8.72,12.37,16.76,21.39,21.97]+([24.07] if xhs else [23.56]):
    glass(p,note(80 if xhs else 76))
progressions=[(33,[52,57,60,64]),(29,[48,53,57,60]),(36,[48,52,55,62]),(31,[50,55,59,62])]
for bar in range(16):
    s=bar*2
    root,chord=progressions[(bar+1)%4 if bar<15 else 0]
    if xhs:root+=2;chord=[v+2 for v in chord]
    pad(s,chord,.053 if bar<15 else .074)
    if bar==2:
        drum(5.05,.96);sub(5.07,root,.91)
        for i,v in enumerate([0,1,3,2]):strings(5.05+i*.22,chord[v]+12,.32*(-1)**i)
        continue
    if bar==15:
        drum(30.02,.78);sub(30.04,root,1.2)
        for pos,k in enumerate(chord):strings(30.05+pos*.057,k+12,-.48+pos*.32,1.79,.214)
        break
    kicks=[0,8] if bar in (0,3,11) else [0,6,11] if bar%2 else [0,3,8,10,14]
    for i,k in enumerate(kicks):
        drum(s+k*.125,1 if i==0 else .73)
        sub(s+k*.125+.024,root+(0 if i==0 else [12,7,0][i%3]),.337)
    for j in ([12] if bar in (0,3,11) else [4,12]):snap(s+j*.125,.76)
    for j in range(0,16,1 if bar in (6,10,14) else 2):
        h=time(.195)
        sound(s+j*.125,n(h,6900,15500)*env(h,.001,21 if j==14 else 59),.06 if j%4==2 else .027,rng.uniform(-.54,.54))
    pulse=[(0,0),(3,1),(6,2),(8,3),(11,1),(14,2)] if bar%2 else [(0,0),(3,2),(7,1),(10,3),(12,2)]
    for j,k in pulse:
        if bar<2 and j in [3,7,11]:continue
        strings(s+j*.125,chord[k]+12,(-1)**k*.39,volume=.156 if xhs else .133)
        if bar in (3,6,9,13,14):strings(s+j*.125,chord[k],-.24,volume=.105)
for channel in (0,1):
    t=time(1.2)
    ir=n(t,290,6600)*np.exp(-5.3*t)
    ir[:1060]=0
    main[:,channel]+=sf.fftconvolve(echo[:,channel],ir/np.linalg.norm(ir))[:L]*.563
    main[:,channel]=sf.sosfilt(sf.butter(2,30,btype='highpass',fs=R,output='sos'),main[:,channel])
main=np.tanh(main*1.27)
main*=.84/np.max(np.abs(main));main[:256]*=np.linspace(0,1,256)[:,None]
main[-R:]*=np.linspace(1,0,R)[:,None]**1.41
with wave.open(str(folder/'score.wav'),'wb') as out:
    out.setparams((2,2,R,0,'NONE','NONE'))
    out.writeframes((main*32767).astype('<i2').tobytes())
print('Stereo 48 kHz, dBFS',20*np.log10(np.max(abs(main))),10*np.log10(np.mean(main**2)))
