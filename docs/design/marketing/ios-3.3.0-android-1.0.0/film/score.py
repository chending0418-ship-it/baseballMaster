"""Original 120 BPM instrumental, impacts and gestures. No samples or imported recordings."""
from pathlib import Path
import json
import sys
import wave

import numpy as np
from scipy import signal

rate = 48_000
duration = 32
out = Path(sys.argv[1])
rng = np.random.default_rng(330100)
mix = np.zeros((duration*rate,2))
room = np.zeros_like(mix)
tau = 2*np.pi

def clock(length):
    return np.arange(round(length*rate))/rate

def place(at, mono, amp=1., pan=0., send=.08):
    i = round(at*rate)
    n = min(len(mono),len(mix)-i)
    if n<=0:
        return
    if hasattr(pan,'__len__'):
        pan = pan[:n]
    val = mono[:n]*amp
    s = np.column_stack((val*np.sqrt((1-pan)*.5),val*np.sqrt((1+pan)*.5)))
    mix[i:i+n] += s
    room[i:i+n] += s*send

def noise(t,low,high):
    sos = signal.butter(3,[low,high],btype='bandpass',fs=rate,output='sos')
    result = signal.sosfilt(sos,rng.normal(size=t.shape))
    return result/(result.std()+1.e-10)

def hz(midi):
    return 440*2**((midi-69)/12)

def shape(t,attack,decay,release=.04):
    return np.minimum(1,t/attack)*np.exp(-t*decay)*np.minimum(1,np.maximum(0,(t[-1]-t)/release))

def kick(at,gain):
    t=clock(.52)
    phase = tau*(49.5*t+2.36*(1-np.exp(-55*t))+.26*(1-np.exp(-215*t)))
    y=np.tanh(1.4*(np.sin(phase)+.21*np.sin(2*phase+.4)))
    y = y*shape(t,.0008,10)+.135*noise(t,1200,7500)*shape(t,.0004,152)
    place(at,y,.68*gain,send=.015)

def snare(at,gain):
    t=clock(.38)
    n=noise(t,1600,9975)
    ring = .45*np.sin(tau*(182*t+.71*(1-np.exp(-27*t))))+.215*np.sin(tau*339*t)
    y=ring*shape(t,.0006,23)+.31*n*shape(t,.0003,19)
    place(at,y,.75*gain,send=.25)
    for delay in (.005,.019,.024):
        place(at+delay,noise(t,980,6900)*shape(t,.0004,33),.084*gain,rng.uniform(-.61,.61),.19)

def hats(at,gain,opened=False):
    t=clock(.3 if opened else .15)
    s=noise(t,6780,13900)+.4*noise(t,7800,8350)
    place(at,s*shape(t,.0007,12 if opened else 54),.082*gain,rng.uniform(-.5,.5))

def bass(at,note,length,gain=.39):
    t=clock(length)
    p=tau*(hz(note)*t+.055*(1-np.exp(-26*t)))
    z=np.tanh(1.7*np.sin(p)+.34*np.sin(2*p+.7)+.25*np.sin(3*p))
    place(at,z*shape(t,.014,2.88),gain,send=.02)

def key(at,note,gain=.16,pan=.14,length=.95):
    t=clock(length)
    p=hz(note)*tau*t
    bell=np.sin(p+.35*np.sin(p*2+.1)*np.exp(-22*t))
    y=bell+.15*np.sin(1.005*p)+.3*np.sin(2.008*p)*np.exp(-5*t)+.05*np.sin(3.78*p)
    y+=.053*noise(t,710,3200)*np.exp(-71*t)
    pluck=y*shape(t,.005,6.7)
    place(at,pluck,gain,pan,.44)
    place(at+.375,pluck,gain*.24,-pan,.12)
    place(at+.75,pluck,gain*.117,pan,.1)

def synth(at,note,pan,gain=.06):
    t=clock(2.19)
    p=t*hz(note)*tau
    y=np.zeros_like(t)
    for harmonic in range(1,8):
        y+=np.sin(p*harmonic+.05*harmonic)/harmonic**1.27
        y+=.63*np.sin(p*1.003*harmonic+.97)/harmonic**1.28
    pump=.31+.69*np.clip(np.remainder(t,.5)*7.2,0,1)
    env=shape(t,.075,.42,.34)*pump
    place(at,env*y,gain,pan,.32)

def swipe(at,sec,amp,pan=1):
    t=clock(sec)
    u=t/sec
    k=np.maximum(0,np.sin(u*np.pi))
    sweep=np.exp(-46*(u-.55)**2)
    b=.65*noise(t,130,570)*sweep+.37*noise(t,850,5200)*k**4
    b+=.42*np.sin(tau*(169*t-54*t*t/sec))*sweep
    place(at-.55*sec,b,amp,(2*u-1)*pan,.17)

def bat(at,amp):
    t=clock(.47)
    body=.61*np.sin(tau*582*t)+.52*np.sin(tau*931*t)
    snap=.46*np.sin(tau*2130*t)+.15*np.sin(tau*3974*t)
    y=noise(t,460,10720)*.615*shape(t,.0003,122)+body*shape(t,.00039,50)+snap*shape(t,.0007,34)
    y+=noise(t,156,719)*.29*shape(t,.0003,42)
    place(at,y,.62*amp,-.02,.59)
    place(at+.084,y,.083*amp,.47,.35)

