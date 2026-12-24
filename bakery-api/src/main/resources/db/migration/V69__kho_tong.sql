-- V69 (28/BE-1): nền Kho Tổng nâng cấp: cờ kho (nhập nhiều cấp, bộ phận, hàng chờ trả), nhóm Kho Tổng + 4 kho mới,
-- quy cách đóng gói quy định, phân công mặt hàng, cột phiếu / dòng / lô, ảnh, lịch sử sửa, lý do, màn + quyền + 3 vai trò.
-- Idempotent: chạy lại không lỗi, không ghi đè cấu hình Admin đã đổi.

-- 1. Cột kho ------------------------------------------------------------------------------------------------------
ALTER TABLE warehouse
    ADD COLUMN IF NOT EXISTS purchase_workflow     BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS processing_kind       VARCHAR(20),
    ADD COLUMN IF NOT EXISTS processing_source_id  UUID REFERENCES warehouse (id),
    ADD COLUMN IF NOT EXISTS processing_output_id  UUID REFERENCES warehouse (id),
    ADD COLUMN IF NOT EXISTS is_return_hold        BOOLEAN     NOT NULL DEFAULT FALSE;

ALTER TABLE warehouse DROP CONSTRAINT IF EXISTS ck_warehouse_purchase_workflow;
ALTER TABLE warehouse ADD CONSTRAINT ck_warehouse_purchase_workflow CHECK (NOT purchase_workflow OR can_receive_purchase);

-- Bộ phận: đủ kho lấy / kho ra (khác chính nó), nội bộ, không bật việc nào khác, không bảng tạm
ALTER TABLE warehouse DROP CONSTRAINT IF EXISTS ck_warehouse_processing;
ALTER TABLE warehouse ADD CONSTRAINT ck_warehouse_processing CHECK (
    processing_kind IS NULL OR (
        processing_kind IN ('PROCESSING', 'PACKING')
        AND processing_source_id IS NOT NULL AND processing_output_id IS NOT NULL
        AND processing_source_id <> id AND processing_output_id <> id
        AND kind = 'INTERNAL'
        AND NOT (can_receive_purchase OR is_production_source OR can_store_semi OR is_delivery_hold OR is_sales_point
                 OR can_export_external OR purchase_workflow OR is_return_hold OR is_work_in_progress)));

-- Hàng chờ trả: nội bộ, không bật việc nào khác
ALTER TABLE warehouse DROP CONSTRAINT IF EXISTS ck_warehouse_return_hold;
ALTER TABLE warehouse ADD CONSTRAINT ck_warehouse_return_hold CHECK (
    NOT is_return_hold OR (
        kind = 'INTERNAL' AND processing_kind IS NULL
        AND NOT (can_receive_purchase OR is_production_source OR can_store_semi OR is_delivery_hold OR is_sales_point
                 OR can_export_external OR purchase_workflow OR is_work_in_progress)));

-- Tối đa một kho hàng chờ trả
CREATE UNIQUE INDEX IF NOT EXISTS uq_warehouse_return_hold ON warehouse ((1)) WHERE is_return_hold;

-- 2. Nhóm Kho Tổng + kho ---------------------------------------------------------------------------------------------
INSERT INTO store (code, name, sort_order)
SELECT 'KHO_TONG', 'Kho Tổng', COALESCE((SELECT MAX(sort_order) FROM store), 0) + 10
 WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'KHO_TONG');

-- TONG "có sẵn" trên DB đã dùng; DB trống (seed chỉ có MAIN) thì tạo để cụm đủ kho
INSERT INTO warehouse (code, name, kind, can_receive_purchase, can_export_external, sort_order, status, approval_status)
SELECT 'TONG', 'Kho Lưu trữ', 'INTERNAL', TRUE, TRUE,
       COALESCE((SELECT MAX(sort_order) FROM warehouse), 0) + 10, 'ACTIVE', 'APPROVED'
 WHERE NOT EXISTS (SELECT 1 FROM warehouse WHERE code = 'TONG');

