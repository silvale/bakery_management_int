-- V73: chỉ mục cho kiểm tên mặt hàng trùng khi tạo / đổi tên (28/BE-22): cùng loại, đang ACTIVE, tên bỏ khoảng trắng + hạ chữ thường.
-- Không phải UNIQUE vì dữ liệu cũ đang có tên trùng.
CREATE INDEX IF NOT EXISTS idx_item_type_name_norm ON item (item_type, lower(btrim(name))) WHERE status = 'ACTIVE';
