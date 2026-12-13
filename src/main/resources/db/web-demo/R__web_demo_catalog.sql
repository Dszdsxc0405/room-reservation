-- Only the isolated web-demo profile authenticates these demo identities.
INSERT INTO d_user (user_id,display_name,kind,department,password_hash) VALUES
    ('student','陈同学','STUDENT','计算机学院','disabled'),
    ('student2','林同学','STUDENT','外语学院','disabled'),
    ('staff','周老师','STAFF',NULL,'disabled'),
    ('room-admin','教室管理员','STAFF',NULL,'disabled'),
    ('system-admin','系统管理员','STAFF',NULL,'disabled'),
    ('technician','维修员','STAFF',NULL,'disabled')
ON CONFLICT DO NOTHING;

INSERT INTO d_user_role VALUES ('system-admin','SYSTEM_ADMIN'),('room-admin','ROOM_ADMIN'),
    ('technician','TECHNICIAN') ON CONFLICT DO NOTHING;

INSERT INTO d_room(room_id,code,name,department,opens_at,closes_at) VALUES
    ('library','library','图书馆自习室',NULL,'08:00','22:00'),
    ('science','science','计算机学院自习室','计算机学院','08:00','22:00')
ON CONFLICT DO NOTHING;

INSERT INTO d_seat(room_id,seat_id,code,power_outlet) VALUES
    ('library','A01','A01',true),('library','A02','A02',false),('library','A03','A03',true),
    ('science','B01','B01',true),('science','B02','B02',false)
ON CONFLICT DO NOTHING;

INSERT INTO d_room_grant VALUES
    ('room-admin','library','ROOM_ADMIN'),('room-admin','science','ROOM_ADMIN'),
    ('technician','library','TECHNICIAN'),('technician','science','TECHNICIAN')
ON CONFLICT DO NOTHING;
