package com.bakery.api.inventory.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.framework.entity.InventoryRequestType;
import com.bakery.framework.repository.BaseRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryRequestRepository extends BaseRepository<InventoryRequest> {
    Optional<InventoryRequest> findByCode(String code);
    /** 28: phiếu đóng gói của một Bộ phận Đóng gói (kho đích của phiếu) trong khoảng ngày. */
    List<InventoryRequest> findByRequestTypeAndTargetWarehouseIdAndRequestDateBetweenOrderByRequestDateDescCreatedAtDesc(
            InventoryRequestType type, UUID warehouseId, LocalDate from, LocalDate to);

    List<InventoryRequest> findByRequestTypeAndRequestDate(InventoryRequestType type, LocalDate date);
    long countByCodeStartingWith(String codePrefix);

    /** 28/BE-8: số đuôi lớn nhất của mã bắt đầu bằng {@code prefix} (0 nếu chưa có); kể cả phiếu đã xóa mềm. */
    @Query(value = "select coalesce(max(cast(substring(code from length(:prefix) + 1) as bigint)), 0) from inventory_request "
            + "where code like :prefix || '%' and substring(code from length(:prefix) + 1) ~ '^[0-9]{1,15}$'", nativeQuery = true)
    long maxCodeSeq(@Param("prefix") String prefix);

    /** Mã kế tiếp = {@code prefix} + (số đuôi lớn nhất + 1) đệm 3 chữ số: xóa/hủy phiếu giữa chừng không làm trùng mã. */
    default String nextCode(String prefix) {
        return prefix + String.format("%03d", maxCodeSeq(prefix) + 1);
    }

    /** 28: phiếu giao bù của một phiếu gốc (idx_inv_req_refill_of). */
    List<InventoryRequest> findByRefillOfId(UUID refillOfId);

    /** 28: phiếu trả của một phiếu nhập gốc (idx_inv_req_return_of). */
    List<InventoryRequest> findByReturnOfId(UUID returnOfId);

    /** 28: nạp sẵn kho nhận, NCC, phiếu gốc cho một trang danh sách (tránh N+1). */
    @EntityGraph(attributePaths = {"sourceWarehouse", "targetWarehouse", "supplier", "refillOf", "returnOf"})
    List<InventoryRequest> findByIdIn(Collection<UUID> ids);

    /**
     * Lấy tất cả phiếu liên quan đến 1 kho (source OR target) theo approvalStatus.
     * Dùng cho tab pending của từng kho: MAIN/KITCHEN/SHOP.
     *
     * Native query để đảm bảo LEFT JOIN — JPQL dot-notation dùng INNER JOIN ngầm,
     * làm mất PURCHASE (source_warehouse_id = NULL).
     */
    @Query(value = """
            SELECT r.*
            FROM inventory_request r
            LEFT JOIN warehouse tw ON tw.id = r.target_warehouse_id
            LEFT JOIN warehouse sw ON sw.id = r.source_warehouse_id
            WHERE r.approval_status = :approvalStatus
              AND (tw.code = :warehouseCode OR sw.code = :warehouseCode)
            ORDER BY r.created_at DESC
            """, nativeQuery = true)
    List<InventoryRequest> findByWarehouseAndStatus(
            @Param("warehouseCode") String warehouseCode,
            @Param("approvalStatus") String approvalStatus);

    /**
     * Nạp sẵn lines (+ item, packaging) cho cả trang danh sách bằng 1 query, tránh N+1.
     * Gọi trong cùng session sau findAll(spec, pageable): fetch join khởi tạo collection
     * của các phiếu đã nằm trong persistence context (không cần phân trang trên collection).
     */
    @Query("""
            SELECT DISTINCT r FROM InventoryRequest r
            LEFT JOIN FETCH r.lines l
            LEFT JOIN FETCH l.item
            LEFT JOIN FETCH l.packaging pk
            LEFT JOIN FETCH pk.unit
            WHERE r.id IN :ids
            """)
    List<InventoryRequest> findWithLinesByIdIn(@Param("ids") Collection<UUID> ids);

    /** 24: phiếu bảng tạm của một phiên. */
    List<InventoryRequest> findBySessionIdOrderByCreatedAtAsc(UUID sessionId);

    /** 24: phiếu lấy tự tạo theo kế hoạch của một ngày (không gắn phiếu SX). */
    List<InventoryRequest> findByRequestTypeAndRequestDateAndPickReasonAndProductionRequestIsNull(
            InventoryRequestType type, LocalDate date, String pickReason);

    /** 28/BE-15: phiếu bảng tạm của nhiều phiếu SX một lần (idx_inv_req_production_request). */
    List<InventoryRequest> findByProductionRequestIdInAndRequestType(Collection<UUID> productionRequestIds, InventoryRequestType type);

    /** 24: phiếu bảng tạm gắn một phiếu SX. */
    List<InventoryRequest> findByProductionRequestIdAndRequestType(UUID productionRequestId, InventoryRequestType type);

    /** 24: phiếu PICK / RETURN / WRITE_OFF theo ngày (idx_inv_req_type_date_pick). */
    List<InventoryRequest> findByRequestTypeInAndRequestDateBetweenOrderByRequestDateDescCreatedAtDesc(
            Collection<InventoryRequestType> types, LocalDate from, LocalDate to);

    /** 24: số phiếu bảng tạm theo phiên → [sessionId, count] (idx_inv_req_session). */
    @Query(value = "SELECT session_id, COUNT(*) FROM inventory_request WHERE session_id IN (:ids) GROUP BY session_id", nativeQuery = true)
    List<Object[]> countBySession(@Param("ids") Collection<UUID> ids);
}
