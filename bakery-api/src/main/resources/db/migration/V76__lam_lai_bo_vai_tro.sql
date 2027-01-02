-- 31a: làm lại bộ vai trò, tách Kho Tổng và cửa hàng (D1, D2, D4, D6).
-- Viết theo MÃ vai trò, chạy lại được: vai trò đã có thì không tạo / không chép quyền lại, dòng đã có thì bỏ qua.
-- Không xóa tài khoản nào (Admin xóa tài khoản test sau khi cập nhật). Không đụng vai trò tự tạo (is_system = false).

-- 1. Vai trò cửa hàng mới: chép quyền + quyền xem công thức theo nhóm từ vai trò nguồn (CHỈ khi vai trò mới được tạo ở lần chạy này).
--    D8 (khách 2027-01-01): Kho Chính không có quản lý kho; Cửa hàng trưởng quản lý toàn cửa hàng nên STORE_MANAGER = HỢP quyền của
--    SHOP_MANAGER + KITCHEN_MANAGER + quyền "trước 28" của MAIN_MANAGER (hoặc TONG_MANAGER nếu đã đổi mã; bỏ 5 màn của 28).
--    role_recipe_group của STORE_MANAGER chép từ KITCHEN_MANAGER.
DO $$
DECLARE
  v        RECORD;
  src_id   uuid;
  rrg_id   uuid;
  new_id   uuid;
  tong_only CONSTANT text[] := ARRAY['PURCHASE_FLOW', 'SUPPLIER_RETURNS', 'PROCESSING', 'ITEM_ASSIGN', 'ITEMS_SEMI'];
BEGIN
  FOR v IN
    SELECT * FROM (VALUES
      ('STORE_MANAGER',    'Cửa hàng trưởng', 'Cửa hàng trưởng: quản lý toàn cửa hàng (bánh mì, phòng lạnh, bán hàng, kho)', 'SHOP_MANAGER',  'MAIN,KITCHEN,COLD,WIP_CH1,SHOP', true),
      ('STORE_WH_STAFF',   'NV Kho Chính',    'Nhân viên Kho Chính của cửa hàng: không duyệt',            'MAIN_STAFF',      'MAIN',                           true),
      ('BREAD_STAFF',      'NV Bánh mì',      'Nhân viên bộ phận bánh mì',                                'KITCHEN_STAFF',   'KITCHEN,WIP_CH1',                true),
      ('COLD_STAFF',       'NV Phòng lạnh',   'Nhân viên bộ phận phòng lạnh',                             'KITCHEN_STAFF',   'COLD,WIP_CH1',                   true),
      ('SALES_STAFF',      'NV Bán hàng',     'Nhân viên bán hàng',                                       'SHOP_STAFF',      'SHOP',                           false)
    ) AS t(code, name, descr, src, dwc, pbs)
  LOOP
    IF EXISTS (SELECT 1 FROM user_role WHERE code = v.code) THEN
      CONTINUE;
    END IF;
    SELECT id INTO src_id FROM user_role WHERE code = v.src;
    IF src_id IS NULL THEN
      RAISE EXCEPTION 'V76: không có vai trò nguồn % để chép quyền cho %', v.src, v.code;
    END IF;
    rrg_id := src_id;

    INSERT INTO user_role (code, name, description, status, approval_status, approved_at, is_system,
                           default_warehouse_codes, price_by_supplier)
    VALUES (v.code, v.name, v.descr, 'ACTIVE', 'APPROVED', now(), true, v.dwc, v.pbs)
    RETURNING id INTO new_id;

    INSERT INTO role_permission (role_id, screen_code, action_code)
    SELECT new_id, rp.screen_code, rp.action_code FROM role_permission rp WHERE rp.role_id = src_id
    ON CONFLICT DO NOTHING;

    IF v.code = 'STORE_MANAGER' THEN
      SELECT id INTO rrg_id FROM user_role WHERE code = 'KITCHEN_MANAGER';
      IF rrg_id IS NULL THEN
        RAISE EXCEPTION 'V76: không có vai trò nguồn KITCHEN_MANAGER để chép quyền cho STORE_MANAGER';
      END IF;
      INSERT INTO role_permission (role_id, screen_code, action_code)
      SELECT new_id, rp.screen_code, rp.action_code FROM role_permission rp WHERE rp.role_id = rrg_id
      ON CONFLICT DO NOTHING;

      SELECT id INTO src_id FROM user_role WHERE code IN ('MAIN_MANAGER', 'TONG_MANAGER') ORDER BY (code = 'MAIN_MANAGER') DESC LIMIT 1;
      IF src_id IS NULL THEN
        RAISE EXCEPTION 'V76: không có vai trò nguồn MAIN_MANAGER / TONG_MANAGER để chép quyền cho STORE_MANAGER';
      END IF;
      INSERT INTO role_permission (role_id, screen_code, action_code)
      SELECT new_id, rp.screen_code, rp.action_code FROM role_permission rp
       WHERE rp.role_id = src_id AND rp.screen_code <> ALL (tong_only)
      ON CONFLICT DO NOTHING;
    END IF;

    INSERT INTO role_recipe_group (role_id, item_group_id, level)
    SELECT new_id, g.item_group_id, g.level FROM role_recipe_group g WHERE g.role_id = rrg_id
    ON CONFLICT DO NOTHING;
  END LOOP;
