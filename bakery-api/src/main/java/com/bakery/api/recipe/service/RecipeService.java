/*
 * Copyright (c) 2024 Bakery Management System
 */
package com.bakery.api.recipe.service;

import java.util.List;
import java.util.UUID;

import com.bakery.api.master.entity.Item;
import com.bakery.api.master.entity.Product;
import com.bakery.api.master.entity.SemiProduct;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.recipe.dto.RecipeLineRequest;
import com.bakery.api.recipe.dto.RecipeLineResponse;
import com.bakery.api.recipe.dto.RecipeRequest;
import com.bakery.api.recipe.dto.RecipeResponse;
import com.bakery.api.recipe.entity.Recipe;
import com.bakery.api.recipe.entity.RecipeLevel;
import com.bakery.api.recipe.entity.RecipeLine;
import com.bakery.api.recipe.repository.RecipeRepository;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.metadata.ReferenceValue;
import com.bakery.framework.repository.BaseRepository;
import com.bakery.framework.repository.CommandRequestRepository;
import com.bakery.framework.security.BakeryActorResolver;
import com.bakery.framework.service.AbstractBakeryAdminService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quản lý công thức sản phẩm (Recipe).
 *
 * <p>Flow (29/BE-1: chỉ Admin ghi, không còn bước duyệt):
 * 1. Tạo recipe → APPROVED và dùng ngay (is_active=true, version tự tăng, version cũ cùng món tắt, giá vốn tính lại)
 * 2. Sửa → sửa trực tiếp; công thức đang dùng thì tính lại giá vốn
 * 3. Clone → bản sao APPROVED nhưng chưa dùng, parentRecipeId = gốc, version tự tăng; Activate để dùng
 * 4. Bản PENDING_APPROVAL cũ vẫn approve / reject được
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecipeService
        extends AbstractBakeryAdminService<Recipe, RecipeRequest, RecipeResponse> {

    private final RecipeRepository recipeRepository;
    private final ItemLookupRepository itemRepository;
    private final CommandRequestRepository commandRequestRepository;
    private final BakeryActorResolver actorResolver;
    private final RecipeCostService recipeCostService;
    private final com.bakery.api.master.repository.UnitConversionRepository unitConversionRepository;
    private final RecipeAccess recipeAccess;

    // ── Framework wiring ─────────────────────────────────────────

    @Override protected BaseRepository<Recipe> getRepository() { return recipeRepository; }
    @Override public Class<Recipe> getEntityClass() { return Recipe.class; }
    @Override protected BakeryActorResolver getActorResolver() { return actorResolver; }
    @Override protected CommandRequestRepository getCommandRequestRepository() { return commandRequestRepository; }
    @Override protected String getEntityName() { return "Recipe"; }

    // ── Mapping ──────────────────────────────────────────────────

    @Override
    protected Recipe toEntity(RecipeRequest req) {
        validateTarget(req);
        Recipe recipe = new Recipe();
        applyTarget(recipe, req);
        recipe.setNote(req.note());
        recipe.setActive(false);
        applyLines(recipe, req.lines());
        return recipe;
    }

    @Override
    protected void applyUpdate(Recipe recipe, RecipeRequest req) {
        // 29/BE-1: chỉ Admin sửa và không còn bước duyệt → sửa trực tiếp (lịch sử Envers giữ bản cũ)
        recipe.setNote(req.note());
        recipe.getLines().clear();
        applyLines(recipe, req.lines());
    }

    /** Mức xem theo nhóm của món (29/BE-2): NONE → 403, Thành phần → ẩn số lượng và sản lượng. */
    @Override
    protected RecipeResponse toResponse(Recipe recipe) {
        RecipeLevel level = recipeAccess.levelOf(recipe);
        recipeAccess.requireReadable(level);
        return mapToResponse(recipe, level);
    }

    /** Dựng response theo mức đã biết (ItemService đã tính mức theo nhóm của món). */
    public RecipeResponse mapToResponse(Recipe recipe, RecipeLevel level) {
        RecipeResponse r = new RecipeResponse();
        r.applyFrom(recipe);
        r.setVersion(recipe.getVersion());
        r.setActive(recipe.isActive());
        r.setNote(recipe.getNote());
        r.setYieldQuantity(recipe.getYieldQuantity());
        if (recipe.getParentRecipe() != null) {
            r.setParentRecipeId(recipe.getParentRecipe().getId());
        }
        if (recipe.getProduct() != null) {
            r.setProduct(new ReferenceValue(recipe.getProduct().getCode(), recipe.getProduct().getName()));
        }
        if (recipe.getSemiProduct() != null) {
            r.setSemiProduct(new ReferenceValue(recipe.getSemiProduct().getCode(), recipe.getSemiProduct().getName()));
        }
        r.setLines(recipe.getLines().stream().map(this::toLineResponse).toList());
        if (level != RecipeLevel.FULL) maskQuantities(r);
        return r;
    }

    /** Mức Thành phần: giữ tên nguyên liệu và đơn vị, bỏ số lượng và sản lượng. */
    static void maskQuantities(RecipeResponse r) {
        r.setYieldQuantity(null);
        if (r.getLines() != null) r.getLines().forEach(l -> l.setQuantity(null));
        r.setQtyHidden(true);
    }

    private RecipeLineResponse toLineResponse(RecipeLine line) {
        RecipeLineResponse lr = new RecipeLineResponse();
        lr.setId(line.getId());
        lr.setQuantity(line.getQuantity());
        lr.setUnit(line.getUnit());
        lr.setSortOrder(line.getSortOrder());
        if (line.getItem() != null) {
            lr.setItem(new ReferenceValue(line.getItem().getCode(), line.getItem().getName()));
            lr.setItemType(itemType(line.getItem()));
        }
        return lr;
    }

    // ── Lifecycle hooks ──────────────────────────────────────────

    /** 29/BE-1 (D7): Admin lưu là APPROVED; bản chờ duyệt cũ vẫn duyệt / từ chối được. */
    @Override
    protected boolean isAutoApprove() { return true; }

    /** Công thức tạo mới dùng ngay (version cũ cùng món tắt, giá vốn tính lại) như khi Admin bấm bật dùng. */
    @Override
    protected void afterCreate(Recipe recipe) {
        recipe.setApprovedAt(java.time.Instant.now());
        recipe.setApprovedBy(actorResolver.currentUsername());
        activate(recipe.getId());
    }

    /** Sửa công thức đang dùng: tính lại giá vốn của món theo định lượng mới. */
    @Override
    protected void afterUpdate(Recipe recipe) {
        if (recipe.isActive()) recalcUnitCost(recipe);
    }

    /** Auto-increment version trước khi tạo. */
    @Override
    protected void beforeCreate(Recipe recipe) {
        int nextVersion;
        if (recipe.getProduct() != null) {
            nextVersion = recipeRepository.maxVersionByProduct(recipe.getProduct().getId()) + 1;
        } else {
            nextVersion = recipeRepository.maxVersionBySemiProduct(recipe.getSemiProduct().getId()) + 1;
        }
        recipe.setVersion(nextVersion);
    }

    // ── Xem theo mức (29/BE-2) ───────────────────────────────────

    /** Danh sách chỉ gồm công thức của món user thấy ít nhất mức Thành phần (lọc ở truy vấn nên phân trang đúng). */
    @Override
    public org.springframework.data.domain.Page<RecipeResponse> findAll(
            org.springframework.util.MultiValueMap<String, String> params, org.springframework.data.domain.Pageable pageable) {
        var spec = com.bakery.framework.util.SpecificationBuilder.<Recipe>from(params);
        var visible = readableSpec();
        if (visible != null) spec = spec.and(visible);
        return recipeRepository.findAll(spec, pageable).map(this::toResponse);
    }

    @Override
    public List<RecipeResponse> findAll() {
        return recipeRepository.findAllByStatus(com.bakery.framework.entity.EntityStatus.ACTIVE).stream()
                .filter(r -> recipeAccess.levelOf(r) != RecipeLevel.NONE).map(this::toResponse).toList();
    }

    /** null = không giới hạn (Admin). Món chưa có nhóm tính là nhóm "Chưa có nhóm". */
    private org.springframework.data.jpa.domain.Specification<Recipe> readableSpec() {
        if (recipeAccess.isUnrestricted()) return null;
        java.util.Set<UUID> groups = recipeAccess.readableGroupIds();
        boolean noGroup = recipeAccess.readableNoGroup();
        return (root, query, cb) -> {
            var p = root.<Recipe, Item>join("product", jakarta.persistence.criteria.JoinType.LEFT);
            var s = root.<Recipe, Item>join("semiProduct", jakarta.persistence.criteria.JoinType.LEFT);
            var pg = p.join("itemGroup", jakarta.persistence.criteria.JoinType.LEFT);
            var sg = s.join("itemGroup", jakarta.persistence.criteria.JoinType.LEFT);
            List<jakarta.persistence.criteria.Predicate> ors = new java.util.ArrayList<>();
            if (!groups.isEmpty()) {
                ors.add(pg.get("id").in(groups));
                ors.add(sg.get("id").in(groups));
            }
            if (noGroup) {
                ors.add(cb.and(cb.isNotNull(p.get("id")), cb.isNull(pg.get("id"))));
                ors.add(cb.and(cb.isNotNull(s.get("id")), cb.isNull(sg.get("id"))));
            }
            return ors.isEmpty() ? cb.disjunction() : cb.or(ors.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }

    // ── Business actions ─────────────────────────────────────────

    /**
     * Activate recipe: set is_active=true, tự deactivate recipe cũ cùng SP,
     * rồi tính lại {@code unit_cost} cho item liên quan dựa trên công thức mới.
     *
     * <p>Cost recalculation chạy trong cùng transaction nhờ Hibernate AUTO flush:
     * trước khi {@link RecipeCostService#calculate} query DB, Hibernate flush các
     * entity bẩn (recipe cũ=inactive, recipe mới=active) → query thấy đúng trạng thái.
     * Không cần REQUIRES_NEW vì không có lock conflict trên row item.
     *
     * <p>Chỉ recipe đã APPROVED mới được activate.
     */
    @Transactional
    public RecipeResponse activate(UUID recipeId) {
        Recipe recipe = recipeRepository.findById(recipeId)
                .orElseThrow(() -> new ResourceNotFoundException("Recipe", recipeId));

        if (recipe.getApprovalStatus() != ApprovalStatus.APPROVED) {
            throw new IllegalStateException("Chỉ công thức đã duyệt mới bật dùng được.");
        }
        if (recipe.isActive()) {
            return toResponse(recipe); // idempotent
        }

        // Deactivate recipe cũ — dùng entity-level save (không phải bulk @Modifying query)
        // để Envers capture được thay đổi vào recipe_HIS.
        if (recipe.getProduct() != null) {
            recipeRepository.findByProductIdAndActiveTrue(recipe.getProduct().getId())
                    .ifPresent(old -> { old.setActive(false); recipeRepository.save(old); });
        } else {
            recipeRepository.findBySemiProductIdAndActiveTrue(recipe.getSemiProduct().getId())
                    .ifPresent(old -> { old.setActive(false); recipeRepository.save(old); });
        }

        recipe.setActive(true);
        Recipe saved = recipeRepository.save(recipe);

        recalcUnitCost(recipe);

        return toResponse(saved);
    }

    /** Tính lại item.unit_cost theo công thức đang dùng; không đủ giá NL hoặc lỗi thì giữ nguyên, không chặn thao tác gọi. */
    private void recalcUnitCost(Recipe recipe) {
        UUID recipeId = recipe.getId();
        UUID itemId = recipe.getProduct() != null
                ? recipe.getProduct().getId()
                : recipe.getSemiProduct().getId();
        try {
            RecipeCostService.CostResult costResult = recipeCostService.calculate(itemId);
            if (costResult.complete()) {
                Item item = itemRepository.findById(itemId)
                        .orElseThrow(() -> new ResourceNotFoundException("Item", itemId));
                item.setUnitCost(costResult.totalCostPerUnit());
                itemRepository.save(item);
                log.info("Cập nhật unit_cost={} cho item '{}' theo công thức v{}",
                        costResult.totalCostPerUnit(), item.getCode(), recipe.getVersion());
            } else {
                log.warn("Không tính đủ cost cho item {} theo công thức {} " +
                        "(một số NL chưa có giá, unit_cost giữ nguyên).", itemId, recipeId);
            }
        } catch (Exception ex) {
            log.warn("Không thể tính lại unit_cost theo công thức {}: {}", recipeId, ex.getMessage());
        }
    }

    /**
     * Clone recipe: tạo bản sao với tất cả lines, parentRecipeId = gốc.
     * Bản clone bắt đầu APPROVED, is_active=false, version mới (29/BE-1).
     */
    @Transactional
    public RecipeResponse clone(UUID sourceId) {
        Recipe source = recipeRepository.findById(sourceId)
                .orElseThrow(() -> new ResourceNotFoundException("Recipe", sourceId));

        Recipe clone = new Recipe();
        clone.setProduct(source.getProduct());
        clone.setSemiProduct(source.getSemiProduct());
        clone.setNote(source.getNote());
        clone.setActive(false);
        clone.setParentRecipe(source);
        clone.setApprovalStatus(ApprovalStatus.APPROVED);   // 29/BE-1: không còn bước duyệt; bản sao chưa dùng (active=false) tới khi bật

        // version tự tăng trong beforeCreate
        int nextVersion;
        if (source.getProduct() != null) {
            nextVersion = recipeRepository.maxVersionByProduct(source.getProduct().getId()) + 1;
        } else {
            nextVersion = recipeRepository.maxVersionBySemiProduct(source.getSemiProduct().getId()) + 1;
        }
        clone.setVersion(nextVersion);
        clone.setCreatedBy(actorResolver.currentUserId());

        // Copy lines
        for (RecipeLine srcLine : source.getLines()) {
            RecipeLine newLine = new RecipeLine();
            newLine.setRecipe(clone);
            newLine.setItem(srcLine.getItem());
            newLine.setQuantity(srcLine.getQuantity());
            newLine.setUnit(srcLine.getUnit());
            newLine.setSortOrder(srcLine.getSortOrder());
            clone.getLines().add(newLine);
        }

        return toResponse(recipeRepository.save(clone));
    }

    /**
     * Tất cả recipe (đã approved / chưa approved) của 1 product.
     */
    public List<RecipeResponse> findByProduct(UUID productId) {
        return recipeRepository.findByProductId(productId).stream()
                .map(this::toResponse)
                .toList();
    }

    /**
     * Tất cả recipe của 1 semi-product.
     */
    public List<RecipeResponse> findBySemiProduct(UUID semiProductId) {
        return recipeRepository.findBySemiProductId(semiProductId).stream()
                .map(this::toResponse)
                .toList();
    }

    // ── Public mapping ────────────────────────────────────────────


    // ── Private helpers ──────────────────────────────────────────

    private void validateTarget(RecipeRequest req) {
        boolean hasProduct = req.productId() != null;
        boolean hasSemi = req.semiProductId() != null;
        if (hasProduct == hasSemi) {
            throw new IllegalArgumentException(
                    "Phải chọn đúng một trong hai: sản phẩm hoặc hàng gia công.");
        }
    }

    private void applyTarget(Recipe recipe, RecipeRequest req) {
        if (req.productId() != null) {
            Item item = itemRepository.findById(req.productId())
                    .orElseThrow(() -> new ResourceNotFoundException("Product", req.productId()));
            if (!(item instanceof Product p)) {
                throw new IllegalArgumentException("\"" + item.getName() + "\" không phải sản phẩm.");
            }
            recipe.setProduct(p);
        } else {
            Item item = itemRepository.findById(req.semiProductId())
                    .orElseThrow(() -> new ResourceNotFoundException("SemiProduct", req.semiProductId()));
            if (!(item instanceof SemiProduct sp)) {
                throw new IllegalArgumentException("\"" + item.getName() + "\" không phải hàng gia công.");
            }
            recipe.setSemiProduct(sp);
        }
    }

    private void applyLines(Recipe recipe, List<RecipeLineRequest> lineRequests) {
        for (int i = 0; i < lineRequests.size(); i++) {
            RecipeLineRequest lr = lineRequests.get(i);
            Item ingredient = itemRepository.findById(lr.itemId())
                    .orElseThrow(() -> new ResourceNotFoundException("Item", lr.itemId()));
            RecipeLine line = new RecipeLine();
            line.setRecipe(recipe);
            line.setItem(ingredient);
            line.setQuantity(lr.quantity());
            line.setUnit(lr.unit());
            line.setSortOrder(lr.sortOrder() != null ? lr.sortOrder() : i + 1);
            recipe.getLines().add(line);
        }
    }

    /**
     * Xác định item_type an toàn với Hibernate proxy (LAZY loading).
     * Dùng instanceof thay getClass() để tránh proxy class name.
     */
    private String itemType(Item item) {
        if (item instanceof Product) return "PRODUCT";
        if (item instanceof SemiProduct) return "SEMI_PRODUCT";
        return "INGREDIENT";
    }
    /**
     * Delegate tới repository để lấy danh sách UNIT_MISMATCH trong active recipe.
     * Kết quả là Object[] với 7 cột:
     *   [0] product_code, [1] product_name, [2] product_type,
     *   [3] ingredient_code, [4] ingredient_name, [5] ingredient_unit, [6] recipe_unit
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public java.util.List<Object[]> findUnitMismatchIssues() {
        return recipeRepository.findUnitMismatchIssues();
    }

    /**
     * Tự động fill yieldQuantity = tổng KG nguyên liệu cho tất cả active recipe
     * chưa có yieldQuantity (null hoặc <= 0).
     * POST /api/v1/recipes/yield/auto-fill
     * Trả về: { total, filled, alreadySet, noKgIngredients, details[] }
     */
    @org.springframework.transaction.annotation.Transactional
    public java.util.Map<String, Object> autoFillYieldQuantity() {
        java.util.List<com.bakery.api.recipe.entity.Recipe> recipes =
                recipeRepository.findByActiveTrue();

        int filled = 0, alreadySet = 0, noKg = 0;
        java.util.List<java.util.Map<String, Object>> details = new java.util.ArrayList<>();

        for (com.bakery.api.recipe.entity.Recipe recipe : recipes) {
            String itemCode = recipe.getProduct() != null
                    ? recipe.getProduct().getCode()
                    : (recipe.getSemiProduct() != null ? recipe.getSemiProduct().getCode() : "?");
            String itemName = recipe.getProduct() != null
                    ? recipe.getProduct().getName()
                    : (recipe.getSemiProduct() != null ? recipe.getSemiProduct().getName() : "?");

            if (recipe.getYieldQuantity() != null
                    && recipe.getYieldQuantity().compareTo(java.math.BigDecimal.ZERO) > 0) {
                alreadySet++;
                continue;
            }

            java.math.BigDecimal kgSum = recipe.getLines().stream()
                    .filter(l -> l.getUnit() != null && l.getQuantity() != null)
                    .map(l -> {
                        String unit = l.getUnit();
                        java.math.BigDecimal qty = l.getQuantity();
                        if (unit.equalsIgnoreCase("KG")) return qty;
                        // Tra unit_conversion để quy đổi về KG
                        return unitConversionRepository.findConversion(unit, "KG")
                                .map(uc -> qty.multiply(uc.getFactor()))
                                .orElse(java.math.BigDecimal.ZERO);
                    })
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);

            if (kgSum.compareTo(java.math.BigDecimal.ZERO) <= 0) {
                noKg++;
                java.util.Map<String, Object> d = new java.util.LinkedHashMap<>();
                d.put("itemCode", itemCode); d.put("itemName", itemName);
                d.put("status", "NO_KG_INGREDIENTS");
                details.add(d);
                continue;
            }

            recipe.setYieldQuantity(kgSum.setScale(4, java.math.RoundingMode.HALF_UP));
            recipeRepository.save(recipe);
            filled++;
            java.util.Map<String, Object> d = new java.util.LinkedHashMap<>();
            d.put("itemCode", itemCode); d.put("itemName", itemName);
            d.put("status", "FILLED");
            d.put("yieldQuantity", kgSum.setScale(4, java.math.RoundingMode.HALF_UP).toPlainString() + " KG");
            details.add(d);
        }

        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("total", recipes.size());
        result.put("filled", filled);
        result.put("alreadySet", alreadySet);
        result.put("noKgIngredients", noKg);
        result.put("details", details);
        return result;
    }

    /**
     * Trả về danh sách sản phẩm / bán thành phẩm (active recipe) có dùng đến item này.
     * GET /api/v1/recipes/usage/{itemId}
     * Mỗi phần tử: { productCode, productName, productType, recipeVersion, quantity, unit }
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public java.util.List<java.util.Map<String, Object>> findUsageByItem(UUID itemId) {
        java.util.List<com.bakery.api.recipe.entity.Recipe> recipes =
                recipeRepository.findActiveRecipesUsingItem(itemId);

        java.util.List<java.util.Map<String, Object>> result = new java.util.ArrayList<>();
        for (com.bakery.api.recipe.entity.Recipe recipe : recipes) {
            // Lấy thông tin sản phẩm đầu ra
            Item parent = recipe.getProduct() != null
                    ? recipe.getProduct()
                    : recipe.getSemiProduct();
            if (parent == null) continue;
            // 29/BE-2: chỉ liệt kê món user thấy ít nhất mức Thành phần; số lượng theo mức của từng món
            RecipeLevel level = recipeAccess.levelOf(parent);
            if (level == RecipeLevel.NONE) continue;

            String parentType = recipe.getProduct() != null ? "PRODUCT" : "SEMI_PRODUCT";

            // Tìm recipe line cụ thể chứa itemId để lấy qty & unit
            recipe.getLines().stream()
                    .filter(l -> itemId.equals(l.getItem() != null ? l.getItem().getId() : null))
                    .forEach(line -> {
                        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                        row.put("productId",      parent.getId());
                        row.put("productCode",    parent.getCode());
                        row.put("productName",    parent.getName());
                        row.put("productType",    parentType);
                        row.put("recipeVersion",  recipe.getVersion());
                        row.put("quantity",       level == RecipeLevel.FULL ? line.getQuantity() : null);
                        row.put("unit",           line.getUnit());
                        row.put("qtyHidden",      level != RecipeLevel.FULL);
                        result.add(row);
                    });
        }
        return result;
    }

}
