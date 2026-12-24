package com.bakery.api.inventory.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** 28/BE-4. {@code qty} theo đơn vị gốc của mặt hàng; {@code purchaseLineId} = dòng của phiếu nhập gốc. */
public record SupplierReturnRequest(UUID returnOfId, String returnGroup, UUID sourceWarehouseId, String note, List<Line> lines) {

    public record Line(UUID purchaseLineId, BigDecimal qty) {}

    public record Reject(String reason) {}

    public record Amount(BigDecimal refundAmount) {}
}
