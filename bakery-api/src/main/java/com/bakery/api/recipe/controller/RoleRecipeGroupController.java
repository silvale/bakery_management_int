package com.bakery.api.recipe.controller;

import java.util.List;
import java.util.UUID;

import com.bakery.api.recipe.dto.RoleRecipeGroupDto;
import com.bakery.api.recipe.service.RoleRecipeGroupService;
import com.bakery.framework.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 29/BE-2: mức xem công thức của vai trò theo nhóm sản phẩm. Đường dẫn theo contract {@code /roles/{id}/recipe-groups};
 * thêm {@code /user-roles/{id}/recipe-groups} cho cùng họ với {@code /user-roles/{id}/permissions} đang có.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RoleRecipeGroupController {

    private final RoleRecipeGroupService service;

    @RequirePermission(screen = "ROLES", action = "VIEW")
    @GetMapping({"/roles/{roleId}/recipe-groups", "/user-roles/{roleId}/recipe-groups"})
    public List<RoleRecipeGroupDto.Row> get(@PathVariable UUID roleId) { return service.get(roleId); }

    /** Chỉ Admin (kiểm trong service). */
    @RequirePermission(screen = "ROLES", action = "VIEW")
    @PutMapping({"/roles/{roleId}/recipe-groups", "/user-roles/{roleId}/recipe-groups"})
    public List<RoleRecipeGroupDto.Row> put(@PathVariable UUID roleId, @RequestBody List<RoleRecipeGroupDto.Entry> body) {
        return service.put(roleId, body);
    }
}
