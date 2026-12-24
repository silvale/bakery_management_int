package com.bakery.api.inventory.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.inventory.repository.StockLotRepository;
import com.bakery.api.master.entity.Ingredient;
import com.bakery.api.master.entity.SemiProduct;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.service.WarehouseRoles;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 28/BE-7: mặt hàng Kho Tổng sắp hết (thiết kế §10): tổng tồn các kho của cụm (trừ Hàng chờ trả) < mức tối thiểu. */
@Service
@RequiredArgsConstructor
public class LowStockService {

    public record Assignee(UUID userId, String fullName) {}

    /**
     * {@code restock} / {@code suggestedQty} (28/BE-21): mức nhập và số gợi ý nhập; {@code supplierId} / {@code supplierName} = NCC mặc định,
     * null + {@code supplierHidden} khi user không có PURCHASE_FLOW:SUPPLIER_VIEW.
     */
    public record LowItem(UUID itemId, String name, String itemType, String unit, BigDecimal stock, BigDecimal min, List<Assignee> assignees,
                          BigDecimal restock, BigDecimal suggestedQty, UUID supplierId, String supplierName, boolean supplierHidden) {}

    /** Số gợi ý nhập = max(mức nhập − tồn, 0); chưa đặt mức nhập → null. */
    static BigDecimal suggested(BigDecimal restock, BigDecimal stock) {
        return restock == null || restock.signum() <= 0 ? null : restock.subtract(stock).max(BigDecimal.ZERO);
    }

    /** Các kho của cụm Kho Tổng tính vào tồn (trừ Hàng chờ trả). */
    private List<UUID> clusterWarehouseIds() {
        return roles.khoTongGroup().stream().filter(w -> !roles.has(w, com.bakery.api.master.entity.WarehouseRole.RETURN_HOLD))
                .map(Warehouse::getId).toList();
    }

    /** 28/BE-21: tồn cụm Kho Tổng của các mặt hàng, cùng cách tính với {@link #lowStock()}; không có hàng → 0. Một query. */
    @Transactional(readOnly = true)
    public Map<UUID, BigDecimal> stockOf(java.util.Collection<UUID> itemIds) {
        Map<UUID, BigDecimal> out = new java.util.HashMap<>();
        itemIds.forEach(id -> out.put(id, BigDecimal.ZERO));
        List<UUID> whIds = clusterWarehouseIds();
        if (itemIds.isEmpty() || whIds.isEmpty()) return out;
        for (Object[] r : stockLotRepository.sumStockByItems(itemIds, whIds)) out.put((UUID) r[0], (BigDecimal) r[1]);
        return out;
    }

    private final StockLotRepository stockLotRepository;
    private final com.bakery.api.master.repository.ItemLookupRepository itemRepository;
    private final UserAccountRepository userAccountRepository;
    private final WarehouseRoles roles;
    private final AccessScope scope;

    /**
     * Mặt hàng hiện cho user: NV Xử lý (chỉ phần việc được giao) → đúng mặt hàng được giao; người khác → NL, và hàng gia công
     * khi xem được danh mục hàng gia công (19). Hàm thuần để test.
     */
    static boolean visible(boolean assignedOnly, Set<UUID> assigned, UUID itemId, String itemType, boolean canViewSemi) {
        if (assignedOnly) return assigned.contains(itemId);
        return "INGREDIENT".equals(itemType) || ("SEMI_PRODUCT".equals(itemType) && canViewSemi);
    }

    @Transactional(readOnly = true)
    public List<LowItem> lowStock() {
        scope.require("PROCESSING", "VIEW");
        scope.assertKhoTong();
        List<UUID> whIds = clusterWarehouseIds();
        if (whIds.isEmpty()) return List.of();
        boolean only = scope.assignedOnly();
        Set<UUID> assigned = only ? scope.assignedItemIds() : Set.of();
        boolean canSemi = scope.canViewItemType("SEMI_PRODUCT");
        boolean seeSupplier = scope.can("PURCHASE_FLOW", "SUPPLIER_VIEW");   // D55, BE-21
        Map<UUID, LowItem> found = new LinkedHashMap<>();
        for (Object[] r : stockLotRepository.findLowStockRaw(whIds)) {
            UUID id = (UUID) r[0];
            String type = typeOf((Class<?>) r[2]);
            if (!visible(only, assigned, id, type, canSemi)) continue;
            BigDecimal restock = (BigDecimal) r[6], stock = (BigDecimal) r[4];
            found.put(id, new LowItem(id, (String) r[1], type, (String) r[3], stock, (BigDecimal) r[5], new ArrayList<>(),
                    restock, suggested(restock, stock), null, null, !seeSupplier));
        }
        if (!found.isEmpty() && seeSupplier) {
            for (Object[] s : itemRepository.findDefaultSuppliers(found.keySet())) {
                LowItem x = found.get((UUID) s[0]);
                found.put(x.itemId(), new LowItem(x.itemId(), x.name(), x.itemType(), x.unit(), x.stock(), x.min(), x.assignees(),
                        x.restock(), x.suggestedQty(), (UUID) s[1], (String) s[2], false));
            }
        }
        if (!found.isEmpty()) {
            for (Object[] a : userAccountRepository.findAssigneesRaw(found.keySet())) {
                found.get((UUID) a[0]).assignees().add(new Assignee((UUID) a[1], (String) a[2]));
            }
        }
        return new ArrayList<>(found.values());
    }

    private static String typeOf(Class<?> c) {
        if (Ingredient.class.isAssignableFrom(c)) return "INGREDIENT";
        if (SemiProduct.class.isAssignableFrom(c)) return "SEMI_PRODUCT";
        return "PRODUCT";
    }
}
