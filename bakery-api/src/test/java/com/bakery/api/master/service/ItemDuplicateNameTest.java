package com.bakery.api.master.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ItemDuplicateNameTest {

    @Test
    void cauBaoTenTrung() {   // 28/BE-22
        assertThat(ItemService.duplicateNameMessage("Tôm ", "ING-TOM")).isEqualTo("Đã có mặt hàng tên Tôm (ING-TOM)");
    }
}
