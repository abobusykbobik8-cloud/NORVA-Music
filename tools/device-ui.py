import os,re,subprocess,sys,time,xml.etree.ElementTree as ET
ADB=os.environ.get('ADB','adb')
def adb(*args, raw=False):
    data=subprocess.check_output([ADB,*args], stderr=subprocess.DEVNULL,timeout=65)
    return data if raw else data.decode(errors='replace')
def tree():
    path = '/data/local/tmp/norva-ui.xml'
    for _ in range(8):
        try:
            adb('shell', 'rm', '-f', path)
            adb('shell', 'uiautomator', 'dump', path)
            return ET.fromstring(adb('exec-out', 'cat', path))
        except (ET.ParseError, subprocess.CalledProcessError):
            time.sleep(2)
    raise RuntimeError('Android UI hierarchy not available')
def dump():
    for node in tree().iter('node'):
        a=node.attrib
        if a.get('text') or a.get('content-desc') or a.get('clickable')=='true':
            print(a['bounds'], a['text'], a['content-desc'], a['resource-id'])
def tap(value, bottom=False):
    candidates = [n for n in tree().iter('node') if value in (n.attrib.get('text'),n.attrib.get('content-desc'))]
    if not candidates: raise RuntimeError(f'Missing UI control {value}')
    chosen = max(candidates, key=lambda n: int(re.findall(r'\d+',n.attrib['bounds'])[1])) if bottom else candidates[0]
    x0,y0,x1,y1=map(int,re.findall(r'\d+',chosen.attrib['bounds']))
    adb('shell','input','tap',str((x0+x1)//2),str((y0+y1)//2))
def capture(filename):
    data=adb('exec-out','screencap','-p',raw=True)
    assert data.startswith(b'\x89PNG')
    with open(filename,'wb') as f: f.write(data)
if __name__=='__main__':
    args=iter(sys.argv[1:])
    for action in args:
        if action=='dump': dump()
        elif action=='tap': tap(next(args))
        elif action=='tapbottom': tap(next(args), bottom=True)
        elif action=='shot': capture(next(args))
        elif action=='wait': time.sleep(float(next(args)))
        else: raise RuntimeError(action)
