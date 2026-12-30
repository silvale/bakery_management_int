/*
 * Copyright (c) 2024 Bakery Management System
 */
package com.bakery.api.recipe.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.bakery.framework.dto.BaseResponse;
import com.bakery.framework.metadata.ReferenceValue;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RecipeResponse extends BaseResponse {

    /** Tham chiếu sản phẩm (code, name) — null nếu đây là recipe của SemiProduct */
    private ReferenceValue product;

    /** Tham chiếu bán thành phẩm (code, name) — null nếu đây là recipe của Product */
    private ReferenceValue semiProduct;

    private Integer version;

    /** true = đang được dùng trong sản xuất */
    private boolean active;

    private String note;

    /**
     * Tổng khối lượng sản phẩm tạo ra từ 1 mẻ (KG).
     * null = tự tính từ tổng KG nguyên liệu trong công thức.
     */
    private BigDecimal yieldQuantity;

    /** ID recipe gốc nếu đây là bản clone */
    private UUID parentRecipeId;

    private List<RecipeLineResponse> lines;

    /** 29/BE-2: true = mức Thành phần, số lượng và sản lượng đã bị ẩn (null). */
    private boolean qtyHidden;
}
