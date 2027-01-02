package com.bakery.api.auth.service;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.bakery.api.auth.entity.UserAccount;
import com.bakery.api.auth.repository.RolePermissionRepository;
import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.api.auth.repository.UserRoleRepository;
import com.bakery.api.master.entity.Supplier;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.repository.WarehouseRepository;
import com.bakery.framework.security.BakeryActorResolver;
import com.bakery.framework.security.BakeryUserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * 11: phạm vi truy cập của user hiện tại — kho được gán (D2), NCC được xem giá (D3), giá vốn (D5).
 *
 * <p>Admin ({@code SUPER_ADMIN}) thấy tất cả. Gọi ngoài một request HTTP (job nền, luồng nội bộ không có user)
 * thì không giới hạn; trong một request HTTP mà chưa đăng nhập thì 401. Dữ liệu được cache theo request.
 */
@Component
@RequiredArgsConstructor
public class AccessScope {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    private static final String ATTR_USER = AccessScope.class.getName() + ".user";
    private static final String ATTR_PERMS = AccessScope.class.getName() + ".perms";
    private static final String ATTR_ITEMS = AccessScope.class.getName() + ".items";

    private final BakeryActorResolver actorResolver;
    private final UserAccountRepository userAccountRepository;
    private final WarehouseRepository warehouseRepository;
    private final UserRoleRepository userRoleRepository;
    private final RolePermissionRepository rolePermissionRepository;

    // ── Danh tính ────────────────────────────────────────────

    /** Có user đăng nhập hay không (true cả khi chạy ngoài HTTP là không). */
    private boolean internalCall(BakeryUserPrincipal p) {
        if (p != null) return false;
        if (RequestContextHolder.getRequestAttributes() != null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Chưa đăng nhập.");
        }
        return true;   // luồng nội bộ (job, listener) không có user → không giới hạn
    }

    public boolean isAdmin() {
        BakeryUserPrincipal p = actorResolver.currentUser();
        return internalCall(p) || SUPER_ADMIN.equalsIgnoreCase(p.getRole());
    }

    public void requireAdmin() {
        if (!isAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ Admin được thực hiện thao tác này.");
    }

    public String currentUserId() { return actorResolver.currentUserId(); }

    /** 29/BE-2: id các vai trò của user hiện tại (hiện mỗi tài khoản một vai trò; trả tập để mức công thức lấy cao nhất nếu sau này nhiều vai trò). */
    public Set<UUID> roleIds() {
        return load().map(UserAccount::getRole).filter(java.util.Objects::nonNull).map(r -> r.getId()).map(Set::of).orElse(Set.of());
    }

    /** Quyền theo vai trò (screen:action). Admin luôn true. Cache theo request. */
    public boolean can(String screen, String action) {
        if (isAdmin()) return true;
        if (PermissionService.adminOnly(screen, action)) return false;   // 29/BE-1
        if (load().isEmpty()) return false;   // 31/BE-2: tài khoản đã xóa / không còn → không quyền dù vai trò còn dòng quyền
        String role = actorResolver.currentUser().getRole();
        Set<String> perms = cached(ATTR_PERMS + role, () -> userRoleRepository.findByCode(role)
                .map(r -> rolePermissionRepository.findByIdRoleId(r.getId()).stream()
                        .map(rp -> rp.getId().getScreenCode() + ":" + rp.getId().getActionCode())
                        .collect(Collectors.toSet()))
                .orElse(Set.of()));
        return perms.contains(screen + ":" + action);
    }

    /**
     * 28/BE-13 (D52): quyền ghi trên VAI TRÒ, không có đường tắt Admin. Dùng cho bước duyệt "cấp trên không duyệt thay cấp dưới".
     * Luồng nội bộ (không user) vẫn true.
     */
    public boolean canByRole(String screen, String action) {
        BakeryUserPrincipal p = actorResolver.currentUser();
        if (internalCall(p)) return true;
        if (SUPER_ADMIN.equalsIgnoreCase(p.getRole())) return false;   // SUPER_ADMIN không có dòng quyền, chỉ có đường tắt
        return can(screen, action);
    }

    public void require(String screen, String action) {
        if (!can(screen, action)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    PermissionLabels.denied(screen, action));
        }
    }

