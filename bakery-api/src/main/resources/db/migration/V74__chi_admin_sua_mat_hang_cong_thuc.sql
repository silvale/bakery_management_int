-- V74 (29/BE-1): chỉ Admin tạo / sửa / xóa / duyệt mặt hàng, công thức, nhóm hàng. Vai trò khác tối đa chỉ xem.
-- Idempotent. Admin bypass nên không có dòng role_permission.
UPDATE screen_registry SET available_actions = 'VIEW,HISTORY' WHERE code IN ('ITEMS', 'RECIPES');
UPDATE screen_registry SET available_actions = 'VIEW'         WHERE code = 'ITEM_GROUPS';

DELETE FROM role_permission
 WHERE (screen_code IN ('ITEMS', 'RECIPES') AND action_code NOT IN ('VIEW', 'HISTORY'))
    OR (screen_code = 'ITEM_GROUPS' AND action_code <> 'VIEW');