END $$;

-- 2. QL Kho Tổng: đổi mã tại chỗ (giữ id → giữ quyền 28, quyền công thức theo nhóm, user đang gán).
UPDATE user_role
   SET code = 'TONG_MANAGER', name = 'QL Kho Tổng',
       description = 'Quản lý Kho Tổng: duyệt phiếu nhập / trả, gia công, đóng gói',
       default_warehouse_codes = 'TONG,GC_TONG,DG_TONG,TC_TONG,HCT_TONG'
 WHERE code = 'MAIN_MANAGER'
   AND NOT EXISTS (SELECT 1 FROM user_role WHERE code = 'TONG_MANAGER');

UPDATE user_role
   SET name = 'QL Kho Tổng', default_warehouse_codes = 'TONG,GC_TONG,DG_TONG,TC_TONG,HCT_TONG'
 WHERE code = 'TONG_MANAGER' AND (name <> 'QL Kho Tổng' OR default_warehouse_codes IS DISTINCT FROM 'TONG,GC_TONG,DG_TONG,TC_TONG,HCT_TONG');

UPDATE user_role
   SET default_warehouse_codes = 'TONG,GC_TONG,DG_TONG,TC_TONG,HCT_TONG'
 WHERE code IN ('TONG_OFFICE', 'TONG_PROCESSOR') AND default_warehouse_codes IS NULL;

-- 3. Bếp trưởng (D2): giữ mã, đổi tên.
UPDATE user_role SET name = 'Bếp trưởng' WHERE code = 'KITCHEN_MANAGER' AND name <> 'Bếp trưởng';

-- 4. Chuyển user khỏi vai trò cũ rồi xóa vai trò cũ (cascade role_permission, role_recipe_group). Không xóa user.
UPDATE user_account u SET role_id = n.id
  FROM user_role o, user_role n
 WHERE u.role_id = o.id
   AND ((o.code = 'MAIN_STAFF'    AND n.code = 'STORE_WH_STAFF')
     OR (o.code = 'SHOP_MANAGER'  AND n.code = 'STORE_MANAGER')
     OR (o.code = 'SHOP_STAFF'    AND n.code = 'SALES_STAFF')
     OR (o.code = 'KITCHEN_STAFF' AND n.code = 'BREAD_STAFF'));

DELETE FROM user_role o
 WHERE o.code IN ('MAIN_STAFF', 'SHOP_MANAGER', 'SHOP_STAFF', 'KITCHEN_STAFF')
   AND o.is_system
   AND EXISTS (SELECT 1 FROM user_role n
                WHERE n.code = CASE o.code WHEN 'MAIN_STAFF' THEN 'STORE_WH_STAFF' WHEN 'SHOP_MANAGER' THEN 'STORE_MANAGER'
                                           WHEN 'SHOP_STAFF' THEN 'SALES_STAFF' ELSE 'BREAD_STAFF' END);

-- 5. Gỡ kho chéo địa điểm (D1): người Kho Tổng chỉ giữ kho của cửa hàng KHO_TONG; người cửa hàng không giữ kho của KHO_TONG.
--    SUPER_ADMIN, ACCOUNTANT và vai trò tự tạo không đụng.
DELETE FROM user_warehouse uw
 USING user_account u, user_role r, warehouse w
 WHERE uw.user_id = u.id AND u.role_id = r.id AND uw.warehouse_id = w.id
   AND (
        (r.code IN ('TONG_MANAGER', 'TONG_OFFICE', 'TONG_PROCESSOR')
         AND NOT EXISTS (SELECT 1 FROM store s WHERE s.id = w.store_id AND s.code = 'KHO_TONG'))
     OR (r.code IN ('STORE_MANAGER', 'STORE_WH_STAFF', 'KITCHEN_MANAGER', 'BREAD_STAFF', 'COLD_STAFF', 'SALES_STAFF')
         AND EXISTS (SELECT 1 FROM store s WHERE s.id = w.store_id AND s.code = 'KHO_TONG'))
   );
