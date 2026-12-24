package com.bakery.api.inventory.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 28/BE-3: tạo / sửa phiếu nhập nhiều cấp. 28/BE-20: {@code expectedDeliveryDate} và {@code lines[].unitCost} chỉ có tác dụng ở
 * bước Admin / Kế toán / sửa phiếu bị từ chối (lúc tạo và ở Chờ QL duyệt bị bỏ qua); ở bước Admin / Kế toán {@code lines[].purchaseQty}
 * đổi được số lượng dòng có sẵn. {@code purchaseQty} = số bao (có packagingId) hoặc số lượng theo đơn vị gốc.
 */
public record PurchaseFlowRequest(
        UUID targetWarehouseId,
        LocalDate expectedDeliveryDate,
        String note,
        UUID supplierId,
        List<Line> lines) {

    public record Line(UUID itemId, UUID packagingId, BigDecimal purchaseQty, BigDecimal unitCost) {}

    /** POST /reject: lý do bắt buộc. */
    public record Reject(String reason) {}

    /** POST /settle. */
    public record Settle(String note) {}

    /** POST /receive. Mỗi dòng gửi {@code receivedPacks} (số bao) hoặc {@code receivedQty} (đơn vị gốc). */
    public record Receive(List<ReceiveLine> lines) {}

    public record ReceiveLine(UUID lineId, BigDecimal receivedPacks, BigDecimal receivedQty, String reasonCode, String note) {}

    /** POST /refill: {@code qty} theo đơn vị gốc của mặt hàng. */
    public record Refill(LocalDate expectedDeliveryDate, List<RefillLine> lines) {}

    public record RefillLine(UUID lineId, BigDecimal qty) {}

    /** POST /edit-locked. */
    public record EditLocked(String reasonCode, String note, LocalDate expectedDeliveryDate, List<EditLine> lines) {}

    public record EditLine(UUID lineId, BigDecimal purchaseQty, BigDecimal unitCost) {}
}
