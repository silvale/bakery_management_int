package com.bakery.api.inventory.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.bakery.api.master.dto.ItemResponse;

/**
 * 28/BE-21: nguyên liệu thuộc một NCC cho NV Văn phòng chọn khi tạo phiếu nhập. {@code stock} = tồn cụm Kho Tổng (trừ Hàng chờ trả),
 * {@code min} / {@code restock} = ngưỡng tối thiểu / mức nhập (null nếu chưa đặt), {@code suggestedQty} = max(restock − stock, 0)
 * (null khi chưa đặt mức nhập). Không có giá.
 */
public record PurchaseFlowItemResponse(UUID id, String code, String name, String unit, String itemType, String imageUrl,
                                       List<ItemResponse.PackagingResponse> packagings, String matchedBy,
                                       BigDecimal stock, BigDecimal min, BigDecimal restock, BigDecimal suggestedQty) {}
