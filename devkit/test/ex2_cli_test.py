"""ทดสอบสคริปต์ `ex2` (ที่ OAKHEN สร้าง) กับเซิร์ฟเวอร์จำลอง 127.0.0.1:18088 ที่จดทุก request
   เรียกผ่าน devkit/test/run_ex2_cli_test.sh :  py -X utf8 -I ex2_cli_test.py <ex2 script> <work dir>"""
import json, os, subprocess, sys, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

PORT = 18088
LOG = []


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _rec(self):
        u = urlparse(self.path)
        n = int(self.headers.get('Content-Length') or 0)
        body = self.rfile.read(n).decode('utf-8') if n else ''
        LOG.append({'method': self.command, 'path': u.path, 'query': {k: v[0] for k, v in parse_qs(u.query).items()},
                    'form': {k: v[0] for k, v in parse_qs(body).items()}, 'token': self.headers.get('X-Token')})
        if u.path == '/api/evmap/list':
            data, ctype = 'id | ชื่อ\nfree1 | ทดสอบ\n'.encode('utf-8'), 'text/plain; charset=utf-8'
        else:
            data, ctype = json.dumps({'result': '✓ mock', 'path': u.path}, ensure_ascii=False).encode('utf-8'), 'application/json'
        self.send_response(200)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = _rec


