package com.bakery.api.recipe.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.bakery.api.recipe.entity.RoleRecipeGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleRecipeGroupRepository extends JpaRepository<RoleRecipeGroup, UUID> {

    /** Mức của các vai trò (chỉ mục uq_role_recipe_group bắt đầu bằng role_id). */
    List<RoleRecipeGroup> findByRoleIdIn(Collection<UUID> roleIds);

    @Modifying
    @Query("DELETE FROM RoleRecipeGroup r WHERE r.roleId = :roleId")
    void deleteAllByRoleId(@Param("roleId") UUID roleId);
}
