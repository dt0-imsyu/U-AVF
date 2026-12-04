#!/usr/bin/python3
"""Production installed/Live/installer UVF1 AVC service; same UIN1 input.

No benchmark window, HTTP dependency, watchdog or user-data modification.
Bounded raw queue; encoded reference frames are never dropped.
"""
import collections
import ctypes
import importlib.util
import os
from pathlib import Path
import pwd
import re
import runpy
import select
import signal
import socket
import struct
import subprocess
import sys
import threading
import time

HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('frame_input',str(HERE/'winavf-frame-bridge.py'))
bridge=importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

if '--session' not in sys.argv:
    # Discover the real GDM session while privileged; never create a second
    # system-service GNOME session (which breaks logind/Snap).
    env=None
    for _ in range(180):
        env=bridge.find_display(allow_greeter=True)
        if env:
            candidate_uid=int(env['XDG_RUNTIME_DIR'].rsplit('/',1)[1])
            candidate_account=pwd.getpwuid(candidate_uid)
            if (1000 <= candidate_uid < 60000 or
                    (candidate_uid > 0 and candidate_account.pw_name == 'gdm')):
                break
        env=None
        time.sleep(1)
    if not env: raise RuntimeError('No GDM greeter or authenticated X11 session')
    uid=int(env['XDG_RUNTIME_DIR'].rsplit('/',1)[1])
    account=pwd.getpwuid(uid)
    if uid==0: raise RuntimeError('Refusing root desktop capture')
    units=subprocess.check_output(['systemctl','list-units','--type=service','--state=active','--plain','--no-legend'],text=True)
    raw=[line.split()[0] for line in units.splitlines() if line.split() and line.split()[0].startswith('winavf-frame@')]
    if raw: subprocess.run(['systemctl','stop',*raw],check=True)
    if os.geteuid()==0:
        os.initgroups(account.pw_name,account.pw_gid)
        os.setgid(account.pw_gid)
        os.setuid(uid)
    env['HOME']=account.pw_dir
    os.execve('/usr/bin/python3',['python3',str(Path(__file__).resolve()),'--session'],env)

import gi
gi.require_version('Gst','1.0')
from gi.repository import Gst, GLib
Gst.init(None)
stop=threading.Event()
for sig in (signal.SIGTERM,signal.SIGINT): signal.signal(sig,lambda *_:stop.set())
stream=socket.socket(fileno=os.dup(0))
stream.settimeout(2)
DISPLAY_SIZES={(1280,800),(1920,1080),(1920,1200)}
SIZE_REPLY=struct.Struct('<4sHH')
width,height=1920,1200
def header(kind,sequence,length=0,stamp=0,flags=0):
    return struct.pack('<4sHHIIIHHQII',b'UVF1',1,kind,1,1,sequence,width,height,stamp,length,flags)
stream.sendall(header(4,0,flags=int.from_bytes(b'SIZE','little')))
reply=bytearray()
while len(reply)<8:
    part=stream.recv(8-len(reply))
    if not part: raise EOFError('No clock handshake')
    reply.extend(part)

def requested_display_size():
    # Legacy Android replies with only the timestamp. Do not consume UIN1
    # input queued by a legacy host, or wait indefinitely for the extension.
    deadline=time.monotonic()+0.5
    while time.monotonic()<deadline:
        if not select.select([stream],[],[],max(0,deadline-time.monotonic()))[0]:
            break
        data=stream.recv(SIZE_REPLY.size,socket.MSG_PEEK)
        if not data or not b'SIZE'.startswith(data[:min(4,len(data))]):
            break
        if len(data)==SIZE_REPLY.size:
            _,w,h=SIZE_REPLY.unpack(stream.recv(SIZE_REPLY.size,socket.MSG_WAITALL))
            if (w,h) not in DISPLAY_SIZES: raise RuntimeError('Rejected UVF1 display size')
            return w,h
        time.sleep(0.005)
    return 1920,1200

