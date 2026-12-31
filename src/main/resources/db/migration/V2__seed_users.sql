-- V2：示例脚本和测试用的演示身份（不存任何密钥）。
INSERT INTO app_user (id, name, status) VALUES
    ('alice', 'Alice Admin', 'ACTIVE'),
    ('bob', 'Bob Editor', 'ACTIVE'),
    ('carol', 'Carol Viewer', 'ACTIVE')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_role (user_id, role_id) VALUES
    ('alice', 'admin'),
    ('alice', 'editor'),
    ('bob', 'editor'),
    ('carol', 'viewer')
ON CONFLICT (user_id, role_id) DO NOTHING;
