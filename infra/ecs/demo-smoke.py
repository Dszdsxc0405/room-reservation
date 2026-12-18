import argparse
from datetime import datetime, timedelta, timezone
from http.cookiejar import CookieJar
import json
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, build_opener, HTTPCookieProcessor
from uuid import uuid4

parser = argparse.ArgumentParser(description='Exercise the four demo flows on a fresh, isolated database.')
parser.add_argument('origin', help='Loopback URL for the isolated CI deployment')
args = parser.parse_args()
if not args.origin.startswith('http://127.0.0.1:'):
    parser.error('Run the state-changing smoke test against an isolated loopback deployment')
BASE = args.origin.rstrip('/') + '/api/demo'
def client():
    return build_opener(HTTPCookieProcessor(CookieJar()))

def call(opener, path, payload=None, expected=200, method=None):
    method = method or ('POST' if payload is not None else 'GET')
    req = Request(BASE + path, json.dumps(payload).encode() if payload is not None else None,
                  {'Content-Type': 'application/json', 'X-Demo-Request': '1'}, method=method)
    try:
        with opener.open(req, timeout=5) as response:
            status = response.status
            content = response.read()
    except HTTPError as error:
        status = error.code
        content = error.read()
    assert status == expected, (method, path, expected, status, content)
    return json.loads(content) if content else None

def login(who):
    opener = client()
    assert call(opener, '/session', {'username': who, 'password': 'demo'})['id'] == who
    return opener

def new_id():
    return str(uuid4())

def seats(opener, slot, outlet=False):
    return call(opener, '/seats?' + urlencode(slot | {'outlet': str(outlet).lower()}))

def book(opener, slot, seat='A01', **kwargs):
    return call(opener, '/bookings', slot | {'roomId': 'library', 'seatId': seat}, **kwargs)

def review(opener, application, stage, expected=200):
    return call(opener, f'/applications/{application}/review', {'stage': stage, 'approve': True}, expected)

def repair(opener, order, action, payload=None, expected=200):
    return call(opener, f'/repairs/{order}/{action}', payload or {}, expected)

call(client(), '/bookings', expected=401)
alice, bob = login('student'), login('student2')
room_admin, system_admin, tech = map(login, ['room-admin', 'system-admin', 'technician'])
catalog_time = call(alice, '/catalog')['now'].replace('Z', '+00:00')
today = datetime.fromisoformat(catalog_time).astimezone(timezone(timedelta(hours=8))).date()
def slot(start, end):
    return {'start': f'{today}T{start}:00:00+08:00', 'end': f'{today}T{end}:00:00+08:00'}

ten, eleven, noon = slot(10, 11), slot(11, 12), slot(12, 13)
assert {s['seatId'] for s in seats(alice, ten, True)} >= {'A01', 'A03', 'B01'}
assert 'B01' not in {s['seatId'] for s in seats(bob, ten, True)}
checked = book(alice, ten)['id']
no_show = book(bob, ten, 'A02')['id']
assert book(bob, ten, 'A03', expected=409)['code'] == 'OCCUPIED'
assert call(bob, f'/bookings/{checked}/check-in', {'code': 'wrong'}, 404)['code'] == 'NOT_FOUND'
print('BP-01: eligibility, outlet filter, booking, overlap and ownership passed', flush=True)

app_id = new_id()
app = call(alice, '/applications', eleven | {
    'operationId': app_id, 'roomId': 'library', 'purpose': '讨论与复习'})
assert app['state'] == 'ROOM_REVIEW'
impact = book(bob, eleven)['id']
review(alice, app_id, 'ROOM_REVIEW', 403)
assert review(room_admin, app_id, 'ROOM_REVIEW')['state'] == 'SYSTEM_REVIEW'
assert review(system_admin, app_id, 'SYSTEM_REVIEW')['state'] == 'APPROVED'
assert review(system_admin, app_id, 'SYSTEM_REVIEW')['state'] == 'APPROVED'
rows = call(bob, '/bookings')
assert next(row for row in rows if row['id'] == impact)['cancelReason'] == 'M2_APPROVAL'
assert all(row['roomId'] != 'library' for row in seats(alice, eleven))
print('BP-06: two-stage review blocks room, cancels conflict, rejects wrong role and replays safely', flush=True)

call(alice, '/management/codes?room=library', expected=403)
codes = call(room_admin, '/management/codes?room=library')
assert len(codes) == 1 and codes[0]['useDate'] == str(today)
booking_code = codes[0]['value']
assert booking_code != call(system_admin, '/management/codes?room=science')[0]['value']
assert call(alice, f'/bookings/{checked}/check-in', {'code': booking_code}, 409)['code'] == 'OUTSIDE_WINDOW'
call(alice, '/clock', {'minutes': 5})
assert call(alice, f'/bookings/{checked}/check-in', {'code': 'wrong'}, 409)['code'] == 'INVALID_CODE'
assert call(alice, f'/bookings/{checked}/check-in', {'code': booking_code})['status'] == 'CHECKED_IN'
call(alice, '/clock', {'minutes': 21})
assert next(row for row in call(bob, '/bookings') if row['id'] == no_show)['violationAt']
assert next(row for row in call(alice, '/bookings') if row['id'] == checked)['status'] == 'ACTIVE'
print('BP-02: time and code validation, successful check-in, no-show and violation passed', flush=True)

seat_report = new_id()
assert call(alice, '/repairs', {
    'operationId': seat_report, 'roomId': 'library', 'seatId': 'A03', 'description': 'A03 插座故障'})['state'] == 'REPORTED'
