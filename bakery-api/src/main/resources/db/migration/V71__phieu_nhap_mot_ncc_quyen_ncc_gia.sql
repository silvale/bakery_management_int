-- V71: phiếu nhập Kho Tổng thuộc một NCC do NV chọn; quyền thấy / đổi NCC tách khỏi quyền giá (28/BE-14, D53–D55)
-- Idempotent: chạy lại không đổi gì thêm.

-- 1. Thao tác mới của màn PURCHASE_FLOW; phiếu trả dùng chung quyền tiền với phiếu nhập nên bỏ AMOUNT khỏi SUPPLIER_RETURNS
UPDATE screen_registry
   SET available_actions = available_actions || ',SUPPLIER_VIEW'
 WHERE code = 'PURCHASE_FLOW' AND (',' || available_actions || ',') NOT LIKE '%,SUPPLIER_VIEW,%';
UPDATE screen_registry
   SET available_actions = available_actions || ',SUPPLIER_CHANGE'
 WHERE code = 'PURCHASE_FLOW' AND (',' || available_actions || ',') NOT LIKE '%,SUPPLIER_CHANGE,%';

-- 2. Vai trò đang có SUPPLIER_RETURNS:AMOUNT → cấp PURCHASE_FLOW:PRICE trước, rồi mới xóa AMOUNT
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT DISTINCT rp.role_id, 'PURCHASE_FLOW', 'PRICE'
  FROM role_permission rp
 WHERE rp.screen_code = 'SUPPLIER_RETURNS' AND rp.action_code = 'AMOUNT'
ON CONFLICT DO NOTHING;

DELETE FROM role_permission WHERE screen_code = 'SUPPLIER_RETURNS' AND action_code = 'AMOUNT';

UPDATE screen_registry
   SET available_actions = array_to_string(array_remove(string_to_array(available_actions, ','), 'AMOUNT'), ',')
 WHERE code = 'SUPPLIER_RETURNS' AND (',' || available_actions || ',') LIKE '%,AMOUNT,%';

-- 3. Cấp mặc định (QL Kho Tổng không được cấp: D55). Admin bypass trong code.
WITH seed(role_code, action) AS (VALUES
  ('TONG_OFFICE', 'SUPPLIER_VIEW'),
  ('ACCOUNTANT',  'SUPPLIER_VIEW'),
  ('ACCOUNTANT',  'SUPPLIER_CHANGE')
)
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT r.id, 'PURCHASE_FLOW', s.action
  FROM seed s
  JOIN user_role r ON r.code = s.role_code
ON CONFLICT DO NOTHING;

-- 4. Danh sách NCC để chọn (GET /purchase-flow/suppliers): NCC đang hoạt động, sắp theo tên
CREATE INDEX IF NOT EXISTS idx_supplier_active_name ON supplier (name) WHERE status = 'ACTIVE';
