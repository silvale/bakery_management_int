package com.bakery.api.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PermissionServiceAdminOnlyTest {

    @Test
    void chiAdminGhiMatHangCongThucNhom() {   // 29/BE-1
        for (String screen : new String[]{"ITEMS", "RECIPES", "ITEM_GROUPS"}) {
            for (String write : new String[]{"CREATE", "UPDATE", "DELETE", "APPROVE", "REJECT"}) {
                assertThat(PermissionService.adminOnly(screen, write)).as(screen + ":" + write).isTrue();
            }
            assertThat(PermissionService.adminOnly(screen, "VIEW")).isFalse();
            assertThat(PermissionService.adminOnly(screen, "HISTORY")).isFalse();
        }
        // màn khác không bị ảnh hưởng
        assertThat(PermissionService.adminOnly("SUPPLIERS", "UPDATE")).isFalse();
        assertThat(PermissionService.adminOnly("COST_PRICE", "UPDATE")).isFalse();
        assertThat(PermissionService.adminOnly("ITEMS_PRODUCT", "VIEW")).isFalse();
    }
}