def main():
    script, work = sys.argv[1], sys.argv[2]
    home = os.path.join(work, 'home')
    os.makedirs(os.path.join(home, '.config', 'ex2'), exist_ok=True)
    with open(os.path.join(home, '.config', 'ex2', 'oakhen-token'), 'w') as f:
        f.write('TESTTOKEN\n')
    srv = ThreadingHTTPServer(('127.0.0.1', PORT), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    env = dict(os.environ, HOME=home, EX2_URL='http://127.0.0.1:%d' % PORT, LC_ALL='C.UTF-8', LANG='C.UTF-8')   # msys แปลง argv ไทยเป็น ? ถ้า locale ไม่ใช่ UTF-8
    env.pop('MSYS_NO_PATHCONV', None)
    fails = 0

    def run(args, env_=None):
        LOG.clear()
        p = subprocess.run([os.environ.get('EX2_TEST_BASH', 'bash'), script] + args, env=env_ or env, capture_output=True, timeout=60)
        return p.returncode, p.stdout.decode('utf-8', 'replace'), p.stderr.decode('utf-8', 'replace'), list(LOG)

    def case(args, method=None, path=None, query=None, form=None, rc=0, expect_none=False, out_has=None, env_=None):
        nonlocal fails
        code, out, err, log = run(args, env_)
        ok, why = True, []
        if code != rc: ok = False; why.append('exit %d != %d' % (code, rc))
        if expect_none:
            if log: ok = False; why.append('ไม่ควรมี request แต่มี %s' % log)
        elif path is not None:
            if len(log) != 1: ok = False; why.append('request %d รายการ: %s' % (len(log), log))
            else:
                r = log[0]
                if r['method'] != method: ok = False; why.append('method %s' % r['method'])
                if r['path'] != path: ok = False; why.append('path %s' % r['path'])
                if r['token'] != 'TESTTOKEN': ok = False; why.append('token %r' % r['token'])
                for k, v in (query or {}).items():
                    if r['query'].get(k) != v: ok = False; why.append('query %s=%r (ต้อง %r)' % (k, r['query'].get(k), v))
                for k, v in (form or {}).items():
                    if r['form'].get(k) != v: ok = False; why.append('form %s=%r (ต้อง %r)' % (k, r['form'].get(k), v))
        if out_has and out_has not in out: ok = False; why.append('output ไม่มี %r: %r' % (out_has, out[:200]))
        if not ok: fails += 1
        print(('ok   ' if ok else 'FAIL ') + 'ex2 ' + ' '.join(args) + ('' if ok else '   ' + '; '.join(why) + ' | err=' + err[:200]))

    def cmd(kind, value): return dict(method='POST', path='/api/cmd', form={'kind': kind, 'value': value})

    case(['status'], 'GET', '/api/live')
    case(['trips'], 'GET', '/api/summary')
    case(['apps'], 'GET', '/api/apps')
    case(['now'], expect_none=True, out_has='20')
    case(['ac', 'on'], **cmd('ac', 'on'))
    case(['ac', 'off'], **cmd('ac', 'off'))
    case(['temp', '24'], **cmd('temp', '24'))
    case(['temp', '22.5'], **cmd('temp', '22.5'))
    case(['fan', '3'], **cmd('fan', '3'))
    case(['mode', 'eco'], **cmd('mode', 'eco'))
    case(['regen', 'high'], **cmd('regen', 'high'))
    case(['media', 'next'], **cmd('media', 'next'))
    case(['open', 'ยูทูป'], **cmd('open', 'ยูทูป'))
    case(['open', 'YouTube', 'Music'], **cmd('open', 'YouTube Music'))
    case(['split', 'last'], **cmd('split', 'last'))
    case(['split', 'YouTube|Maps'], **cmd('split', 'YouTube|Maps'))
    case(['nav', 'สยามพารากอน'], **cmd('nav', 'สยามพารากอน'))
    case(['nav', '13.7563,100.5018'], **cmd('nav', '13.7563,100.5018'))
    case(['nav', 'หัวหิน', 'ประจวบคีรีขันธ์'], **cmd('nav', 'หัวหิน ประจวบคีรีขันธ์'))
    case(['nav'], rc=2, expect_none=True)
    case(['charger'], **cmd('charger', 'x'))
    case(['plan', 'เชียงใหม่'], **cmd('plan', 'เชียงใหม่'))
    case(['chargers'], 'GET', '/api/evmap/list', query={'available': '0', 'dc': '0', 'km': '25', 'limit': '8'}, out_has='free1')
    case(['chargers', 'available'], 'GET', '/api/evmap/list', query={'available': '1', 'dc': '0', 'km': '25'})
    case(['chargers', 'available', 'dc', '40'], 'GET', '/api/evmap/list', query={'available': '1', 'dc': '1', 'km': '40'})
    case(['chargers', 'dc', '10'], 'GET', '/api/evmap/list', query={'available': '0', 'dc': '1', 'km': '10'})
    case(['charger-nav', 'nearest-available'], 'POST', '/api/evmap/pick', form={'which': 'nearest-available'})
    case(['charger-nav', 'nearest-dc'], 'POST', '/api/evmap/pick', form={'which': 'nearest-dc'})
    case(['charger-nav', 'EA123'], 'POST', '/api/evmap/pick', form={'which': 'EA123'})
    case(['charger-nav'], rc=2, expect_none=True)
    case(['camera', '360'], 'POST', '/api/camera')
    case(['camera'], rc=2, expect_none=True)
    case(['camera', 'front'], rc=2, expect_none=True)
    case(['usb', 'on'], 'POST', '/api/usb', form={'on': '1'})
    case(['usb', 'off'], 'POST', '/api/usb', form={'on': '0'})
    case(['usb', 'maybe'], rc=2, expect_none=True)
    case(['help'], expect_none=True, out_has='ex2 chargers')
    case([], expect_none=True, out_has='ex2 nav')
    # ไม่มีคำสั่งขับเคลื่อน/ประตู/หน้าต่างในสคริปต์
    case(['gear', 'D'], expect_none=True, out_has='ex2 status')
    case(['door', 'open'], expect_none=True, out_has='ex2 status')
    # EX2_URL ที่ไม่ใช่ loopback ต้องถูกเมิน (กัน token รั่วไปที่อื่น)
    code, out, err, log = run(['status'], dict(env, EX2_URL='http://evil.example.com:18088'))
    bad = bool(log)
    if bad: fails += 1
    print(('FAIL ' if bad else 'ok   ') + 'EX2_URL ภายนอก loopback ถูกเมิน (ไม่มี request ถึง mock) out=' + out.strip()[:60])
    # ไม่มี token file → ออก 1
    env2 = dict(env, HOME=os.path.join(work, 'nohome'))
    code, out, err, log = run(['status'], env2)
    bad = code != 1 or log
    if bad: fails += 1
    print(('FAIL ' if bad else 'ok   ') + 'ไม่มี token → exit 1: ' + out.strip()[:60])
    # server ล่ม → ข้อความไม่ตอบ ไม่ค้าง
    srv.shutdown(); srv.server_close()
    code, out, err, log = run(['status'])
    bad = 'ไม่ตอบ' not in out
    if bad: fails += 1
    print(('FAIL ' if bad else 'ok   ') + 'server ปิด → ข้อความ ไม่ตอบ: ' + out.strip()[:60])
    print('ผ่านทั้งหมด' if fails == 0 else 'ไม่ผ่าน %d ข้อ' % fails)
    sys.exit(1 if fails else 0)


main()