UPDATE warehouse SET store_id = (SELECT id FROM store WHERE code = 'KHO_TONG'), purchase_workflow = TRUE
 WHERE code = 'TONG' AND kind = 'INTERNAL';

INSERT INTO warehouse (code, name, kind, can_store_semi, can_export_external, store_id, sort_order, status, approval_status)
SELECT 'TC_TONG', 'Kho Trung chuyển', 'INTERNAL', TRUE, TRUE, (SELECT id FROM store WHERE code = 'KHO_TONG'),
       (SELECT sort_order FROM warehouse WHERE code = 'TONG') + 1, 'ACTIVE', 'APPROVED'
 WHERE NOT EXISTS (SELECT 1 FROM warehouse WHERE code = 'TC_TONG');

INSERT INTO warehouse (code, name, kind, processing_kind, processing_source_id, processing_output_id, store_id, sort_order, status, approval_status)
SELECT v.code, v.name, 'INTERNAL', v.pk,
       (SELECT id FROM warehouse WHERE code = 'TONG'), (SELECT id FROM warehouse WHERE code = 'TC_TONG'),
       (SELECT id FROM store WHERE code = 'KHO_TONG'), (SELECT sort_order FROM warehouse WHERE code = 'TONG') + v.ord,
       'ACTIVE', 'APPROVED'
  FROM (VALUES ('GC_TONG', 'Bộ Phận Gia Công', 'PROCESSING', 2), ('DG_TONG', 'Bộ Phận Đóng Gói', 'PACKING', 3)) AS v(code, name, pk, ord)
 WHERE NOT EXISTS (SELECT 1 FROM warehouse w WHERE w.code = v.code);

INSERT INTO warehouse (code, name, kind, is_return_hold, store_id, sort_order, status, approval_status)
SELECT 'HCT_TONG', 'Hàng chờ trả', 'INTERNAL', TRUE, (SELECT id FROM store WHERE code = 'KHO_TONG'),
       (SELECT sort_order FROM warehouse WHERE code = 'TONG') + 4, 'ACTIVE', 'APPROVED'
 WHERE NOT EXISTS (SELECT 1 FROM warehouse WHERE code = 'HCT_TONG');

-- 3. Quy cách đóng gói quy định (D44) + phân công mặt hàng -------------------------------------------------------------
ALTER TABLE item     ADD COLUMN IF NOT EXISTS repack_packaging_id UUID REFERENCES item_packaging (id);
ALTER TABLE item_his ADD COLUMN IF NOT EXISTS repack_packaging_id UUID;

CREATE TABLE IF NOT EXISTS user_item (
    user_id UUID NOT NULL REFERENCES user_account (id) ON DELETE CASCADE,
    item_id UUID NOT NULL REFERENCES item (id),
    PRIMARY KEY (user_id, item_id)
);
CREATE INDEX IF NOT EXISTS idx_user_item_item ON user_item (item_id);

-- 4. Phiếu kho: luồng, phiếu bù / trả, đóng gói; lô giữ cho phiếu; phiếu gia công -------------------------------------
ALTER TABLE inventory_request
    ADD COLUMN IF NOT EXISTS flow_status       VARCHAR(30),
    ADD COLUMN IF NOT EXISTS rejected_step     VARCHAR(30),
    ADD COLUMN IF NOT EXISTS refill_of_id      UUID REFERENCES inventory_request (id),
    ADD COLUMN IF NOT EXISTS return_of_id      UUID REFERENCES inventory_request (id),
    ADD COLUMN IF NOT EXISTS return_group      VARCHAR(20),
    ADD COLUMN IF NOT EXISTS refund_amount     NUMERIC(18, 2),
    ADD COLUMN IF NOT EXISTS pick_submitted_by VARCHAR(100),
    ADD COLUMN IF NOT EXISTS pick_submitted_at TIMESTAMPTZ;
