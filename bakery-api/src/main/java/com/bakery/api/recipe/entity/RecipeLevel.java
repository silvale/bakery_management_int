package com.bakery.api.recipe.entity;

import java.util.Collection;

/** 29/BE-2 (D5): mức xem công thức. Thứ tự khai báo = thứ tự tăng dần nên {@link #max} lấy mức cao nhất. */
public enum RecipeLevel {
    /** Không thấy: recipe = null, chi tiết công thức 403. */
    NONE,
    /** Thành phần: tên nguyên liệu và đơn vị, không số lượng, sản lượng. */
    INGREDIENTS,
    /** Định lượng: đủ số lượng, sản lượng. */
    FULL;

    /** Mức cao nhất trong các mức (người nhiều vai trò); rỗng = NONE. */
    public static RecipeLevel max(Collection<RecipeLevel> levels) {
        RecipeLevel best = NONE;
        for (RecipeLevel l : levels) if (l != null && l.compareTo(best) > 0) best = l;
        return best;
    }

    public boolean atLeast(RecipeLevel other) { return compareTo(other) >= 0; }
}