requested_size=requested_display_size()
# The handshake precedes input publication on Android: no UIN1 bytes can be
# mistaken for the clock response. Input keeps the proven blocking stdin reader;
# outgoing video uses MSG_DONTWAIT with a total 2-second deadline independently.
stream.settimeout(None)
def send_packet(packet):
    remaining=memoryview(packet)
    deadline=time.monotonic()+2
    while remaining:
        if stop.is_set() or time.monotonic()>deadline: raise TimeoutError('Encoded output backpressure')
        try:
            sent=stream.send(remaining,socket.MSG_DONTWAIT)
            if not sent: raise EOFError('Encoded socket closed')
            remaining=remaining[sent:]
        except BlockingIOError:
            select.select([],[stream],[],min(.1,max(0,deadline-time.monotonic())))
def read_input():
    # Reuse the session selected before dropping privileges. The GDM account
    # cannot reliably rediscover the Xorg processes used by the capture.
    try: bridge.input_loop(session_env=os.environ.copy())
    finally: stop.set()
if not ctypes.CDLL('libX11.so.6').XInitThreads():
    raise RuntimeError('Xlib thread initialization failed')
threading.Thread(target=read_input,daemon=True,name='uavf-input').start()

# Apply only an advertised mode in the authenticated X11 session. If the
# requested mode is absent, report the actual supported mode in each AU.
def current_geometry(modes):
    current=re.search(r'current (\d+) x (\d+)',modes.splitlines()[0])
    if not current: raise RuntimeError('X11 did not report screen geometry')
    return tuple(map(int,current.groups()))

modes=subprocess.check_output(['xrandr','--current'],text=True,timeout=5)
width,height=current_geometry(modes)
software_capture=os.environ.get('UAVF_ENCODED_KEEP_NATIVE_MODE') == '1'
if software_capture:
    # On AVF platform-default 2D, a RandR mode change can stall Xorg itself.
    if (width,height) not in DISPLAY_SIZES | {(1024,768)}:
        raise RuntimeError(f'Unsupported native UVF1 geometry: {width}x{height}')
    print(f'ENCODED_NATIVE_MODE={width}x{height}',file=sys.stderr,flush=True)
else:
    outputs=re.split(r'(?m)(?=^\S+ (?:dis)?connected\b)',modes)
    output=next(section for section in outputs if ' connected primary' in section.splitlines()[0]
                or ' connected ' in section.splitlines()[0])
    supported=set(re.findall(r'(?m)^\s+(\d+x\d+)\s',output))
    desired='%dx%d'%requested_size
    if desired not in supported:
        desired='1920x1200' if (width,height) not in DISPLAY_SIZES else f'{width}x{height}'
    if desired in supported and desired != f'{width}x{height}':
        subprocess.run(['xrandr','--output',output.split()[0],'--mode',desired],check=True,timeout=5)
        width,height=current_geometry(subprocess.check_output(['xrandr','--current'],text=True,timeout=5))
    if (width,height) not in DISPLAY_SIZES: raise RuntimeError('No supported UVF1 screen geometry')

input_format='BGRA' if software_capture else 'I420'
conversion='! videoconvert ! video/x-raw,format=I420,colorimetry=bt601 ' if software_capture else ''
pipeline=Gst.parse_launch(
    'appsrc name=source is-live=true format=time block=false max-buffers=1 leaky-type=downstream '
    f'! video/x-raw,format={input_format},width={width},height={height},framerate=0/1 '
    + conversion +
    '! queue max-size-buffers=1 max-size-bytes=0 max-size-time=0 leaky=downstream '
    '! x264enc name=encoder tune=zerolatency speed-preset=ultrafast threads=4 '
    'sliced-threads=true byte-stream=true key-int-max=60 pass=qual quantizer=25 bitrate=32000 '
    'option-string="rc-lookahead=0:sync-lookahead=0:bframes=0" '
    '! video/x-h264,stream-format=byte-stream,alignment=au '
    '! appsink name=encoded emit-signals=true max-buffers=1 drop=false sync=false enable-last-sample=false')
origin=time.monotonic_ns()
pending=collections.deque(maxlen=120)
counts={'captured':0,'sent':0,'bytes':0}
times={}
def submitted(pad,info):
    b=info.get_buffer()
    if b:
        if len(pending)>=120:
            stop.set()
            return Gst.PadProbeReturn.DROP
        pending.append(times.pop(b.pts,time.monotonic_ns()))
    return Gst.PadProbeReturn.OK
