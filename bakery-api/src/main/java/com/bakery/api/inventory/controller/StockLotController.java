package com.bakery.api.inventory.controller;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;

import com.bakery.api.inventory.dto.StockLotResponse;
import com.bakery.api.inventory.repository.StockLotRepository;
import com.bakery.api.inventory.service.StockLotService;
import com.bakery.api.master.entity.Ingredient;
import com.bakery.api.master.entity.SemiProduct;
import com.bakery.framework.controller.BakeryAdminResource;
import com.bakery.framework.dto.RejectRequest;
import com.bakery.framework.metadata.ReferenceValue;
import com.bakery.framework.service.BakeryAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only API xem tồn kho.
 *
 * GET /api/v1/stock-lots                        → tất cả lots (phân trang)
 * GET /api/v1/stock-lots/all                    → tất cả lots (không phân trang)
 * GET /api/v1/stock-lots/{id}                   → chi tiết 1 lot
 * GET /api/v1/stock-lots?warehouse.code=MAIN    → lọc theo kho
 * GET /api/v1/stock-lots?item.code=ING-BOT-555 → lọc theo nguyên liệu
 * GET /api/v1/stock-lots/summary                → tổng tồn kho theo item × warehouse
 * GET /api/v1/stock-lots/summary?warehouseCode=MAIN → lọc theo kho cụ thể
 *   (mỗi dòng kèm itemType, unit, itemGroup để FE tách tab theo loại)
 */
@RestController
@RequestMapping("/api/v1/stock-lots")
@RequiredArgsConstructor
public class StockLotController extends BakeryAdminResource<Void, StockLotResponse> {

    private final StockLotService service;
    private final StockLotRepository stockLotRepository;
    private final com.bakery.api.auth.service.AccessScope scope;
    private final com.bakery.api.master.repository.ItemPackagingRepository itemPackagingRepository;
    private final com.bakery.api.master.repository.ItemLookupRepository itemRepository;
    private final com.bakery.api.master.service.WarehouseRoles warehouseRoles;

    @Override
    protected String screenCode() { return "STOCK_SUMMARY"; }

    @Override
    protected BakeryAdminService<Void, StockLotResponse> getService() {
        return service;
    }

    // ── Block inherited mutating endpoints (stock lots are managed internally) ──

    @Override
    @PostMapping
    public ResponseEntity<StockLotResponse> create(@RequestBody Void body) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @Override
    @PutMapping("/{id}")
    public ResponseEntity<StockLotResponse> update(@PathVariable UUID id, @RequestBody Void body) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @Override
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @Override
    @PostMapping("/{id}/approve")
    public ResponseEntity<StockLotResponse> approve(@PathVariable UUID id) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @Override
    @PostMapping("/{id}/reject")
    public ResponseEntity<StockLotResponse> reject(@PathVariable UUID id, @RequestBody RejectRequest request) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    /**
     * Tổng tồn kho theo item × warehouse, gộp tất cả lot.
     * Chỉ trả: item (code + name), warehouse, totalQtyRemaining.
     * Query param: warehouseCode (optional) — lọc theo kho cụ thể.
     */
    @com.bakery.framework.security.RequirePermission(screen = "STOCK_SUMMARY", action = "VIEW")
    @GetMapping("/summary")
    public List<StockLotResponse> getSummary(
            @RequestParam(required = false) String warehouseCode) {
        // 11/D2: có warehouseCode → phải thuộc kho được gán (403); không có → chỉ dòng của kho được gán
        if (warehouseCode != null && !warehouseCode.isBlank()) scope.assertWarehouseCode(warehouseCode);
        List<Object[]> rows = stockLotRepository.findStockSummaryRaw(warehouseCode);
        if (!scope.isAdmin()) {
            Set<String> mine = scope.warehouseCodes();
            rows = rows.stream().filter(r -> mine.contains((String) r[2])).toList();
        }
        // 28/BE-7: NV Xử lý (chỉ phần việc được giao) ở các kho cụm Kho Tổng chỉ thấy mặt hàng được giao
        if (scope.assignedOnly()) {
            Set<String> cluster = warehouseRoles.khoTongGroup().stream().map(com.bakery.api.master.entity.Warehouse::getCode).collect(Collectors.toSet());
            Set<String> mineCodes = new java.util.HashSet<>();
            itemRepository.findAllById(scope.assignedItemIds()).forEach(i -> mineCodes.add(i.getCode()));
            rows = rows.stream().filter(r -> !cluster.contains((String) r[2]) || mineCodes.contains((String) r[0])).toList();
        }
        // 07: quy cách mặc định của cả danh sách trong 1 query
        Map<String, StockLotResponse.DefaultPackaging> packaging = new HashMap<>();
        Set<String> codes = rows.stream().map(r -> (String) r[0]).collect(Collectors.toSet());
        if (!codes.isEmpty()) {
            itemPackagingRepository.findDefaultByItemCodes(codes).forEach(p -> packaging.putIfAbsent(
                    p.getItem().getCode(),
                    new StockLotResponse.DefaultPackaging(p.getName(), p.getQtyPerPack(), p.getItem().getUnit())));
        }
        // 28/BE-2: tồn theo quy cách, một query cho cả danh sách
        Map<String, List<StockLotResponse.PackStock>> packs = new HashMap<>();
        for (Object[] p : stockLotRepository.findStockByPackaging(warehouseCode)) {
            BigDecimal qty = (BigDecimal) p[5];
            BigDecimal per = (BigDecimal) p[4];
            StockLotResponse.PackagingRef ref = p[2] == null ? null : new StockLotResponse.PackagingRef((UUID) p[2], (String) p[3], per);
            packs.computeIfAbsent(p[0] + "|" + p[1], k -> new java.util.ArrayList<>()).add(new StockLotResponse.PackStock(
                    ref, ref == null ? qty : com.bakery.api.inventory.service.PackFilter.packsOf(qty, per), qty));
        }
        packs.values().forEach(l -> l.sort(java.util.Comparator.comparing((StockLotResponse.PackStock x) -> x.packaging() == null)
                .thenComparing(x -> x.packaging() == null ? BigDecimal.ZERO : x.packaging().qtyPerPack(), java.util.Comparator.reverseOrder())));
        return rows.stream()
                .map(row -> {
                    StockLotResponse r = new StockLotResponse();
                    r.setPacks(packs.getOrDefault(row[0] + "|" + row[2], List.of()));
                    r.setItem(new ReferenceValue((String) row[0], (String) row[1]));
                    r.setWarehouse(new ReferenceValue((String) row[2], (String) row[3]));
                    r.setTotalQtyRemaining((BigDecimal) row[4]);
                    r.setUnit((String) row[5]);
                    r.setItemType(toItemType((Class<?>) row[6]));
                    if (row[7] != null) r.setItemGroup(new ReferenceValue((String) row[7], (String) row[8]));
                    r.setMinStockQuantity((BigDecimal) row[9]);
                    r.setRestockQuantity((BigDecimal) row[10]);
                    r.setDefaultPackaging(packaging.get((String) row[0]));
                    return r;
                })
                .toList();
    }

    private static String toItemType(Class<?> c) {
        if (Ingredient.class.isAssignableFrom(c)) return "INGREDIENT";
        if (SemiProduct.class.isAssignableFrom(c)) return "SEMI_PRODUCT";
        return "PRODUCT";
    }
}