assert next(row for row in call(alice, '/applications') if row['id'] == app_id)['state'] == 'APPROVED'
assert {row['seatId'] for row in seats(alice, noon)} >= {'A01', 'A02'}
assert 'A03' not in {row['seatId'] for row in seats(alice, noon)}

room_report = new_id()
assert call(alice, '/repairs', {
    'operationId': room_report, 'roomId': 'library', 'description': '空调故障'})['state'] == 'REPORTED'
assert next(row for row in call(alice, '/applications') if row['id'] == app_id)['state'] == 'CANCELLED'
assert all(row['roomId'] != 'library' for row in seats(alice, noon))
repair(alice, room_report, 'assign', {'technician': 'technician'}, 403)
assert repair(room_admin, room_report, 'assign', {'technician': 'technician'})['state'] == 'ASSIGNED'
repair(tech, room_report, 'start', expected=409)
call(tech, '/clock', {'minutes': 60})
assert repair(tech, room_report, 'start')['state'] == 'REPAIRING'
assert repair(tech, room_report, 'complete', {'detail': '更换配件'})['state'] == 'AWAITING_ACCEPTANCE'
assert repair(room_admin, room_report, 'inspect', {'passed': True, 'detail': '设备验收通过'})['state'] == 'ACCEPTED'
assert repair(alice, room_report, 'evaluate', {'detail': '已恢复'})['history'][-1]['action'] == 'EVALUATE'
assert 'A03' not in {row['seatId'] for row in seats(alice, noon)}
assert 'A01' in {row['seatId'] for row in seats(alice, noon)}
assert repair(alice, seat_report, 'cancel')['state'] == 'CANCELLED'
assert 'A03' in {row['seatId'] for row in seats(alice, noon)}
for _ in range(12):
    msgs = call(bob, '/inbox')
    if len(msgs) >= 3:
        break
    time.sleep(.5)
assert len(msgs) == 3, msgs
assert sum('10 分钟' in msg['text'] for msg in msgs) == 1
stats_url = '/management/bookings?' + urlencode({'room': 'library', 'date': today})
call(alice, stats_url, expected=403)
stats = call(room_admin, stats_url)
assert (stats['total'], stats['cancelled'], stats['checkedIn'], stats['violations'], stats['checkInRate']) == (3, 2, 1, 1, .5), stats
print('BP-07: scoped restriction, room approval cancellation, protected use, repair, source release and inbox passed', flush=True)

# The web-demo session and student search must consume the same D facts.
call(alice, '/management', expected=403)
assert call(system_admin, '/management')['systemAdmin']
assert not call(room_admin, '/management')['systemAdmin']
assert 'A02' not in {row['seatId'] for row in seats(alice, noon, True)}
change = {'operationId': new_id(), 'action': 'UPDATE_SEAT', 'roomId': 'library',
          'seatId': 'A02', 'code': 'A02', 'powerOutlet': True}
call(room_admin, '/management', change)
assert 'A02' in {row['seatId'] for row in seats(alice, noon, True)}
call(room_admin, '/management', change | {'operationId': new_id(), 'powerOutlet': False})
print('BP-03/05: management permissions and live outlet filtering passed', flush=True)

# A staff member keeps applicant rights when they also have an administrative role.
own = new_id()
call(room_admin, '/applications', slot(14, 15) | {
    'operationId': own, 'roomId': 'library', 'purpose': '备课'})
assert own in {row['id'] for row in call(room_admin, '/applications?mine=true')}
assert own in {row['id'] for row in call(room_admin, '/applications')}
call(room_admin, f'/applications/{own}/withdraw', {})

# An earlier booking gets both reminders, even when the demo clock jumps over the exact minute.
book(alice, noon, 'A01')
call(alice, '/clock', {'minutes': 29})
call(alice, '/clock', {'minutes': 25})
call(alice, '/clock', {'minutes': 1})
for _ in range(12):
    texts = [msg['text'] for msg in call(alice, '/inbox')]
    if any('10 分钟' in text for text in texts):
        break
    time.sleep(.5)
assert sum('将在 15 分钟' in text for text in texts) == 1, texts
assert sum('10 分钟' in text for text in texts) == 1, texts

# 12:11 to 23:55. A 00:00 booking must use tomorrow's code in the early check-in window.
call(room_admin, '/management', {'operationId': new_id(), 'roomId': 'library', 'action': 'HOURS',
                                 'opensAt': '00:00', 'closesAt': '22:00'})
tomorrow = today + timedelta(days=1)
midnight = {'start': f'{tomorrow}T00:00:00+08:00', 'end': f'{tomorrow}T01:00:00+08:00'}
night = book(alice, midnight)['id']
call(alice, '/clock', {'minutes': 704})
codes = call(room_admin, '/management/codes?room=library')
assert len(codes) == 2 and codes[0]['value'] == booking_code and codes[1]['useDate'] == str(tomorrow)
assert call(alice, f'/bookings/{night}/check-in', {'code': booking_code}, 409)['code'] == 'INVALID_CODE'
assert call(alice, f'/bookings/{night}/check-in', {'code': codes[1]['value']})['status'] == 'CHECKED_IN'
call(alice, '/clock', {'minutes': 5})
assert call(room_admin, '/management/codes?room=library') == codes[1:]
print('BP-02/06: both reminders, cross-day code rollover and additional staff roles passed', flush=True)
