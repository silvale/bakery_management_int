package com.bakery.api.master.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.bakery.api.master.dto.ItemRequest;
import com.bakery.api.master.entity.Ingredient;
import com.bakery.api.recipe.dto.RecipeLineRequest;
import com.bakery.api.recipe.entity.Recipe;
import com.bakery.api.recipe.entity.RecipeLine;
import org.junit.jupiter.api.Test;

class ItemSameRecipeTest {

    private static ItemRequest req(String note, BigDecimal yield, List<RecipeLineRequest> lines) {
        return new ItemRequest("PRODUCT", "C", "n", "KG", null, null, null, false, null, null, null, null, null, note, yield, lines, null);
    }

    @Test
    void khongTaoVersionThuaKhiCongThucKhongDoi() {   // 29/BE-1
        UUID ing = UUID.randomUUID();
        Ingredient i = new Ingredient();
        i.setId(ing);
        Recipe cur = new Recipe();
        cur.setNote("n");
        cur.setYieldQuantity(new BigDecimal("2.0"));
        RecipeLine l = new RecipeLine();
        l.setItem(i); l.setQuantity(new BigDecimal("1.50")); l.setUnit("KG"); l.setSortOrder(1);
        cur.getLines().add(l);

        RecipeLineRequest same = new RecipeLineRequest(ing, new BigDecimal("1.5"), "KG", 1);
        assertThat(ItemService.sameAsActive(cur, req("n", new BigDecimal("2"), List.of(same)))).isTrue();
        assertThat(ItemService.sameAsActive(cur, req("n", new BigDecimal("2"), List.of(new RecipeLineRequest(ing, new BigDecimal("1.6"), "KG", 1))))).isFalse();
        assertThat(ItemService.sameAsActive(cur, req("khác", new BigDecimal("2"), List.of(same)))).isFalse();
        assertThat(ItemService.sameAsActive(cur, req("n", null, List.of(same)))).isFalse();
        assertThat(ItemService.sameAsActive(cur, req("n", new BigDecimal("2"), List.of(same, same)))).isFalse();
        assertThat(ItemService.sameAsActive(null, req("n", null, List.of(same)))).isFalse();
    }
}