def tap(at,second=False):
    t=clock(.135)
    y=(.66*np.sin(tau*784*t)+.26*np.sin(tau*1568*t)+.17*noise(t,680,5730))*shape(t,.0016,52)
    place(at,y,.39,.17,.15)
    if second:
        place(at+.076,np.sin(tau*1175*t)*shape(t,.001,42),.15,.21,.18)

# D minor. A two-bar motif follows the visits from the tournament to a player.
chords = [
    (38,[50,57,62,65,69],[69,72,77,76,72,69]),
    (34,[46,53,60,62,65],[65,69,72,69,65,60]),
    (41,[53,60,64,65,69],[69,72,76,77,72,69]),
    (36,[48,55,60,64,67],[67,72,76,74,72,67]),
]
for bar in range(16):
    at=bar*2
    root,notes,hooks=chords[bar%4 if bar<14 else (3 if bar==14 else 0)]
    for k,n in enumerate(notes):
        synth(at,n,(-1)**k*(.19+.13*k),.052 if bar<=13 else .063)
    intro=bar in (0,12)
    kicks = [0,6,10] if bar%2==0 else [0,3,8,11]
    if intro:kicks=[0,8]
    if bar==15:kicks=[0]
    for beat in kicks: kick(at+.125*beat,1 if beat==0 else .85)
    for beat in ([] if bar==15 else [4,12] if bar not in (0,12) else [12]):
        snare(at+beat*.125,.954 if beat==12 else .8)
    for beat in range(0,16,2):
        if bar==15 or intro and beat%4==0:continue
        hats(at+.125*beat,.50 if beat%4==0 else .83,beat==14 and bar%2==1)
    if bar in (3,5,7,9,13):
        for beat in (1,7,13,15):
            hats(at+.125*beat,.35)
    if bar in (3,7,11,13):
        for beat in (13,14,15):
            snare(at+.125*beat,.18+.09*(beat-13))
    line = [(0,0,.57),(6,0,.23),(9,12,.21),(11,7,.26),(14,0,.21)]
    if bar%2:line=[(0,0,.32),(3,0,.23),(7,12,.23),(9,7,.22),(11,0,.46)]
    if intro:line=[(0,0,.81),(8,12,.42)]
    if bar==15:line=[(0,0,1.2)]
    for beat,degree,length in line: bass(at+.125*beat+.014,root+degree,length)
    positions=[0,3,6,8,11,14] if bar%2==0 else [0,3,7,8,11,13]
    if bar==15: positions=[0,1,2];hooks=[62,69,74]
    for i,beat in enumerate(positions):
        if intro and i in (1,3):continue
        note=hooks[i]
        key(at+.125*beat,note,.132 if i!=0 else .17,(-1)**i*.29)
        if bar in (6,7,8,9,14) and i in (0,2):key(at+.125*beat,note-12,.137,-.29)
for t in (.025,4,24,28,30):bat(t,.82 if t<25 else .55)
for t in (3.98,11.91,16.44,18.59,21.19,23.98,26,27.89):
    swipe(t,.83 if t in (3.98,23.98) else .61,.266 if t in (3.98,23.98) else .14,-1 if t in (16.44,26,21.19,11.91) else 1)
for t in (5.50,9.50,14.11,18.05,22.03,22.79):
    tap(t,t in (9.50,14.11))
for t in (12.71,14.02):
    tap(t)
swipe(13.28,1.55,.081,-1)
for t in (3.97,11.98,23.98,27.95):
    n=clock(1.22)
    rise=noise(n,471,9790)*np.exp(-4.3*(1.22-n))
    place(t-1.22,rise,.153,.4,.11)
    drop=noise(n,3600,12700)*np.exp(-4.71*n)
    place(t,drop,.106,-.28,.21)

for ch in (0,1):
    t=clock(.75)
    # A short early reflection followed by independent stereo decays.
    ir=noise(t,390,5490)*np.exp(-6.6*t)
    ir[:1600]=0
    ir/=np.linalg.norm(ir)
    wet=signal.fftconvolve(room[:,ch],ir)[:len(mix)]
    mix[:,ch]+=wet*.49
    mix[:,ch]=signal.sosfilt(signal.butter(2,31,btype='highpass',fs=rate,output='sos'),mix[:,ch])

mix=np.tanh(mix*1.29)
mix*=.866/np.abs(mix).max()
mix[:256]*=np.linspace(0,1,256)[:,None]
mix[-48000:]*=np.linspace(1,0,48000)[:,None]**1.3
stats={'seconds':duration,'rate':rate,'channels':2,'bpm':120,'peak_dbfs':float(20*np.log10(np.abs(mix).max())),
       'rms_dbfs':float(10*np.log10(np.mean(mix**2)))}
(out/'score.json').write_text(json.dumps(stats,indent=2)+'\n')
print(stats)
with wave.open(str(out/'score.wav'),'wb') as file:
    file.setparams((2,2,rate,0,'NONE','NONE'))
    file.writeframes((32767*mix).astype('<i2').tobytes())
