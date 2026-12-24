package com.bakery.api.inventory.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.bakery.api.inventory.entity.InventoryRequestLine;
import com.bakery.framework.repository.BaseRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryRequestLineRepository extends BaseRepository<InventoryRequestLine> {

    /**
     * 28/BE-19: tổng số bao nguồn các phiếu đóng gói đang chờ lấy (PENDING_PICK) của cùng mặt hàng + quy cách nguồn + kho nguồn,
     * không tính dòng đã lấy (received_qty có giá trị: lô đã giữ, tồn chưa giữ đã giảm). Lọc theo item_id (idx_inv_req_line_item_id).
     */
    @Query("select coalesce(sum(l.purchaseQty), 0) from InventoryRequestLine l where l.item.id = :itemId and l.packaging.id = :packId "
            + "and l.inventoryRequest.requestType = com.bakery.framework.entity.InventoryRequestType.REPACK "
            + "and l.inventoryRequest.flowStatus = 'PENDING_PICK' and l.inventoryRequest.status = com.bakery.framework.entity.EntityStatus.ACTIVE "
            + "and l.receivedQty is null and l.inventoryRequest.sourceWarehouse.id = :whId")
    java.math.BigDecimal waitingRepackPacks(@Param("itemId") UUID itemId, @Param("packId") UUID packId, @Param("whId") UUID whId);
    List<InventoryRequestLine> findByInventoryRequestIdOrderBySortOrderAsc(UUID inventoryRequestId);

    /** 28: dòng của nhiều phiếu một lần, kèm mặt hàng và quy cách (idx_inv_req_line_request_id). */
    @Query("select l from InventoryRequestLine l join fetch l.item left join fetch l.packaging "
            + "where l.inventoryRequest.id in :ids order by l.sortOrder")
    List<InventoryRequestLine> findWithItemByRequestIds(@Param("ids") Collection<java.util.UUID> ids);
}
