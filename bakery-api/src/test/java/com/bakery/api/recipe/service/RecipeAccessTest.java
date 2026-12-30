package com.bakery.api.recipe.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.bakery.api.recipe.dto.RecipeLineResponse;
import com.bakery.api.recipe.dto.RecipeResponse;
import com.bakery.api.recipe.entity.RecipeLevel;
import com.bakery.api.recipe.entity.RoleRecipeGroup;
import org.junit.jupiter.api.Test;

class RecipeAccessTest {

    private static RoleRecipeGroup row(UUID role, UUID group, RecipeLevel l) { return new RoleRecipeGroup(role, group, l); }

    @Test
    void nhieuVaiTroLayMucCaoNhat() {   // 29/BE-2: một vai trò NONE, một vai trò FULL cho nhóm A → FULL
        UUID r1 = UUID.randomUUID(), r2 = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        var lv = RecipeAccess.merge(List.of(row(r1, a, RecipeLevel.NONE), row(r2, a, RecipeLevel.FULL),
                row(r1, b, RecipeLevel.INGREDIENTS), row(r2, null, RecipeLevel.INGREDIENTS)));
        assertThat(lv.of(a)).isEqualTo(RecipeLevel.FULL);
        assertThat(lv.of(b)).isEqualTo(RecipeLevel.INGREDIENTS);
        assertThat(lv.of(null)).isEqualTo(RecipeLevel.INGREDIENTS);
        assertThat(lv.of(UUID.randomUUID())).as("nhóm không có dòng = NONE").isEqualTo(RecipeLevel.NONE);
    }

    @Test
    void khongCoDongLaNone() {
        var lv = RecipeAccess.merge(List.of());
        assertThat(lv.of(null)).isEqualTo(RecipeLevel.NONE);
        assertThat(lv.of(UUID.randomUUID())).isEqualTo(RecipeLevel.NONE);
    }

    @Test
    void adminLuonFull() {
        var admin = new RecipeAccess.Levels(true, java.util.Map.of(), RecipeLevel.FULL);
        assertThat(admin.of(UUID.randomUUID())).isEqualTo(RecipeLevel.FULL);
        assertThat(admin.of(null)).isEqualTo(RecipeLevel.FULL);
    }

    @Test
    void thuTuMuc() {
        assertThat(RecipeLevel.max(List.of())).isEqualTo(RecipeLevel.NONE);
        assertThat(RecipeLevel.max(List.of(RecipeLevel.NONE, RecipeLevel.INGREDIENTS))).isEqualTo(RecipeLevel.INGREDIENTS);
        assertThat(RecipeLevel.FULL.atLeast(RecipeLevel.INGREDIENTS)).isTrue();
        assertThat(RecipeLevel.NONE.atLeast(RecipeLevel.INGREDIENTS)).isFalse();
    }

    @Test
    void mucThanhPhanAnSoLuongVaSanLuong() {
        RecipeResponse r = new RecipeResponse();
        r.setYieldQuantity(new BigDecimal("5"));
        RecipeLineResponse l = new RecipeLineResponse();
        l.setQuantity(new BigDecimal("2.5"));
        l.setUnit("KG");
        r.setLines(List.of(l));
        RecipeService.maskQuantities(r);
        assertThat(r.getYieldQuantity()).isNull();
        assertThat(r.getLines().get(0).getQuantity()).isNull();
        assertThat(r.getLines().get(0).getUnit()).isEqualTo("KG");
        assertThat(r.isQtyHidden()).isTrue();
    }
}
