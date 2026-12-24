-- V70: QL Kho Tổng xem được hàng gia công (28/BE-9)
-- V62 chỉ cấp ITEMS_SEMI:VIEW cho vai trò đã có RECIPES:VIEW, V69 chỉ cấp cho 3 vai trò mới, nên MAIN_MANAGER thiếu
-- → /items?itemType=SEMI_PRODUCT trả rỗng, form phiếu gia công và màn Phân công không có hàng. Admin vẫn bỏ được ở màn Vai trò.
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT r.id, 'ITEMS_SEMI', 'VIEW'
  FROM user_role r
 WHERE r.code = 'MAIN_MANAGER'
ON CONFLICT DO NOTHING;
