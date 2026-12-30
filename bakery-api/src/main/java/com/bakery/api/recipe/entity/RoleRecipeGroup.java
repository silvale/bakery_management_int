package com.bakery.api.recipe.entity;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 29/BE-2: mức xem công thức của một vai trò với một nhóm sản phẩm ({@code itemGroupId} null = món chưa có nhóm). */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "role_recipe_group")
public class RoleRecipeGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "role_id", nullable = false)
    private UUID roleId;

    @Column(name = "item_group_id")
    private UUID itemGroupId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RecipeLevel level;

    public RoleRecipeGroup(UUID roleId, UUID itemGroupId, RecipeLevel level) {
        this.roleId = roleId;
        this.itemGroupId = itemGroupId;
        this.level = level;
    }
}
