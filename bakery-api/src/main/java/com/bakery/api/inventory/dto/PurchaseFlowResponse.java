package com.bakery.api.inventory.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 28/BE-3: phiếu nhập nhiều cấp. Danh sách chỉ có phần đầu; chi tiết có thêm lines, attachments, edits, refills, allowedActions. */
public record PurchaseFlowResponse(
        UUID id, String code, String flowStatus, String flowStatusLabel, String rejectedStep, String rejectedReason,
        LocalDate requestDate, LocalDate expectedDeliveryDate, String note,
        Ref targetWarehouse, Ref supplier, boolean supplierHidden, boolean priceHidden,
        Ref refillOf, String paymentStatus, BigDecimal totalAmount,
        String createdBy, String createdByName, Instant createdAt,
        List<Line> lines, List<Att> attachments, List<Edit> edits, List<Refill> refills, List<String> allowedActions,
        List<StepHistoryEntry> history) {

    /** 28/BE-13: chỉ GET chi tiết có lịch sử các bước; các thao tác chuyển bước trả null (lịch sử chưa commit). */
    public PurchaseFlowResponse withHistory(List<StepHistoryEntry> h) {
        return new PurchaseFlowResponse(id, code, flowStatus, flowStatusLabel, rejectedStep, rejectedReason, requestDate, expectedDeliveryDate, note,
                targetWarehouse, supplier, supplierHidden, priceHidden, refillOf, paymentStatus, totalAmount, createdBy, createdByName, createdAt,
                lines, attachments, edits, refills, allowedActions, h);
    }

    public record Ref(UUID id, String code, String name) {}

    public record Line(UUID id, UUID itemId, Ref item, Ref packaging, BigDecimal qtyPerPack, String unit,
                       BigDecimal purchaseQty, BigDecimal orderedQty, BigDecimal receivedQty, BigDecimal remainingQty,
                       String reasonCode, String note, BigDecimal unitCost, BigDecimal totalCost) {}

    public record Att(UUID id, String kind, String url, String createdBy, Instant createdAt) {}

    public record Edit(UUID id, String reasonCode, String note, List<Map<String, Object>> changes, String editedBy, Instant editedAt) {}

    public record Refill(UUID id, String code, String flowStatus) {}
}
