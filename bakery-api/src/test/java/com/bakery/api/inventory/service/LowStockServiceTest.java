package com.bakery.api.inventory.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class LowStockServiceTest {

    @Test
    void visibleByRole() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        // NV Xử lý: đúng mặt hàng được giao, bất kể loại
        assertThat(LowStockService.visible(true, Set.of(a), a, "SEMI_PRODUCT", false)).isTrue();
        assertThat(LowStockService.visible(true, Set.of(a), b, "INGREDIENT", true)).isFalse();
        // người khác: NL luôn; hàng gia công khi xem được danh mục; thành phẩm không
        assertThat(LowStockService.visible(false, Set.of(), b, "INGREDIENT", false)).isTrue();
        assertThat(LowStockService.visible(false, Set.of(), b, "SEMI_PRODUCT", false)).isFalse();
        assertThat(LowStockService.visible(false, Set.of(), b, "SEMI_PRODUCT", true)).isTrue();
        assertThat(LowStockService.visible(false, Set.of(), b, "PRODUCT", true)).isFalse();
    }

    @Test
    void soGoiYNhap() {   // 28/BE-21: max(mức nhập − tồn, 0); chưa đặt mức nhập → null
        assertThat(LowStockService.suggested(new java.math.BigDecimal("100"), new java.math.BigDecimal("39"))).isEqualByComparingTo("61");
        assertThat(LowStockService.suggested(new java.math.BigDecimal("100"), new java.math.BigDecimal("120"))).isEqualByComparingTo("0");
        assertThat(LowStockService.suggested(null, new java.math.BigDecimal("5"))).isNull();
        assertThat(LowStockService.suggested(java.math.BigDecimal.ZERO, new java.math.BigDecimal("5"))).isNull();
    }
}
