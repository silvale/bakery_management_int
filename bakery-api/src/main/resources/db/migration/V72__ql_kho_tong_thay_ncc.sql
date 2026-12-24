-- V72: QL Kho Tổng thấy tên NCC trên phiếu nhập / phiếu trả (28/BE-20, D57). Không cấp PRICE: QL vẫn không thấy giá, tiền.
-- Idempotent. Admin bỏ quyền này được ở màn Vai trò.
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT r.id, 'PURCHASE_FLOW', 'SUPPLIER_VIEW'
  FROM user_role r
 WHERE r.code = 'MAIN_MANAGER'
ON CONFLICT DO NOTHING;
