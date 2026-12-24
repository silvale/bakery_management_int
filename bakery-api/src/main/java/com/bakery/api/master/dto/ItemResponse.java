/*
 * Copyright (c) 2024 Bakery Management System
 */
package com.bakery.api.master.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.bakery.api.recipe.dto.RecipeResponse;
import com.bakery.framework.dto.BaseResponse;
import com.bakery.framework.metadata.ReferenceValue;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Unified response cho /api/v1/items — superset của mọi loại Item.
 * Fields không áp dụng cho loại đó sẽ là null.
 */
@Getter
@Setter
@NoArgsConstructor
public class ItemResponse extends BaseResponse {

    /** INGREDIENT | SEMI_PRODUCT | PRODUCT */
    private String itemType;

    // ── Common fields ─────────────────────────────────────────
    private String code;
    private String name;
    private String unit;

    /** Nhóm sản phẩm / phòng SX — thay thế productCategory */
    private ReferenceValue itemGroup;

    // ── Ingredient only ───────────────────────────────────────
    private ReferenceValue defaultSupplier;
    private BigDecimal lastPrice;
    private LocalDate lastPriceDate;

    /** Kho mặc định (tùy chọn, mọi loại item). null = chưa đặt. */
    private ReferenceValue defaultWarehouse;

    // ── Splittable ───────────────────────────────────────────────
    /** true = có thể xuất lẻ; false = phải xuất nguyên pack */
    private boolean splittable = true;

    /** Phụ kiện tặng kèm bánh kem (nến...). */
    private boolean giftWithCake;

    /** Danh sách đóng gói (chỉ có giá trị với INGREDIENT) */
    private List<PackagingResponse> packagings;

    /** 28/D44: quy cách đóng gói quy định; null = chưa đặt. */
    private RepackPackaging repackPackaging;

    // ── Product only ──────────────────────────────────────────
    /** Hạn sử dụng (ngày kể từ ngày SX). 0 = trong ngày. null = chưa cấu hình. */
    private Integer shelfDays;

    // ── Cost ──────────────────────────────────────────────────
    /**
     * Giá vốn per unit.
     * INGREDIENT = nhập tay; SEMI_PRODUCT / PRODUCT = tính từ công thức khi approve.
     */
    private BigDecimal unitCost;
    /** 11/D6: giá vốn / giá nhập bị ẩn vì user không có quyền (unitCost, lastPrice là null). */
    private boolean priceHidden;

    // ── Stock threshold
    private java.math.BigDecimal minStockQuantity;

    /** Mức tồn kho mục tiêu sau khi nhập. */
    private java.math.BigDecimal restockQuantity;

    // ── Selling price (PRODUCT only) ─────────────────────────
    /** Giá bán — lấy từ ProductMapping (giá đầu tiên tìm thấy). null nếu chưa cấu hình. */
    private BigDecimal sellingPrice;

    // ── Image ────────────────────────────────────────────────
    /** Đường dẫn ảnh đại diện (optional). null = chưa có ảnh. */
    private String imageUrl;

    // ── Recipe (Product + SemiProduct) ────────────────────────
    /** Công thức active; nếu chưa active thì là phiên bản mới nhất */
    private RecipeResponse recipe;

    /** 28: {id, name, qtyPerPack} của quy cách đóng gói quy định. */
    public record RepackPackaging(java.util.UUID id, String name, BigDecimal qtyPerPack) {}

    /** DTO cho 1 packaging option của item. */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class PackagingResponse {
        private java.util.UUID id;
        private String code;
        private String name;
        private BigDecimal qtyPerPack;
        private boolean isDefault;
        /** 16/BE-2: đã có phiếu hoặc lô trỏ tới → không xóa, không đổi đơn vị/quy đổi được. */
        private boolean inUse;
    }
}
