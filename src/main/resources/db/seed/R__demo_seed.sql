-- Demo seed for test and demo environments only. Idempotent: every statement converges
-- to the same rows on re-run and never touches business records (bookings, applications,
-- repair orders). Enable with the "seed" Spring profile.
-- All demo accounts share the test password "demo123"; never enable this seed with real users.

INSERT INTO d_user (user_id, display_name, kind, department, password_hash) VALUES
    ('sysadmin',  '系统管理员', 'STAFF',   NULL,  'pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA='),
    ('roomadmin', '教室管理员', 'STAFF',   'cs',  'pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA='),
    ('tech',      '维修员',     'STAFF',   NULL,  'pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA='),
    ('teacher',   '教师',       'STAFF',   'cs',  'pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA='),
    ('student1',  '学生一',     'STUDENT', 'cs',  'pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA='),
    ('student2',  '学生二',     'STUDENT', 'math','pbkdf2$120000$85Sqwasa4w0QFPitQeTokg==$BZfUJPOYx85gNpaofiCVQlxn/eaeQS4xFsZV9N3JWhA=')
ON CONFLICT (user_id) DO UPDATE SET display_name = EXCLUDED.display_name, kind = EXCLUDED.kind,
    department = EXCLUDED.department, password_hash = EXCLUDED.password_hash, active = true;

INSERT INTO d_user_role (user_id, role) VALUES
    ('sysadmin', 'SYSTEM_ADMIN'), ('roomadmin', 'ROOM_ADMIN'), ('tech', 'TECHNICIAN')
ON CONFLICT DO NOTHING;

INSERT INTO d_room (room_id, code, name, department, status, opens_at, closes_at) VALUES
    ('R101', 'R101', '图书馆一楼自习室', NULL, 'ACTIVE', '08:00', '22:00'),
    ('R201', 'R201', '计算机学院自习室', 'cs', 'ACTIVE', '08:00', '22:00')
ON CONFLICT (room_id) DO UPDATE SET code = EXCLUDED.code, name = EXCLUDED.name,
    department = EXCLUDED.department, status = EXCLUDED.status,
    opens_at = EXCLUDED.opens_at, closes_at = EXCLUDED.closes_at;

INSERT INTO d_seat (room_id, seat_id, code, power_outlet, status) VALUES
    ('R101', 'A01', 'R101-A01', true,  'ACTIVE'),
    ('R101', 'A02', 'R101-A02', false, 'ACTIVE'),
    ('R101', 'A03', 'R101-A03', true,  'ACTIVE'),
    ('R101', 'A04', 'R101-A04', false, 'ACTIVE'),
    ('R201', 'B01', 'R201-B01', true,  'ACTIVE'),
    ('R201', 'B02', 'R201-B02', false, 'ACTIVE')
ON CONFLICT (room_id, seat_id) DO UPDATE SET code = EXCLUDED.code,
    power_outlet = EXCLUDED.power_outlet, status = EXCLUDED.status;

INSERT INTO d_room_grant (user_id, room_id, role) VALUES
    ('roomadmin', 'R101', 'ROOM_ADMIN'), ('roomadmin', 'R201', 'ROOM_ADMIN'),
    ('tech', 'R101', 'TECHNICIAN'), ('tech', 'R201', 'TECHNICIAN')
ON CONFLICT DO NOTHING;
