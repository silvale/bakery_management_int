package com.bakery.api.recipe.dto;

import java.util.UUID;

import com.bakery.api.recipe.entity.RecipeLevel;

/** 29/BE-2: GET /user-roles/{id}/recipe-groups trả {@link Row}, PUT nhận {@link Entry}. */
public final class RoleRecipeGroupDto {

    private RoleRecipeGroupDto() {}

    /** {@code itemGroupId} null = món chưa có nhóm ("Chưa có nhóm"). */
    public record Row(UUID itemGroupId, String itemGroupName, RecipeLevel level) {}

    public record Entry(UUID itemGroupId, RecipeLevel level) {}
}
