package com.bakery.api.master.repository;

import java.util.Optional;

import com.bakery.api.master.entity.Supplier;
import com.bakery.framework.repository.BaseRepository;

public interface SupplierRepository extends BaseRepository<Supplier> {
    Optional<Supplier> findByCode(String code);

    /** 28/BE-14: NCC để chọn ở phiếu nhập Kho Tổng (idx_supplier_status nếu có; bảng NCC nhỏ). */
    java.util.List<Supplier> findByStatusOrderByName(com.bakery.framework.entity.EntityStatus status);

    /** NCC "Mua lẻ / trả ngay" đang dùng — điền sẵn vào NCC xem giá (11/D3). */
    java.util.List<Supplier> findByCashPurchaseTrueAndStatus(com.bakery.framework.entity.EntityStatus status);
}
