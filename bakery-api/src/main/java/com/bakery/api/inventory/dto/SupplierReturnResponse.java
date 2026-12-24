package com.bakery.api.inventory.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** 28/BE-4: phiếu trả NCC. {@code refundAmount}, {@code lines[].unitCost} null + {@code priceHidden} khi thiếu PURCHASE_FLOW:PRICE; {@code supplier} null + {@code supplierHidden} khi thiếu PURCHASE_FLOW:SUPPLIER_VIEW (28/BE-14). */
public record SupplierReturnResponse(
        UUID id, String code, String flowStatus, String flowStatusLabel, String returnGroup,
        String rejectedStep, String rejectedReason, LocalDate requestDate, String note,
        Ref returnOf, Ref sourceWarehouse, Ref supplier, boolean supplierHidden, boolean priceHidden,
        BigDecimal refundAmount, String createdBy, String createdByName, Instant createdAt,
        List<Line> lines, List<PurchaseFlowResponse.Att> attachments, List<String> allowedActions,
        List<StepHistoryEntry> history) {

    /** 28/BE-13: chỉ GET chi tiết có lịch sử các bước; các thao tác chuyển bước trả null. */
    public SupplierReturnResponse withHistory(List<StepHistoryEntry> h) {
        return new SupplierReturnResponse(id, code, flowStatus, flowStatusLabel, returnGroup, rejectedStep, rejectedReason, requestDate, note,
                returnOf, sourceWarehouse, supplier, supplierHidden, priceHidden, refundAmount, createdBy, createdByName, createdAt, lines, attachments,
                allowedActions, h);
    }

    public record Ref(UUID id, String code, String name) {}

    public record Line(UUID id, UUID itemId, Ref item, Ref packaging, BigDecimal qtyPerPack, String unit,
                       BigDecimal purchaseQty, BigDecimal qty, BigDecimal unitCost) {}

    /** GET /returnable: một dòng phiếu nhập gốc + số còn trả được. */
    public record Returnable(UUID purchaseLineId, Ref item, Ref packaging, String unit,
                             BigDecimal receivedQty, BigDecimal returnedQty, BigDecimal returnableQty) {}
}
