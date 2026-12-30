package com.bakery.api.recipe.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.bakery.api.auth.entity.UserRole;
import com.bakery.api.auth.repository.UserRoleRepository;
import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.auth.service.UserRoleService;
import com.bakery.api.production.entity.ItemGroup;
import com.bakery.api.production.repository.ItemGroupRepository;
import com.bakery.api.recipe.dto.RoleRecipeGroupDto;
import com.bakery.api.recipe.entity.RecipeLevel;
import com.bakery.api.recipe.entity.RoleRecipeGroup;
import com.bakery.api.recipe.repository.RoleRecipeGroupRepository;
import com.bakery.framework.entity.EntityStatus;
import com.bakery.framework.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 29/BE-2 (D5): đọc / thay toàn bộ mức xem công thức của một vai trò theo nhóm sản phẩm. Chỉ Admin sửa. */
@Service
@RequiredArgsConstructor
public class RoleRecipeGroupService {

    public static final String NO_GROUP = "Chưa có nhóm";

    private final RoleRecipeGroupRepository repository;
    private final UserRoleRepository userRoleRepository;
    private final ItemGroupRepository itemGroupRepository;
    private final AccessScope scope;

    /** Đủ mọi nhóm đang dùng + dòng "Chưa có nhóm" (itemGroupId null); không có dòng lưu = NONE. */
    @Transactional(readOnly = true)
    public List<RoleRecipeGroupDto.Row> get(UUID roleId) {
        role(roleId);
        Map<UUID, RecipeLevel> saved = new HashMap<>();
        RecipeLevel noGroup = RecipeLevel.NONE;
        for (RoleRecipeGroup r : repository.findByRoleIdIn(List.of(roleId))) {
            if (r.getItemGroupId() == null) noGroup = r.getLevel(); else saved.put(r.getItemGroupId(), r.getLevel());
        }
        List<RoleRecipeGroupDto.Row> out = new ArrayList<>();
        itemGroupRepository.findAllByStatus(EntityStatus.ACTIVE).stream()
                .sorted(Comparator.comparingInt(ItemGroup::getSortOrder).thenComparing(ItemGroup::getName))
                .forEach(g -> out.add(new RoleRecipeGroupDto.Row(g.getId(), g.getName(), saved.getOrDefault(g.getId(), RecipeLevel.NONE))));
        out.add(new RoleRecipeGroupDto.Row(null, NO_GROUP, noGroup));
        return out;
    }

    /** Thay toàn bộ: dòng NONE không lưu (không có dòng = NONE). Nhóm lạ hoặc trùng → 422. Không sửa được vai trò Admin. */
    @Transactional
    public List<RoleRecipeGroupDto.Row> put(UUID roleId, List<RoleRecipeGroupDto.Entry> entries) {
        scope.requireAdmin();
        UserRole role = role(roleId);
        UserRoleService.requireCanEditPermissions(role);
        if (entries == null) throw new IllegalArgumentException("Thiếu danh sách mức xem công thức");
        Set<UUID> seen = new HashSet<>();
        Set<UUID> noGroupKey = new HashSet<>();
        List<RoleRecipeGroup> toSave = new ArrayList<>();
        for (RoleRecipeGroupDto.Entry e : entries) {
            if (e == null || e.level() == null) throw new IllegalArgumentException("Thiếu mức xem công thức");
            boolean fresh = e.itemGroupId() == null ? noGroupKey.add(roleId) : seen.add(e.itemGroupId());
            if (!fresh) throw new IllegalStateException("Mỗi nhóm chỉ chọn một mức");
            if (e.itemGroupId() != null && !itemGroupRepository.existsById(e.itemGroupId())) {
                throw new IllegalStateException("Nhóm sản phẩm không tồn tại");
            }
            if (e.level() != RecipeLevel.NONE) toSave.add(new RoleRecipeGroup(roleId, e.itemGroupId(), e.level()));
        }
        repository.deleteAllByRoleId(roleId);
        repository.flush();
        repository.saveAll(toSave);
        return get(roleId);
    }

    private UserRole role(UUID roleId) {
        return userRoleRepository.findById(roleId).orElseThrow(() -> new ResourceNotFoundException("UserRole", roleId));
    }
}