ALTER TABLE inventory_request DROP CONSTRAINT IF EXISTS ck_inventory_request_return_group;
ALTER TABLE inventory_request ADD CONSTRAINT ck_inventory_request_return_group
    CHECK (return_group IS NULL OR return_group IN ('DEFECT', 'WRONG_BRAND'));
CREATE INDEX IF NOT EXISTS idx_inv_req_flow_status ON inventory_request (flow_status) WHERE flow_status IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_inv_req_refill_of   ON inventory_request (refill_of_id) WHERE refill_of_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_inv_req_return_of   ON inventory_request (return_of_id) WHERE return_of_id IS NOT NULL;

ALTER TABLE inventory_request_his
    ADD COLUMN IF NOT EXISTS flow_status       VARCHAR(30),
    ADD COLUMN IF NOT EXISTS rejected_step     VARCHAR(30),
    ADD COLUMN IF NOT EXISTS refill_of_id      UUID,
    ADD COLUMN IF NOT EXISTS return_of_id      UUID,
    ADD COLUMN IF NOT EXISTS return_group      VARCHAR(20),
    ADD COLUMN IF NOT EXISTS refund_amount     NUMERIC(18, 2),
    ADD COLUMN IF NOT EXISTS pick_submitted_by VARCHAR(100),
    ADD COLUMN IF NOT EXISTS pick_submitted_at TIMESTAMPTZ;

ALTER TABLE inventory_request_line
    ADD COLUMN IF NOT EXISTS target_packaging_id UUID REFERENCES item_packaging (id),
    ADD COLUMN IF NOT EXISTS planned_packs       NUMERIC(15, 4),
    ADD COLUMN IF NOT EXISTS actual_packs        NUMERIC(15, 4);
ALTER TABLE inventory_request_line_his
    ADD COLUMN IF NOT EXISTS target_packaging_id UUID,
    ADD COLUMN IF NOT EXISTS planned_packs       NUMERIC(15, 4),
    ADD COLUMN IF NOT EXISTS actual_packs        NUMERIC(15, 4);

ALTER TABLE stock_lot ADD COLUMN IF NOT EXISTS reserved_for_doc_id UUID REFERENCES inventory_request (id);
CREATE INDEX IF NOT EXISTS idx_stock_lot_wh_reserved_doc ON stock_lot (warehouse_id, reserved_for_doc_id);

ALTER TABLE production_request     ADD COLUMN IF NOT EXISTS processing_warehouse_id UUID REFERENCES warehouse (id);
ALTER TABLE production_request_his ADD COLUMN IF NOT EXISTS processing_warehouse_id UUID;