pipeline.get_by_name('encoder').get_static_pad('sink').add_probe(Gst.PadProbeType.BUFFER,submitted)
def encoded(sink):
    sample=sink.emit('pull-sample')
    b=sample.get_buffer()
    ok,data=b.map(Gst.MapFlags.READ)
    if not ok: stop.set(); return Gst.FlowReturn.ERROR
    try:
        if stop.is_set(): return Gst.FlowReturn.FLUSHING
        if not pending: raise RuntimeError('AU without source stamp')
        stamp=pending.popleft()
        payload=bytes(data.data)
        if not payload or len(payload)>4*1024*1024: raise RuntimeError('Invalid AVC AU size')
        send_packet(header(2,counts['sent'],len(payload),stamp//1000)+payload)
        counts['sent']+=1; counts['bytes']+=len(payload)
        return Gst.FlowReturn.OK
    except Exception as error:
        print('ENCODED_STREAM_ERROR='+str(error),file=sys.stderr,flush=True)
        stop.set(); return Gst.FlowReturn.ERROR
    finally: b.unmap(data)
pipeline.get_by_name('encoded').connect('new-sample',encoded)
source=pipeline.get_by_name('source')
def captured(data,stamp):
    if stop.is_set(): return
    pts=stamp-origin
    times[pts]=stamp
    while len(times)>120: del times[min(times)]
    b=Gst.Buffer.new_allocate(None,len(data),None)
    b.fill(0,data); b.pts=pts; b.dts=pts
    counts['captured']+=1
    if source.emit('push-buffer',b)!=Gst.FlowReturn.OK: stop.set()
def capture():
    capture_env=os.environ.copy()
    capture_env['UAVF_CAPTURE_SIZE']=f'{width}x{height}'
    if software_capture:
        capture_env['UAVF_CAPTURE_COMPOSITE_OVERLAY']='1'
    child=bridge.capture_supervisor('raw-session' if software_capture else 'encoded',env=capture_env)
    try:
        while not stop.is_set():
            if software_capture:
                if stop.wait(1/30):
                    break
                data,stamp=child.next_frame(request=True, wait_for_recovery=False)
                if len(data)!=8+width*height*4 or struct.unpack_from('<II',data)!=(width,height):
                    raise RuntimeError('CAPTURE_CHILD_BGRA_GEOMETRY_CHANGED')
                data=data[8:]
            else:
                data,stamp=child.next_frame()
                if len(data)!=width*height*3//2:
                    raise RuntimeError('CAPTURE_CHILD_I420_SIZE_INVALID')
            captured(data,stamp)
    except Exception as error:
        print('ENCODED_CAPTURE_ERROR='+str(error),file=sys.stderr,flush=True)
    finally:
        child.close()
        stop.set()

pipeline.set_state(Gst.State.PLAYING)
worker=threading.Thread(target=capture,name='uavf-gpu-capture')
worker.start()
capture_backend='X11_BGRA' if software_capture else 'GPU_I420'
print(f'ENCODED_RUNTIME_READY={capture_backend}_X264_UVF1_{width}x{height}_INPUT_UIN1',file=sys.stderr,flush=True)
try:
    previous=dict(counts); before=time.monotonic()
    while not stop.wait(5):
        now=time.monotonic(); dt=now-before
        print('ENCODED_PERF capture_fps=%.2f sent_fps=%.2f Mbps=%.2f pending=%d'%(
            (counts['captured']-previous['captured'])/dt,
            (counts['sent']-previous['sent'])/dt,
            (counts['bytes']-previous['bytes'])*8/dt/1e6,len(pending)),file=sys.stderr,flush=True)
        previous=dict(counts); before=now
        message=pipeline.get_bus().pop_filtered(Gst.MessageType.ERROR)
        if message: raise RuntimeError(str(message.parse_error()))
finally:
    stop.set()
    try: stream.shutdown(socket.SHUT_RDWR)
    except OSError: pass
    worker.join(3)
    pipeline.set_state(Gst.State.NULL)
    stream.close()
