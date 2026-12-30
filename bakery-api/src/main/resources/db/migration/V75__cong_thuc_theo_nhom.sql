-- V75 (29/BE-2): mức xem công thức theo vai trò × nhóm sản phẩm (D4, D5).
-- Không có dòng = NONE (không thấy). item_group_id NULL = món chưa có nhóm. Admin luôn FULL, không cần dòng.
CREATE TABLE IF NOT EXISTS role_recipe_group (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    role_id       UUID        NOT NULL REFERENCES user_role (id) ON DELETE CASCADE,
    item_group_id UUID        REFERENCES item_group (id) ON DELETE CASCADE,
    level         VARCHAR(20) NOT NULL CHECK (level IN ('NONE', 'INGREDIENTS', 'FULL')),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Mỗi (vai trò, nhóm) một dòng; NULL gom vào một khóa riêng. Chỉ mục bắt đầu bằng role_id nên cũng phục vụ tra theo vai trò.
CREATE UNIQUE INDEX IF NOT EXISTS uq_role_recipe_group
    ON role_recipe_group (role_id, COALESCE(item_group_id, '00000000-0000-0000-0000-000000000000'::uuid));

-- Không ai mất quyền xem: vai trò đang có RECIPES:VIEW → FULL cho mọi nhóm hiện có và cho món chưa có nhóm.
-- RECIPES:VIEW giữ nguyên, làm quyền vào màn Công thức. Nhóm tạo sau này mặc định NONE (không có dòng).
INSERT INTO role_recipe_group (role_id, item_group_id, level)
SELECT rp.role_id, g.id, 'FULL'
  FROM role_permission rp
  CROSS JOIN item_group g
 WHERE rp.screen_code = 'RECIPES' AND rp.action_code = 'VIEW'
ON CONFLICT DO NOTHING;

INSERT INTO role_recipe_group (role_id, item_group_id, level)
SELECT rp.role_id, NULL, 'FULL'
  FROM role_permission rp
 WHERE rp.screen_code = 'RECIPES' AND rp.action_code = 'VIEW'
ON CONFLICT DO NOTHING;
