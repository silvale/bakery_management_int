package com.bakery.api.auth.service;

import java.util.UUID;

import com.bakery.api.auth.repository.RolePermissionRepository;
import com.bakery.api.auth.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kiểm tra quyền truy cập theo role + screen + action.
 *
 * <p>SUPER_ADMIN luôn bypass mọi kiểm tra.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PermissionService {

    private static final String SUPER_ADMIN = "SUPER_ADMIN";

    /** 29/BE-1 (D2, D3): mặt hàng, công thức, nhóm hàng chỉ Admin ghi; vai trò khác chỉ có các thao tác đọc dưới đây. */
    private static final java.util.Set<String> ADMIN_WRITE_SCREENS = java.util.Set.of("ITEMS", "RECIPES", "ITEM_GROUPS");
    private static final java.util.Set<String> READ_ACTIONS = java.util.Set.of("VIEW", "HISTORY");

    /** Thao tác này chỉ Admin được làm, kể cả khi vai trò còn dòng quyền cũ trong role_permission. */
    public static boolean adminOnly(String screenCode, String actionCode) {
        return ADMIN_WRITE_SCREENS.contains(screenCode) && !READ_ACTIONS.contains(actionCode);
    }

    private final UserRoleRepository userRoleRepository;
    private final RolePermissionRepository rolePermissionRepository;

    /**
     * Kiểm tra roleCode có quyền thực hiện action trên screen không.
     *
     * @param roleCode   mã role lấy từ JWT claim "role"
     * @param screenCode mã màn hình (VD: "ITEMS", "PROD_REQUESTS")
     * @param actionCode mã action (VD: "VIEW", "APPROVE", "DELETE")
     * @return true nếu được phép
     */
    @Transactional(readOnly = true)
    public boolean hasPermission(String roleCode, String screenCode, String actionCode) {
        if (SUPER_ADMIN.equalsIgnoreCase(roleCode)) {
            return true;
        }
        if (adminOnly(screenCode, actionCode)) return false;

        return userRoleRepository.findByCode(roleCode)
                .map(role -> rolePermissionRepository.existsByIdRoleIdAndIdScreenCodeAndIdActionCode(
                        role.getId(), screenCode, actionCode))
                .orElse(false);
    }

    /**
     * Overload tiện dụng khi đã có roleId (tránh lookup lại DB).
     */
    @Transactional(readOnly = true)
    public boolean hasPermissionById(String roleCode, UUID roleId, String screenCode, String actionCode) {
        if (SUPER_ADMIN.equalsIgnoreCase(roleCode)) {
            return true;
        }
        if (adminOnly(screenCode, actionCode)) return false;
        return rolePermissionRepository.existsByIdRoleIdAndIdScreenCodeAndIdActionCode(
                roleId, screenCode, actionCode);
    }
}
