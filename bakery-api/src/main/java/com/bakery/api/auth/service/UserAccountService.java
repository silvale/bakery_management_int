package com.bakery.api.auth.service;

import java.util.UUID;

import com.bakery.api.auth.dto.UserAccountRequest;
import com.bakery.api.auth.dto.UserAccountResponse;
import com.bakery.api.auth.entity.UserAccount;
import com.bakery.api.auth.entity.UserRole;
import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.api.auth.repository.UserRoleRepository;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.repository.BaseRepository;
import com.bakery.framework.repository.CommandRequestRepository;
import com.bakery.framework.security.BakeryActorResolver;
import com.bakery.framework.service.AbstractBakeryAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class UserAccountService extends AbstractBakeryAdminService<UserAccount, UserAccountRequest, UserAccountResponse> {

    private final UserAccountRepository repository;
    private final UserRoleRepository roleRepository;
    private final CommandRequestRepository commandRequestRepository;
    private final BakeryActorResolver actorResolver;
    private final PasswordEncoder passwordEncoder;
    private final com.bakery.api.auth.repository.RefreshTokenRepository refreshTokenRepository;
    private final RoleDefaultsService roleDefaults;
    private final com.bakery.api.master.repository.WarehouseRepository warehouseRepository;
    private final com.bakery.api.master.repository.SupplierRepository supplierRepository;

    @Override protected BaseRepository<UserAccount> getRepository() { return repository; }
    @Override protected BakeryActorResolver getActorResolver() { return actorResolver; }
    @Override protected CommandRequestRepository getCommandRequestRepository() { return commandRequestRepository; }
    @Override protected String getEntityName() { return "UserAccount"; }
    @Override protected boolean isAutoApprove() { return true; }

    @Override
    protected UserAccount toEntity(UserAccountRequest req) {
        if (!StringUtils.hasText(req.password())) {
            throw new IllegalArgumentException("Password không được để trống khi tạo tài khoản mới.");
        }
        UserAccount e = new UserAccount();
        e.setUsername(req.username());
        e.setFullName(req.fullName());
        e.setPasswordHash(passwordEncoder.encode(req.password()));
        if (req.roleId() != null) {
            e.setRole(findRole(req.roleId()));
        }
        // 11/BE-2: không gửi → điền theo vai trò
        e.getWarehouses().addAll(req.warehouseIds() != null ? findWarehouses(req.warehouseIds())
                : roleDefaults.defaultWarehouses(e.getRole()));
        e.getPriceSuppliers().addAll(req.priceSupplierIds() != null ? findSuppliers(req.priceSupplierIds())
                : roleDefaults.defaultPriceSuppliers(e.getRole()));
        requireWarehouse(e);
        return e;
    }

    @Override
    protected void applyUpdate(UserAccount e, UserAccountRequest req) {
        e.setUsername(req.username());
        e.setFullName(req.fullName());
        if (StringUtils.hasText(req.password())) {
            e.setPasswordHash(passwordEncoder.encode(req.password()));
        }
        e.setRole(req.roleId() != null ? findRole(req.roleId()) : null);
        if (req.warehouseIds() != null) {   // có gửi → thay toàn bộ; không gửi → giữ nguyên
            e.getWarehouses().clear();
            e.getWarehouses().addAll(findWarehouses(req.warehouseIds()));
        }
        if (req.priceSupplierIds() != null) {
            e.getPriceSuppliers().clear();
            e.getPriceSuppliers().addAll(findSuppliers(req.priceSupplierIds()));
        }
        requireWarehouse(e);
    }

    /** User không phải Admin phải có ít nhất một kho (11/D2). */
    private void requireWarehouse(UserAccount e) {
        boolean admin = e.getRole() != null && AccessScope.SUPER_ADMIN.equalsIgnoreCase(e.getRole().getCode());
        if (e.getRole() != null && !admin && e.getWarehouses().isEmpty()) {
            throw new IllegalArgumentException("Phải gán ít nhất một kho");
        }
    }

    private java.util.List<com.bakery.api.master.entity.Warehouse> findWarehouses(java.util.List<UUID> ids) {
        var list = ids.stream().distinct().map(id -> warehouseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse", id))).toList();
        // 22/§5.3: nơi nhận ngoài không gán nhân viên
        list.stream().filter(com.bakery.api.master.entity.Warehouse::isExternal).findFirst().ifPresent(w -> {
            throw new IllegalStateException("Kho " + w.getName() + " là nơi nhận ngoài, không gán nhân viên");
        });
        return list;
    }

    private java.util.List<com.bakery.api.master.entity.Supplier> findSuppliers(java.util.List<UUID> ids) {
        return ids.stream().distinct().map(id -> supplierRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier", id))).toList();
    }

    /** 31/BE-2: không tự xóa chính mình; xóa xong thì mọi phiên đăng nhập của tài khoản hết hiệu lực. */
    @Override
    protected void beforeDelete(UserAccount e) {
        if (e.getId() != null && e.getId().toString().equals(actorResolver.currentUserId())) {
            throw new IllegalStateException("Không thể xóa chính tài khoản đang đăng nhập.");
        }
    }

    @Override
    protected void afterDelete(UUID id) {
        refreshTokenRepository.revokeAllByUserId(id);
    }

    @Override
    protected UserAccountResponse toResponse(UserAccount e) {
        return UserAccountResponse.from(e);
    }

    /**
     * Đổi mật khẩu — không cần approval flow.
     */
    @Transactional
    public UserAccountResponse changePassword(UUID userId, String newPassword) {
        if (!StringUtils.hasText(newPassword)) {
            throw new IllegalArgumentException("Mật khẩu mới không được để trống.");
        }
        UserAccount account = repository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("UserAccount", userId));
        account.setPasswordHash(passwordEncoder.encode(newPassword));
        return toResponse(repository.save(account));
    }

    private UserRole findRole(UUID roleId) {
        return roleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("UserRole", roleId));
    }
}
