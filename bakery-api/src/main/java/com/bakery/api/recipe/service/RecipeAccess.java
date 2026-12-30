package com.bakery.api.recipe.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.master.entity.Item;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.recipe.entity.Recipe;
import com.bakery.api.recipe.entity.RecipeLevel;
import com.bakery.api.recipe.entity.RoleRecipeGroup;
import com.bakery.api.recipe.repository.RoleRecipeGroupRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * 29/BE-2 (D4, D5): mức xem công thức của user hiện tại với từng món, theo nhóm sản phẩm của món. Admin luôn FULL; nhiều vai trò
 * lấy mức cao nhất. Bảng mức nạp một lần mỗi request (một query theo vai trò), không query theo từng món.
 */
@Component
@RequiredArgsConstructor
public class RecipeAccess {

    private static final String ATTR = RecipeAccess.class.getName() + ".levels";

    private final AccessScope scope;
    private final RoleRecipeGroupRepository repository;
    private final ItemLookupRepository itemRepository;

    /** Bảng mức đã gộp các vai trò: nhóm → mức; {@code noGroup} cho món chưa có nhóm; {@code admin} = luôn FULL. */
    record Levels(boolean admin, Map<UUID, RecipeLevel> byGroup, RecipeLevel noGroup) {
        RecipeLevel of(UUID groupId) {
            if (admin) return RecipeLevel.FULL;
            return groupId == null ? noGroup : byGroup.getOrDefault(groupId, RecipeLevel.NONE);
        }
    }

    /** Gộp các dòng của các vai trò: mỗi nhóm lấy mức cao nhất (hàm thuần để test). */
    static Levels merge(List<RoleRecipeGroup> rows) {
        Map<UUID, RecipeLevel> byGroup = new HashMap<>();
        RecipeLevel noGroup = RecipeLevel.NONE;
        for (RoleRecipeGroup r : rows) {
            if (r.getItemGroupId() == null) noGroup = RecipeLevel.max(List.of(noGroup, r.getLevel()));
            else byGroup.merge(r.getItemGroupId(), r.getLevel(), (a, b) -> RecipeLevel.max(List.of(a, b)));
        }
        return new Levels(false, byGroup, noGroup);
    }

    private Levels levels() {
        RequestAttributes ra = RequestContextHolder.getRequestAttributes();
        if (ra != null) {
            Object v = ra.getAttribute(ATTR, RequestAttributes.SCOPE_REQUEST);
            if (v instanceof Levels l) return l;
        }
        Levels l;
        if (scope.isAdmin()) {
            l = new Levels(true, Map.of(), RecipeLevel.FULL);
        } else {
            Set<UUID> roles = scope.roleIds();
            l = roles.isEmpty() ? new Levels(false, Map.of(), RecipeLevel.NONE) : merge(repository.findByRoleIdIn(roles));
        }
        if (ra != null) ra.setAttribute(ATTR, l, RequestAttributes.SCOPE_REQUEST);
        return l;
    }

    /** Mức với nhóm này ({@code null} = chưa có nhóm). */
    public RecipeLevel levelOfGroup(UUID groupId) { return levels().of(groupId); }

    public RecipeLevel levelOf(Item item) {
        if (item == null) return RecipeLevel.NONE;
        return levels().of(item.getItemGroup() == null ? null : item.getItemGroup().getId());
    }

    /** Mức của món mà công thức này thuộc về (thành phẩm hoặc hàng gia công). */
    public RecipeLevel levelOf(Recipe recipe) {
        return levelOf(recipe.getProduct() != null ? recipe.getProduct() : recipe.getSemiProduct());
    }

    /** Admin: không cần lọc theo nhóm. */
    public boolean isUnrestricted() { return levels().admin(); }

    /** Id các nhóm user thấy ít nhất mức Thành phần (không tính "chưa có nhóm"). */
    public Set<UUID> readableGroupIds() {
        Set<UUID> out = new HashSet<>();
        levels().byGroup().forEach((g, l) -> { if (l.atLeast(RecipeLevel.INGREDIENTS)) out.add(g); });
        return out;
    }

    /** Món chưa có nhóm thấy ít nhất mức Thành phần? */
    public boolean readableNoGroup() { return levels().noGroup().atLeast(RecipeLevel.INGREDIENTS); }

    /** Có thấy công thức của ít nhất một nhóm nào đó (hoặc Admin)? Dùng cho bộ lọc "có công thức" để không lộ sự tồn tại. */
    public boolean readsAny() { return isUnrestricted() || readableNoGroup() || !readableGroupIds().isEmpty(); }

    /** 403 nếu user không thấy công thức của món này. */
    public void requireReadable(RecipeLevel level) {
        if (level == RecipeLevel.NONE) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền xem công thức này");
    }

    /** Mức của món theo id (tra nhóm hiện tại trong DB): dùng cho bản sửa đổi cũ và các endpoint nhận id. */
    public RecipeLevel levelOfItemId(UUID itemId) {
        if (isUnrestricted()) return RecipeLevel.FULL;
        List<Object[]> rows = itemRepository.findGroupInfo(List.of(itemId));
        return rows.isEmpty() ? RecipeLevel.NONE : levels().of((UUID) rows.get(0)[2]);
    }

    /** 403 nếu có món trong danh sách không ở mức Định lượng (file xuất, tính giá vốn có số lượng). Nêu tên các món bị chặn. */
    public void requireFull(Collection<UUID> itemIds) {
        if (isUnrestricted() || itemIds.isEmpty()) return;
        List<String> blocked = new java.util.ArrayList<>();
        for (Object[] r : itemRepository.findGroupInfo(itemIds)) {
            if (!levels().of((UUID) r[2]).atLeast(RecipeLevel.FULL)) blocked.add((String) r[1]);
        }
        if (!blocked.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền xem đủ định lượng công thức của: " + String.join(", ", blocked));
        }
    }
}