-- 5. Ảnh và lịch sử sửa phiếu đã khóa ---------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS attachment (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id   UUID         NOT NULL REFERENCES inventory_request (id),
    kind       VARCHAR(20)  NOT NULL CHECK (kind IN ('RECEIVE', 'RETURN')),
    url        VARCHAR(500) NOT NULL,
    created_by VARCHAR(100),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_attachment_owner ON attachment (owner_id, kind);

CREATE TABLE IF NOT EXISTS inventory_request_edit (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id  UUID         NOT NULL REFERENCES inventory_request (id),
    reason_code VARCHAR(50)  NOT NULL,
    note        VARCHAR(500),
    changes     JSONB        NOT NULL DEFAULT '[]'::jsonb,
    edited_by   VARCHAR(100),
    edited_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_inv_req_edit_request ON inventory_request_edit (request_id);

-- 6. Phiếu nhập TONG đang có: chuyển sang trạng thái luồng mới ------------------------------------------------------
UPDATE inventory_request r
   SET flow_status = CASE r.approval_status WHEN 'PENDING_APPROVAL' THEN 'PENDING_MANAGER' ELSE 'COMPLETED' END
  FROM warehouse w
 WHERE w.id = r.target_warehouse_id AND w.purchase_workflow AND r.request_type = 'PURCHASE'
   AND r.flow_status IS NULL AND r.approval_status IN ('PENDING_APPROVAL', 'APPROVED');

-- 7. Lý do (Admin sửa ở danh mục mã) -------------------------------------------------------------------------------
INSERT INTO code_value (group_key, code, name, sort_order, status, approval_status) VALUES
  ('RECEIVE_DIFF_REASON',   'SUPPLIER_SHORT',  'NCC giao thiếu',      1, 'ACTIVE', 'APPROVED'),
  ('RECEIVE_DIFF_REASON',   'DAMAGED',         'Hàng hư',             2, 'ACTIVE', 'APPROVED'),
  ('RECEIVE_DIFF_REASON',   'SUPPLIER_OVER',   'NCC giao dư',         3, 'ACTIVE', 'APPROVED'),
  ('RECEIVE_DIFF_REASON',   'OTHER',           'Khác',                4, 'ACTIVE', 'APPROVED'),
  ('PURCHASE_EDIT_REASON',  'SUPPLIER_CHANGE', 'NCC báo thay đổi',    1, 'ACTIVE', 'APPROVED'),
  ('PURCHASE_EDIT_REASON',  'PRICE_CHANGE',    'Đổi giá',             2, 'ACTIVE', 'APPROVED'),
  ('PURCHASE_EDIT_REASON',  'ENTRY_ERROR',     'Nhập sai',            3, 'ACTIVE', 'APPROVED'),
  ('PURCHASE_EDIT_REASON',  'OTHER',           'Khác',                4, 'ACTIVE', 'APPROVED'),
  ('MATERIAL_RETURN_REASON','LEFTOVER',        'Dư sau khi làm',      1, 'ACTIVE', 'APPROVED'),
  ('MATERIAL_RETURN_REASON','EXCHANGE',        'Đổi nguyên liệu',     2, 'ACTIVE', 'APPROVED'),
  ('MATERIAL_RETURN_REASON','DAMAGED',         'Hư hỏng',             3, 'ACTIVE', 'APPROVED'),
  ('MATERIAL_RETURN_REASON','OTHER',           'Khác',                4, 'ACTIVE', 'APPROVED')
ON CONFLICT (group_key, code) DO NOTHING;

-- 8. Màn hình mới -----------------------------------------------------------------------------------------------------
INSERT INTO screen_registry (code, name, available_actions, sort_order)
SELECT v.code, v.name, v.actions, (SELECT COALESCE(MAX(sort_order), 0) FROM screen_registry) + v.ord
  FROM (VALUES
    ('PURCHASE_FLOW',     'Nhập hàng Kho Tổng',
     'VIEW,CREATE,APPROVE_MANAGER,APPROVE_ADMIN,ACCOUNTING,SEND,RECEIVE,SETTLE,REFILL,PAY,EDIT_LOCKED,PRICE', 10),
    ('SUPPLIER_RETURNS',  'Trả hàng NCC',
     'VIEW,CREATE,APPROVE_MANAGER,APPROVE_ADMIN,HANDOVER,AMOUNT', 20),
    ('PROCESSING',        'Bộ phận gia công / đóng gói',
     'VIEW,CREATE,PICK,APPROVE_PICK,COMPLETE,ASSIGNED_ONLY', 30),
    ('ITEM_ASSIGN',       'Phân công mặt hàng', 'VIEW,UPDATE', 40)) AS v(code, name, actions, ord)
ON CONFLICT (code) DO NOTHING;

-- 9. Ba vai trò mới (kho gán theo từng user như 11, không gán ở đây) ------------------------------------------------------
INSERT INTO user_role (code, name, description, status, approval_status, approved_at, is_system, price_by_supplier) VALUES
  ('TONG_OFFICE',    'NV Văn phòng', 'Văn phòng Kho Tổng: tạo phiếu nhập / xuất / trả, kiểm hàng khi nhận', 'ACTIVE', 'APPROVED', now(), true, false),
  ('TONG_PROCESSOR', 'NV Xử lý',     'Xử lý Kho Tổng: lấy hàng sang bộ phận, gia công, đóng gói, trả NL',   'ACTIVE', 'APPROVED', now(), true, false),
  ('ACCOUNTANT',     'Kế toán',      'Chốt NCC và giá, khóa phiếu nhập, thanh toán',                         'ACTIVE', 'APPROVED', now(), true, true)
ON CONFLICT (code) DO NOTHING;

-- 10. Quyền mặc định (Admin bypass trong code). ON CONFLICT DO NOTHING: Admin đã đổi thì chạy lại không ghi đè thêm.
WITH seed(role_code, screen_code, actions) AS (VALUES
  ('TONG_OFFICE',    'PURCHASE_FLOW',    'VIEW,CREATE,RECEIVE'),
  ('MAIN_MANAGER',   'PURCHASE_FLOW',    'VIEW,APPROVE_MANAGER,SETTLE,REFILL'),
  ('ACCOUNTANT',     'PURCHASE_FLOW',    'VIEW,ACCOUNTING,SEND,PAY,PRICE'),
  ('TONG_OFFICE',    'SUPPLIER_RETURNS', 'VIEW,CREATE,HANDOVER'),
  ('MAIN_MANAGER',   'SUPPLIER_RETURNS', 'VIEW,APPROVE_MANAGER'),
  ('ACCOUNTANT',     'SUPPLIER_RETURNS', 'VIEW,AMOUNT'),
  ('TONG_OFFICE',    'PROCESSING',       'VIEW,COMPLETE'),
  ('TONG_PROCESSOR', 'PROCESSING',       'VIEW,PICK,ASSIGNED_ONLY'),
  ('MAIN_MANAGER',   'PROCESSING',       'VIEW,CREATE,APPROVE_PICK'),
  ('MAIN_MANAGER',   'ITEM_ASSIGN',      'VIEW,UPDATE'),
  -- nền để ba vai trò mới dùng được màn tồn kho, phiếu xuất / điều chuyển và danh mục dùng chung (không có SUPPLIERS)
  ('TONG_OFFICE',    'INVENTORY_REQUESTS', 'VIEW,CREATE,UPDATE'),
  ('TONG_OFFICE',    'DASHBOARD',        'VIEW'), ('TONG_PROCESSOR', 'DASHBOARD', 'VIEW'), ('ACCOUNTANT', 'DASHBOARD', 'VIEW'),
  ('TONG_OFFICE',    'STOCK_SUMMARY',    'VIEW'), ('TONG_PROCESSOR', 'STOCK_SUMMARY', 'VIEW'), ('ACCOUNTANT', 'STOCK_SUMMARY', 'VIEW'),
  ('ACCOUNTANT',     'SUPPLIERS',        'VIEW')
)
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT r.id, s.screen_code, a.action
  FROM seed s
  JOIN user_role r ON r.code = s.role_code
  JOIN screen_registry sr ON sr.code = s.screen_code
  CROSS JOIN LATERAL regexp_split_to_table(s.actions, ',') AS a(action)
ON CONFLICT DO NOTHING;

WITH roles(code) AS (VALUES ('TONG_OFFICE'), ('TONG_PROCESSOR'), ('ACCOUNTANT')),
     screens(code) AS (VALUES ('ITEMS'), ('ITEMS_PRODUCT'), ('ITEMS_SEMI'), ('ITEMS_INGREDIENT'), ('UNITS'), ('WAREHOUSES'), ('CODE_VALUES'))
INSERT INTO role_permission (role_id, screen_code, action_code)
SELECT r.id, sr.code, 'VIEW' FROM roles x JOIN user_role r ON r.code = x.code
  CROSS JOIN screens s JOIN screen_registry sr ON sr.code = s.code
ON CONFLICT DO NOTHING;

-- 11. Index tra kho bộ phận theo kho lấy / nhận hàng (chặn xóa kho đang được dùng)
CREATE INDEX IF NOT EXISTS idx_warehouse_processing_source ON warehouse (processing_source_id) WHERE processing_source_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_warehouse_processing_output ON warehouse (processing_output_id) WHERE processing_output_id IS NOT NULL;