    // ── Kho (D2) ─────────────────────────────────────────────

    /** Id các kho user được thấy; Admin/luồng nội bộ → mọi kho. */
    public Set<UUID> warehouseIds() {
        if (isAdmin()) {
            return warehouseRepository.findAll().stream().map(Warehouse::getId).collect(Collectors.toSet());
        }
        return warehouses().stream().map(Warehouse::getId).collect(Collectors.toSet());
    }

    public Set<String> warehouseCodes() {
        if (isAdmin()) return warehouseRepository.findAll().stream().map(Warehouse::getCode).collect(Collectors.toSet());
        return warehouses().stream().map(Warehouse::getCode).collect(Collectors.toSet());
    }

    public List<Warehouse> warehouses() {
        if (isAdmin()) return warehouseRepository.findAll();
        return load().map(u -> List.copyOf(u.getWarehouses())).orElse(List.of());
    }

    public boolean hasWarehouse(UUID warehouseId) {
        return warehouseId != null && (isAdmin() || warehouseIds().contains(warehouseId));
    }

    public boolean hasWarehouseCode(String code) {
        return code != null && (isAdmin() || warehouseCodes().contains(code));
    }

    /** → 403 nếu kho không thuộc phạm vi. */
    public void assertWarehouse(Warehouse w) {
        if (w == null || !hasWarehouse(w.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền với kho " + (w != null ? w.getName() : ""));
        }
    }

    public void assertWarehouseCode(String code) {
        if (!hasWarehouseCode(code)) {
            String name = warehouseRepository.findByCode(code).map(Warehouse::getName).orElse(code);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền với kho " + name);
        }
    }

    /** Cần ít nhất một trong các kho (vd phiếu có kho xuất hoặc kho nhận thuộc phạm vi). Bỏ qua phần tử null. */
    public void assertAnyWarehouse(Warehouse... ws) {
        if (isAdmin()) return;
        for (Warehouse w : ws) if (w != null && hasWarehouse(w.getId())) return;
        String names = java.util.Arrays.stream(ws).filter(java.util.Objects::nonNull).map(Warehouse::getName)
                .collect(Collectors.joining(", "));
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền với kho " + names);
    }

    /** Cần được gán ít nhất một kho có một trong các việc (22). Admin bỏ qua. */
    public void assertAnyWarehouseRole(com.bakery.api.master.entity.WarehouseRole... roles) {
        if (isAdmin()) return;
        for (Warehouse w : warehouses()) {
            for (com.bakery.api.master.entity.WarehouseRole r : roles) if (!w.isExternal() && w.has(r)) return;
        }
        String names = warehouseRepository.findAllByStatus(com.bakery.framework.entity.EntityStatus.ACTIVE).stream()
                .filter(w -> java.util.Arrays.stream(roles).anyMatch(w::has))
                .sorted(java.util.Comparator.comparingInt(Warehouse::getSortOrder).thenComparing(Warehouse::getCode))
                .map(Warehouse::getName).collect(Collectors.joining(" hoặc "));
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền với kho " + names);
    }

    /** 28: mọi endpoint Kho Tổng cần được gán ít nhất một kho của cụm Kho Tổng. Admin bỏ qua. */
    public void assertKhoTong() {
        if (isAdmin()) return;
        List<Warehouse> group = com.bakery.api.master.service.WarehouseRoles.khoTongGroup(
                warehouseRepository.findAllByStatus(com.bakery.framework.entity.EntityStatus.ACTIVE));
        Set<UUID> mine = warehouseIds();
        if (group.stream().anyMatch(w -> mine.contains(w.getId()))) return;
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa được gán kho nào của Kho Tổng.");
    }

    // ── Phạm vi mặt hàng (28/D51) ─────────────────────────────

    /** Chỉ thấy mặt hàng được phân công? Có quyền PROCESSING:ASSIGNED_ONLY và không phải Admin. */
    public boolean assignedOnly() { return !isAdmin() && can("PROCESSING", "ASSIGNED_ONLY"); }

    /** Mặt hàng được phân công cho user hiện tại (cache theo request). Đọc mới mỗi request nên đổi phân công có hiệu lực ngay. */
    public Set<UUID> assignedItemIds() {
        BakeryUserPrincipal p = actorResolver.currentUser();
        if (p == null) return Set.of();
        return cached(ATTR_ITEMS, () -> {
            try {
                return Set.copyOf(userAccountRepository.findAssignedItemIds(UUID.fromString(p.getUserId())));
            } catch (IllegalArgumentException e) {
                return Set.<UUID>of();
            }
        });
    }

    // ── Giá (D3, D5, D6) ─────────────────────────────────────

    public Set<UUID> priceSupplierIds() {
        if (isAdmin()) return Collections.emptySet();   // dùng canSeePurchasePrice, không liệt kê
        return load().map(u -> u.getPriceSuppliers().stream().map(Supplier::getId).collect(Collectors.toSet()))
                .orElse(Set.of());
    }

    /** Xem/nhập giá nhập của NCC này? Admin: luôn. {@code supplierId} null (không NCC) → chỉ Admin. */
    public boolean canSeePurchasePrice(UUID supplierId) {
        if (isAdmin()) return true;
        return supplierId != null && priceSupplierIds().contains(supplierId);
    }

    /**
     * 24/§5.8: xem được số tồn của kho nguồn ở phiếu lấy NL? Admin, hoặc có INVENTORY_REQUESTS:APPROVE và được gán kho đó
     * (quản lý kho, bếp trưởng ở phòng của mình). Kết quả quyền/kho cache theo request như {@link #can}.
     */
    public boolean canSeeStockOf(Warehouse w) {
        if (isAdmin()) return true;
        return w != null && can("INVENTORY_REQUESTS", "APPROVE") && hasWarehouse(w.getId());
    }

    /** Giá vốn, chi phí, giá trị điều chỉnh, doanh thu... — chỉ Admin (D5). */
    public boolean canSeeCost() { return isAdmin(); }

    /** Xem công thức (17/D1): quyền RECIPES:VIEW, Admin luôn có. Theo quyền, không theo tên vai trò. Danh mục BTP theo {@link #canViewItemType} (19). */
    public boolean canViewRecipes() { return can("RECIPES", "VIEW"); }

    /**
     * Xem tab loại mặt hàng ở màn Sản phẩm (19/D2): ITEMS_PRODUCT | ITEMS_SEMI | ITEMS_INGREDIENT :VIEW.
     * Độc lập với {@link #canViewRecipes()}. {@code itemType}: PRODUCT, SEMI_PRODUCT, INGREDIENT (không phân biệt hoa thường).
     */
    public boolean canViewItemType(String itemType) { return can(itemTypeScreen(itemType), "VIEW"); }

    /** Mã màn hình (quyền tab) của loại mặt hàng. Loại lạ → 400. */
    public static String itemTypeScreen(String itemType) {
        return switch (itemType.toUpperCase()) {
            case "PRODUCT"      -> "ITEMS_PRODUCT";
            case "SEMI_PRODUCT" -> "ITEMS_SEMI";
            case "INGREDIENT"   -> "ITEMS_INGREDIENT";
            default -> throw new IllegalArgumentException("Loại mặt hàng không hợp lệ: " + itemType);
        };
    }

    // ── nội bộ ───────────────────────────────────────────────

    private Optional<UserAccount> load() {
        BakeryUserPrincipal p = actorResolver.currentUser();
        if (p == null) return Optional.empty();
        return cached(ATTR_USER, () -> {
            try {
                // 31/BE-2: tài khoản đã xóa coi như không có user → không quyền, không kho.
                return userAccountRepository.findWithScopeById(UUID.fromString(p.getUserId()))
                        .filter(u -> u.getStatus() == com.bakery.framework.entity.EntityStatus.ACTIVE);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        });
    }

    @SuppressWarnings("unchecked")
    private <T> T cached(String attr, java.util.function.Supplier<T> loader) {
        RequestAttributes ra = RequestContextHolder.getRequestAttributes();
        if (ra == null) return loader.get();
        Object v = ra.getAttribute(attr, RequestAttributes.SCOPE_REQUEST);
        if (v == null) {
            v = loader.get();
            ra.setAttribute(attr, v, RequestAttributes.SCOPE_REQUEST);
        }
        return (T) v;
    }
}
