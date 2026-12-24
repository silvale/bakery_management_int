package com.bakery.api.production.service;

import java.math.BigDecimal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.inventory.service.ProductionStock;
import com.bakery.api.inventory.service.ProductionZone;
import com.bakery.api.master.service.WarehouseRoles;
import com.bakery.api.inventory.entity.StockMovement;
import com.bakery.api.inventory.repository.StockLotRepository;
import com.bakery.api.inventory.repository.StockMovementRepository;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.master.repository.WarehouseRepository;
import com.bakery.api.cake.dto.DeliveryRecordAccessoryResponse;
import com.bakery.api.cake.dto.DeliveryRecordDesignResponse;
import com.bakery.api.cake.dto.DesignQtyRequest;
import com.bakery.api.production.dto.DeliveryRecordResponse;
import com.bakery.api.production.dto.CompleteLineRequest;
import com.bakery.api.production.entity.ItemGroup;
import com.bakery.api.production.entity.ProductionGroup;
import com.bakery.api.production.entity.ProductionPlan;
import com.bakery.api.production.entity.ProductionPlanLine;
import com.bakery.api.production.dto.ProductionRequestLineRequest;
import com.bakery.api.production.dto.ProductionRequestLineResponse;
import com.bakery.api.production.dto.ProductionRequestRequest;
import com.bakery.api.production.dto.ProductionRequestResponse;
import com.bakery.api.production.entity.DeliveryRecord;
import com.bakery.api.production.entity.ProductionAdjustment;
import com.bakery.api.production.entity.ProductionRequest;
import com.bakery.api.production.entity.ProductionRequestLine;
import com.bakery.api.master.entity.ProductMapping;
import com.bakery.api.master.repository.ProductMappingRepository;
import com.bakery.api.master.util.ExCodeDecoder;
import com.bakery.api.master.repository.UnitConversionRepository;
import com.bakery.api.production.repository.DeliveryRecordRepository;
import com.bakery.api.production.repository.ProductionAdjustmentRepository;
import com.bakery.api.production.repository.ProductionRequestRepository;
import com.bakery.api.recipe.entity.Recipe;
import com.bakery.api.recipe.entity.RecipeLine;
import com.bakery.api.recipe.repository.RecipeLineRepository;
import com.bakery.api.recipe.repository.RecipeRepository;
import com.bakery.framework.entity.CommandAction;
import com.bakery.framework.entity.AdjustmentSource;
import com.bakery.framework.entity.AdjustmentType;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.entity.DayType;
import com.bakery.framework.entity.DeliveryStatus;
import com.bakery.framework.entity.MovementType;
import com.bakery.framework.entity.ProductionLineStatus;
import com.bakery.framework.entity.ProductionType;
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
 * Service quản lý phiếu sản xuất bánh.
 *
 * <p>On APPROVE: FIFO deduct nguyên liệu từ kho KITCHEN theo recipe × plannedQty.
 * <p>completeLine: bếp bấm Completed → tạo DeliveryRecord(READY) + StockLot bánh thành phẩm.
 * <p>confirmDelivery: shop xác nhận nhận → cập nhật qtyReceived + discrepancy.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductionRequestService
        extends AbstractBakeryAdminService<ProductionRequest, ProductionRequestRequest, ProductionRequestResponse> {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String REF_TYPE = "PRODUCTION_REQUEST";

    private final ProductionRequestRepository repository;
    private final ItemLookupRepository itemRepository;
    private final WarehouseRepository warehouseRepository;
    private final WarehouseRoles warehouseRoles;
    private final WipStock wipStock;
    private final ProductionNeeds productionNeeds;
    private final ProductionPickService pickService;
    private final ProductionMaterialView materialView;
    private final com.bakery.api.auth.service.AccessScope scope;
    private final RecipeRepository recipeRepository;
    private final RecipeLineRepository recipeLineRepository;
    private final StockLotRepository stockLotRepository;
    private final StockMovementRepository stockMovementRepository;
    private final DeliveryRecordRepository deliveryRecordRepository;
    private final ProductionAdjustmentRepository adjustmentRepository;
    private final CommandRequestRepository commandRequestRepository;
    private final UnitConversionRepository unitConversionRepository;
    private final ProductMappingRepository productMappingRepository;
    private final com.bakery.api.cake.service.DeliveryDesignService designService;
    private final BakeryActorResolver actorResolver;

    // ── Framework wiring ─────────────────────────────────────────

    @Override protected BaseRepository<ProductionRequest> getRepository() { return repository; }
    @Override public Class<ProductionRequest> getEntityClass() { return ProductionRequest.class; }
    @Override protected BakeryActorResolver getActorResolver() { return actorResolver; }
    @Override protected CommandRequestRepository getCommandRequestRepository() { return commandRequestRepository; }
    @Override protected String getEntityName() { return "ProductionRequest"; }
    @Override protected String entityLabel(com.bakery.api.production.entity.ProductionRequest e) { return e.getCode(); }

    /**
     * PR sinh từ plan được lưu với DRAFT (default BaseEntity).
     * Override để chấp nhận cả DRAFT và PENDING_APPROVAL → APPROVED,
     * sau đó gọi afterApprove() để trừ NL từ kho KITCHEN theo recipe.
     *
     * <p>Lưu ý flow chuẩn:
     * 1. Approve TRANSFER MAIN→KITCHEN trước (MAIN giảm, KITCHEN tăng NL)
     * 2. Approve phiếu SX (bước này) → KITCHEN giảm NL, bếp bắt đầu làm
     */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public ProductionRequestResponse approve(java.util.UUID id) {
        ProductionRequest e = repository.findById(id)
                .orElseThrow(() -> new com.bakery.framework.exception.ResourceNotFoundException("ProductionRequest", id));
        if (e.getApprovalStatus() != ApprovalStatus.DRAFT
                && e.getApprovalStatus() != ApprovalStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Phiếu SX không ở trạng thái có thể duyệt (hiện tại: " + e.getApprovalStatus().label() + ")");
        }
        e.setApprovalStatus(ApprovalStatus.APPROVED);
        e.setApprovedAt(java.time.Instant.now());
        e.setApprovedBy(actorResolver.currentUserId());
        ProductionRequest saved = repository.save(e);
        // Trừ NL kho KITCHEN theo recipe × qty — PHẢI gọi sau khi save để có ID
        afterApprove(saved);
        return toResponse(saved);
    }

    /**
     * Approve toàn bộ phiếu SX trong ngày một lần.
     * Approve tất cả phiếu DRAFT/PENDING_APPROVAL — bếp sẽ bắt đầu sản xuất sau khi được approve.
     * Bỏ qua các phiếu đã APPROVED/REJECTED.
     */
    @org.springframework.transaction.annotation.Transactional
    public List<ProductionRequestResponse> approveAll(java.time.LocalDate date) {
        java.time.Instant now = java.time.Instant.now();
        String actor = actorResolver.currentUserId();
        return repository.findByProductionDate(date).stream()
                .filter(e -> e.getApprovalStatus() == ApprovalStatus.DRAFT
                        || e.getApprovalStatus() == ApprovalStatus.PENDING_APPROVAL)
                .map(e -> {
                    e.setApprovalStatus(ApprovalStatus.APPROVED);
                    e.setApprovedAt(now);
                    e.setApprovedBy(actor);
                    ProductionRequest saved = repository.save(e);
                    afterApprove(saved);
                    return toResponse(saved);
                })
                .toList();
    }

    /** 28: phiếu gia công của bộ phận xem ở màn Bộ phận, không lẫn vào danh sách phiếu SX của bếp. */
    @Override
    public org.springframework.data.domain.Page<ProductionRequestResponse> findAll(
            org.springframework.util.MultiValueMap<String, String> params, org.springframework.data.domain.Pageable pageable) {
        org.springframework.data.jpa.domain.Specification<ProductionRequest> spec =
                com.bakery.framework.util.SpecificationBuilder.<ProductionRequest>from(params)
                        .and((r, q, cb) -> cb.isNull(r.get("processingWarehouse")));
        return repository.findAll(spec, pageable).map(this::toResponse);
    }

    /** 28: quyền hoàn thành dòng: PROD_REQUESTS:COMPLETE, hoặc PROCESSING:COMPLETE khi là phiếu gia công của bộ phận. */
    @Transactional(readOnly = true)
    public boolean processingCompleteAllowed(UUID requestId) {
        return repository.findById(requestId).map(pr -> pr.getProcessingWarehouse() != null && scope.can("PROCESSING", "COMPLETE")).orElse(false);
    }

    // ── Mapping ──────────────────────────────────────────────────

    @Override
    protected ProductionRequest toEntity(ProductionRequestRequest req) {
        ProductionRequest e = new ProductionRequest();
        e.setProductionType(req.productionType() != null ? req.productionType() : ProductionType.DAILY);
        e.setProductionDate(req.productionDate() != null ? req.productionDate() : LocalDate.now());
        e.setNote(req.note());
        if (req.lines() != null) {
            for (int i = 0; i < req.lines().size(); i++) {
                e.getLines().add(buildLine(e, req.lines().get(i), i + 1));
            }
        }
        return e;
    }

    @Override
    protected void applyUpdate(ProductionRequest e, ProductionRequestRequest req) {
        e.setProductionDate(req.productionDate() != null ? req.productionDate() : e.getProductionDate());
        e.setNote(req.note());
        e.getLines().clear();
        if (req.lines() != null) {
            for (int i = 0; i < req.lines().size(); i++) {
                e.getLines().add(buildLine(e, req.lines().get(i), i + 1));
            }
        }
    }

    private ProductionRequestLine buildLine(ProductionRequest e, ProductionRequestLineRequest lr, int order) {
        ProductionRequestLine line = new ProductionRequestLine();
        line.setProductionRequest(e);
        line.setProduct(itemRepository.findById(lr.productId())
                .orElseThrow(() -> new ResourceNotFoundException("Item", lr.productId())));
        if (lr.recipeId() != null) {
            line.setRecipe(recipeRepository.findById(lr.recipeId())
                    .orElseThrow(() -> new ResourceNotFoundException("Recipe", lr.recipeId())));
        }
        line.setPlannedQty(lr.plannedQty());
        line.setSortOrder(lr.sortOrder() != null ? lr.sortOrder() : order);
        line.setNote(lr.note());
        return line;
    }

    @Override
    protected ProductionRequestResponse toResponse(ProductionRequest e) {
        ProductionRequestResponse r = new ProductionRequestResponse();
        r.applyFrom(e);
        r.setCode(e.getCode());
        r.setProductionType(e.getProductionType());
        r.setProductionDate(e.getProductionDate());
        r.setNote(e.getNote());
        r.setProcessingWarehouse(com.bakery.api.production.dto.ProductionPoolDto.Ref.of(e.getProcessingWarehouse()));
        List<UUID> recordIds = e.getLines().stream().map(ProductionRequestLine::getDeliveryRecord)
                .filter(java.util.Objects::nonNull).map(DeliveryRecord::getId).toList();
        Map<UUID, List<DeliveryRecordDesignResponse>> designs = designService.responsesFor(recordIds);
        Map<UUID, List<DeliveryRecordAccessoryResponse>> accessories = designService.accessoriesFor(recordIds);
        r.setLines(e.getLines().stream().map(l -> toLineResponse(l, designs, accessories)).toList());
        return r;
    }

    private ProductionRequestLineResponse toLineResponse(ProductionRequestLine line,
            Map<UUID, List<DeliveryRecordDesignResponse>> designs,
            Map<UUID, List<DeliveryRecordAccessoryResponse>> accessories) {
        ProductionRequestLineResponse lr = new ProductionRequestLineResponse();
        lr.applyFrom(line);
        if (line.getProduct() != null) {
            lr.setProduct(new ReferenceValue(line.getProduct().getCode(), line.getProduct().getName()));
        }
        if (line.getRecipe() != null) {
            lr.setRecipe(new ReferenceValue(line.getRecipe().getId().toString(),
                    "v" + line.getRecipe().getVersion()));
        }
        lr.setPlannedQty(line.getPlannedQty());
        lr.setLineStatus(line.getLineStatus() != null ? line.getLineStatus().name() : null);
        lr.setSortOrder(line.getSortOrder());
        lr.setNote(line.getNote());
        if (line.getDeliveryRecord() != null) {
            lr.setDeliveryRecord(toDeliveryResponse(line.getDeliveryRecord(), designs, accessories));
        }
        return lr;
    }

    /** Lấy danh sách giao nhận theo ngày sản xuất. */
    @Transactional(readOnly = true)
    public List<DeliveryRecordResponse> findDeliveryRecordsByDate(java.time.LocalDate date) {
        List<DeliveryRecord> records = deliveryRecordRepository
                .findByProductionRequestLine_ProductionRequest_ProductionDate(date);
        List<UUID> ids = records.stream().map(DeliveryRecord::getId).toList();
        Map<UUID, List<DeliveryRecordDesignResponse>> designs = designService.responsesFor(ids);
        Map<UUID, List<DeliveryRecordAccessoryResponse>> accessories = designService.accessoriesFor(ids);
        return records.stream().map(dr -> toDeliveryResponse(dr, designs, accessories)).toList();
    }

    private DeliveryRecordResponse toDeliveryResponse(DeliveryRecord dr,
            Map<UUID, List<DeliveryRecordDesignResponse>> designs,
            Map<UUID, List<DeliveryRecordAccessoryResponse>> accessories) {
        DeliveryRecordResponse r = new DeliveryRecordResponse();
        r.setDesigns(designs.getOrDefault(dr.getId(), List.of()));
        r.setAccessories(accessories.getOrDefault(dr.getId(), List.of()));
        r.setDesignMismatch(dr.isDesignMismatch());
        r.setId(dr.getId());
        r.setQtyProduced(dr.getQtyProduced());
        r.setQtyReceived(dr.getQtyReceived());
        r.setDiscrepancy(dr.getDiscrepancy());
        r.setDeliveryStatus(dr.getDeliveryStatus() != null ? dr.getDeliveryStatus().name() : null);
        r.setConfirmedAt(dr.getConfirmedAt());
        r.setConfirmedBy(dr.getConfirmedBy());
        r.setNote(dr.getNote());
        r.setAssignedExCode(dr.getExCode());
        // Enrich thông tin sản phẩm từ ProductionRequestLine
        if (dr.getProductionRequestLine() != null) {
            var line = dr.getProductionRequestLine();
            r.setPlannedQty(line.getPlannedQty());
            if (line.getProduct() != null) {
                r.setProductName(line.getProduct().getName());
                r.setProductCode(line.getProduct().getCode());
            }
        }
        return r;
    }

    // ── Lifecycle hooks ──────────────────────────────────────────

    @Override
    protected void beforeCreate(ProductionRequest e) {
        LocalDate date = e.getProductionDate() != null ? e.getProductionDate() : LocalDate.now();
        String dateStr = date.format(DATE_FMT);

        // Lấy group code từ itemGroup của line đầu tiên (nếu có)
        String groupCode = e.getLines().stream()
                .map(l -> l.getProduct())
                .filter(java.util.Objects::nonNull)
                .map(item -> item.getItemGroup())
                .filter(java.util.Objects::nonNull)
                .map(ig -> ig.getCode())
                .findFirst()
                .orElse(null);

        // Format: PR-{DATE}-{GROUP}-{INDEX} hoặc PR-{DATE}-{INDEX} nếu không có group
        String codePrefix = groupCode != null
                ? "PR-" + dateStr + "-" + groupCode + "-"
                : "PR-" + dateStr + "-";
        long count = repository.countByCodeStartingWith(codePrefix);
        e.setCode(codePrefix + (count + 1));
    }

    /**
     * Tạo phiếu SX DAILY từ ProductionPlan đã APPROVED.
     * Gom lines theo ItemGroup → mỗi nhóm 1 phiếu.
     *
     * <p>FREE_GROUP: chỉ tạo nếu group có target WD/WE; plannedQty = 0 (bếp tự fill).
     * <p>SIMPLE/BATCH_FORMULA: plannedQty = effectiveQty.
     * <p>Items không có itemGroup → skip.
     */
    @Transactional
    public List<ProductionRequest> generateFromPlan(ProductionPlan plan) {
        List<ProductionPlanLine> lines = plan.getLines();
        if (lines.isEmpty()) return List.of();

        boolean isWeekend = DayType.WEEKEND == plan.getDayType();

        // Group lines by itemGroup.id — preserve insertion order
        Map<UUID, List<ProductionPlanLine>> byGroupId = new LinkedHashMap<>();
        Map<UUID, ItemGroup> groupMap = new LinkedHashMap<>();

        for (ProductionPlanLine l : lines) {
            if (l.getItem() == null) continue;
            ItemGroup ig = l.getItem().getItemGroup();
            if (ig == null) continue;

            // FREE_GROUP: skip nếu group không có target cho dayType này
            if ("FREE_GROUP".equals(l.getPlanType())) {
                ProductionGroup pg = l.getGroup();
                if (pg != null) {
                    // WE null → fallback về WD
                    Integer target = isWeekend
                            ? (pg.getTargetWeekend() != null ? pg.getTargetWeekend() : pg.getTargetWeekday())
                            : pg.getTargetWeekday();
                    if (target == null) continue; // không setup → không sản xuất
                }
            }

            byGroupId.computeIfAbsent(ig.getId(), k -> new ArrayList<>()).add(l);
            groupMap.put(ig.getId(), ig);
        }

        // Idempotency: nếu đã có DAILY PR cho ngày này → không tạo thêm
        List<ProductionRequest> existing = repository.findByProductionDate(plan.getPlanDate());
        Set<String> existingNotes = existing.stream()
                .map(ProductionRequest::getNote)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        List<ProductionRequest> created = new ArrayList<>();
        for (UUID igId : byGroupId.keySet()) {
            ItemGroup ig = groupMap.get(igId);
            List<ProductionPlanLine> groupLines = byGroupId.get(igId);

            String note = "Kế hoạch SX " + plan.getPlanDate() + " — " + ig.getName();
            if (existingNotes.contains(note)) {
                log.info("generateFromPlan: skip '{}' — PR đã tồn tại", note);
                continue;
            }

            ProductionRequest req = new ProductionRequest();
            req.setProductionType(ProductionType.DAILY);
            req.setProductionDate(plan.getPlanDate());
            req.setNote(note);

            int sortOrder = 1;
            for (ProductionPlanLine pl : groupLines) {
                // FREE_GROUP: plannedQty = 0 (open-qty, bếp fill khi complete)
                // SIMPLE/BATCH_FORMULA: plannedQty = effectiveQty
                BigDecimal plannedQty = "FREE_GROUP".equals(pl.getPlanType())
                        ? BigDecimal.ZERO
                        : BigDecimal.valueOf(pl.getEffectiveQty());

                ProductionRequestLine rl = new ProductionRequestLine();
                rl.setProductionRequest(req);
                rl.setProduct(pl.getItem());
                rl.setPlannedQty(plannedQty);
                rl.setSortOrder(sortOrder++);
                req.getLines().add(rl);
            }

            beforeCreate(req);
            created.add(repository.save(req));
        }

        return created;
    }

    /**
     * Approve phiếu SX: chỉ đổi trạng thái — KHÔNG trừ NL ở đây.
     *
     * <p>NL sẽ bị trừ tại {@link #completeLine} khi bếp hoàn thành sản xuất
     * và {@code qtyProduced} đã rõ. Lúc đó TRANSFER MAIN→KITCHEN đã được duyệt
     * nên KITCHEN có đủ hàng để trừ.
     */
    @Override
    protected void afterApprove(ProductionRequest e) {
        // 24/§5.1: duyệt ORDER / SEMI tạo phiếu lấy gắn phiếu (DAILY tạo ở duyệt kế hoạch)
        pickService.generateForRequest(e);
    }

    /** 24/§5.7: hủy / từ chối / xóa phiếu SX không bị chặn vì NL nữa; lô giữ thành lô chung, phiếu lấy chưa xác nhận bị xóa. */
    @Override
    protected void beforeDelete(ProductionRequest e) { endRequest(e); }

    @Override
    protected void afterReject(ProductionRequest e) { endRequest(e); }

    private void endRequest(ProductionRequest e) {
        wipStock.release(e);
        pickService.deletePendingFor(e.getId());
    }

    /** Chi tiết phiếu kèm chi phí NL (chỉ admin, §6). Danh sách không tính để khỏi truy vấn mỗi dòng. */
    @Override
    public java.util.Optional<ProductionRequestResponse> findById(UUID id) {
        return super.findById(id).map(r -> {
            if (scope.canSeeCost()) r.setMaterialCost(materialView.cost(id));
            return r;
        });
    }

    // ── Business actions ─────────────────────────────────────────

    /**
     * Bếp bấm "Completed" trên 1 line → tạo DeliveryRecord(READY) + StockLot bánh thành phẩm.
     *
     * <p>Nếu qtyProduced ≠ plannedQty, bắt buộc phải cung cấp adjustmentType + reason.
     * Hệ thống tự tạo ProductionAdjustment(PENDING_APPROVAL) để bếp trưởng duyệt.
     *
     * @param adjustmentType INGREDIENT_VARIANCE | PRODUCTION_WASTAGE (null nếu qty bằng plannedQty)
     */
    @Transactional
    public ProductionRequestResponse completeLine(UUID requestId, UUID lineId,
            BigDecimal qtyProduced, AdjustmentType adjustmentType, String reason, String note) {
        return completeLine(requestId, lineId, qtyProduced, adjustmentType, reason, note, null);
    }

    /**
     * @param designs số bánh theo mẫu (kèm phụ kiện thực dùng) — áp dụng cho phiếu DAILY và ORDER có thành phẩm có mẫu
     *                đang dùng (02/BE-2, BE-12); phiếu SEMI và thành phẩm không mẫu bỏ qua tham số này.
     */
    @Transactional
    public ProductionRequestResponse completeLine(UUID requestId, UUID lineId,
            BigDecimal qtyProduced, AdjustmentType adjustmentType, String reason, String note,
            List<DesignQtyRequest> designs) {
        Completion done = doCompleteLine(requestId, lineId, qtyProduced, adjustmentType, reason, note, designs);
        ProductionRequestResponse resp = toResponse(done.saved());
        resp.setStockWarnings(done.warnings());
        return resp;
    }

    /** Kết quả hoàn thành một line: phiếu đã lưu + cảnh báo thiếu phụ kiện (02/BE-13). */
    private record Completion(ProductionRequest saved, List<String> warnings) {}

    /** 26: câu lỗi hoàn thành lệch số mà chưa chọn lý do lệch (số gọn, không .0000). */
    static String varianceMessage(BigDecimal produced, BigDecimal planned) {
        return "Số làm ra (" + WipDocs.plain(produced) + ") khác kế hoạch (" + WipDocs.plain(planned) + "). Chọn lý do lệch.";
    }

    private Completion doCompleteLine(UUID requestId, UUID lineId,
            BigDecimal qtyProduced, AdjustmentType adjustmentType, String reason, String note,
            List<DesignQtyRequest> designs) {
        List<String> stockWarnings = new java.util.ArrayList<>();
        ProductionRequest e = repository.findById(requestId)
                .orElseThrow(() -> new ResourceNotFoundException("ProductionRequest", requestId));

        ProductionRequestLine line = e.getLines().stream()
                .filter(l -> l.getId().equals(lineId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("ProductionRequestLine", lineId));

        if (line.getLineStatus() == ProductionLineStatus.COMPLETED) {
            throw new IllegalStateException("Dòng này đã hoàn thành rồi.");
        }

        // Mẫu bánh: kiểm trước khi động đến tồn kho (lỗi → 400, không đổi gì)
        Map<UUID, BigDecimal> producedDesigns = designService.validateProduced(
                line.getProduct().getId(), e.getProductionType(), qtyProduced, designs);
        // Phụ kiện bếp dùng: kiểm hợp lệ cũng TRƯỚC khi động đến tồn kho (02/BE-13)
        var accessoryPlan = designService.planAccessories(producedDesigns, designs);

        // plannedQty = 0 nghĩa là open-qty (FREE_GROUP) — bếp fill tự do, không check deviation
        BigDecimal plannedQty = line.getPlannedQty();
        boolean isOpenQty = plannedQty.compareTo(BigDecimal.ZERO) == 0;
        boolean hasDeviation = !isOpenQty && qtyProduced.compareTo(plannedQty) != 0;
        if (hasDeviation && adjustmentType == null) {
            throw new IllegalArgumentException(
                    varianceMessage(qtyProduced, plannedQty));
        }

        Warehouse deliveryHold = warehouseRoles.deliveryHold();   // 22: kho bánh chờ giao

        // 24/§5.5: cả ba loại chỉ trừ ở kho bảng tạm theo công thức × số làm thật (lô giữ cho phiếu trước, rồi lô chung).
        // Kiểm đủ mọi NL trước khi động tồn; thiếu → 422.
        Recipe recipe = productionNeeds.recipeOf(line, e.getProductionType());
        BigDecimal materialCost = BigDecimal.ZERO;   // 28/BE-12: giá trị NL đã tiêu hao → giá vốn lô làm ra
        if (recipe != null) {
            materialCost = wipStock.consume(e, productionNeeds.forLine(line, e.getProductionType(), qtyProduced));
        } else {
            log.warn("completeLine: không tìm thấy recipe cho {} — bỏ qua trừ NL",
                    line.getProduct() != null ? line.getProduct().getCode() : "unknown");
        }

        // Lô đầu ra: BTP có kho mặc định được lưu BTP vào kho đó; còn lại vào kho bánh chờ giao
        // 28: phiếu gia công đưa hàng đầu ra vào kho đầu ra của bộ phận (Kho Trung chuyển), không theo kho mặc định
        Warehouse outputWarehouse = e.getProcessingWarehouse() != null && e.getProcessingWarehouse().getProcessingOutput() != null
                ? e.getProcessingWarehouse().getProcessingOutput()
                : ProductionZone.outputWarehouse(
                e.getProductionType() == ProductionType.SEMI, line.getProduct().getDefaultWarehouse(), deliveryHold);

        StockLot productLot = new StockLot();
        productLot.setItem(line.getProduct());
        productLot.setWarehouse(outputWarehouse);
        productLot.setQtyInitial(qtyProduced);
        productLot.setQtyRemaining(qtyProduced);
        productLot.setUnitCost(WipStock.unitCostOf(materialCost, qtyProduced));
        productLot.setReceivedDate(e.getProductionDate());
        StockLot savedLot = stockLotRepository.save(productLot);

        StockMovement inMv = new StockMovement();
        inMv.setLot(savedLot);
        inMv.setMovementType(MovementType.IN);
        inMv.setQty(qtyProduced);
        inMv.setRefId(e.getId());
        inMv.setRefType(REF_TYPE);
        inMv.setNote("Bánh thành phẩm từ phiếu " + e.getCode());
        stockMovementRepository.save(inMv);

        // BTP (SEMI_PRODUCT) ở lại kho bếp — không tạo DeliveryRecord, không giao shop
        boolean isSemiProduct = e.getProductionType() == ProductionType.SEMI;

        if (!isSemiProduct) {
            // Tạo DeliveryRecord — chỉ cho PRODUCT thành phẩm giao shop
            DeliveryRecord dr = new DeliveryRecord();
            dr.setProductionRequestLine(line);
            dr.setQtyProduced(qtyProduced);
            dr.setDeliveryStatus(DeliveryStatus.READY);
            dr.setNote(note);
            DeliveryRecord savedDr = deliveryRecordRepository.save(dr);
            designService.saveProduced(savedDr, producedDesigns);
            // 02/BE-13 (D16): phụ kiện theo mẫu trừ NGAY lúc bếp Hoàn thành, theo danh sách bếp đã sửa
            stockWarnings.addAll(designService.applyAccessories(savedDr,
                    producedDesigns != null && !producedDesigns.isEmpty(), accessoryPlan, e.getProductionDate()));

            // Nếu lệch → tạo ProductionAdjustment chờ bếp trưởng duyệt
            if (hasDeviation) {
                ProductionAdjustment adj = new ProductionAdjustment();
                adj.setDeliveryRecord(savedDr);
                adj.setAdjustmentType(adjustmentType);
                adj.setSource(AdjustmentSource.KITCHEN_COMPLETE);
                adj.setOriginalQty(plannedQty);
                adj.setAdjustedQty(qtyProduced);
                adj.setDelta(qtyProduced.subtract(plannedQty));
                adj.setReason(reason);
                adj.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
                adj.setCreatedBy(actorResolver.currentUserId());
                adjustmentRepository.save(adj);
            }
        } else {
            log.info("completeLine SEMI: {} × {} → kho bếp (không tạo DeliveryRecord)",
                    line.getProduct().getCode(), qtyProduced);
        }

        line.setLineStatus(ProductionLineStatus.COMPLETED);
        line.setQtyProduced(qtyProduced);
        ProductionRequest saved = repository.save(e);
        // 24/§4.2: hoàn thành hết mọi dòng thì nhả lô giữ cho phiếu (phần còn lại là NL dư chung, đối soát lúc đóng phiên)
        if (saved.getLines().stream().allMatch(l -> l.getLineStatus() == ProductionLineStatus.COMPLETED)) {
            wipStock.release(saved);
        }
        log(CommandAction.COMPLETE, requestId, saved.getCode(),
                line.getProduct() != null ? line.getProduct().getCode() + " × " + qtyProduced : null);
        return new Completion(saved, stockWarnings);
    }

    /**
     * Batch complete nhiều line cùng lúc — wrapper gọi lại completeLine() cho từng item.
     * Toàn bộ xử lý trong 1 transaction: nếu 1 line lỗi thì rollback tất cả.
     *
     * @param requestId ID phiếu sản xuất
     * @param items     danh sách line cần complete
     * @return ProductionRequestResponse sau khi xử lý xong tất cả line
     */
    @Transactional
    public ProductionRequestResponse completeLines(UUID requestId, List<CompleteLineRequest> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Danh sách line không được để trống.");
        }
        Completion last = null;
        List<String> warnings = new java.util.ArrayList<>();
        for (CompleteLineRequest item : items) {
            last = doCompleteLine(
                    requestId,
                    item.lineId(),
                    item.qtyProduced(),
                    item.adjustmentType(),
                    item.reason(),
                    item.note(),
                    item.designs());
            warnings.addAll(last.warnings());
        }
        ProductionRequestResponse response = toResponse(last.saved());
        response.setStockWarnings(warnings);   // gom cảnh báo của cả phiếu
        return response;
    }

    /**
     * Shop bấm "Xác nhận nhận" → cập nhật qtyReceived + discrepancy
     * + chuyển tồn kho từ KITCHEN → SHOP.
     *
     * <p>Inventory flow:
     * <ol>
     *   <li>OUT khỏi StockLot của sản phẩm tại KITCHEN (qtyReceived)</li>
     *   <li>IN vào StockLot mới tại SHOP (qtyReceived)</li>
     *   <li>Nếu discrepancy > 0 (bếp làm nhiều hơn shop nhận): phần dư vẫn nằm ở KITCHEN</li>
     * </ol>
     */
    @Transactional
    public DeliveryRecordResponse confirmDelivery(UUID deliveryRecordId, BigDecimal qtyReceived, String note,
            List<DesignQtyRequest> designs) {
        DeliveryRecord dr = deliveryRecordRepository.findById(deliveryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("DeliveryRecord", deliveryRecordId));

        if (dr.getDeliveryStatus() == DeliveryStatus.CONFIRMED) {
            throw new IllegalStateException("DeliveryRecord đã được confirm rồi.");
        }

        // Mẫu bánh: kiểm + ghi số nhận theo mẫu + trừ phụ kiện (không ném lỗi khi thiếu tồn)
        var drLine = dr.getProductionRequestLine();
        com.bakery.api.cake.service.DeliveryDesignService.ConfirmResult designResult = designService.confirm(
                dr, drLine.getProduct().getId(), drLine.getProduct().getCode(),
                drLine.getProductionRequest().getProductionDate(), qtyReceived, designs);

        BigDecimal discrepancy = dr.getQtyProduced().subtract(qtyReceived);
        dr.setQtyReceived(qtyReceived);
        dr.setDiscrepancy(discrepancy);
        dr.setDeliveryStatus(DeliveryStatus.CONFIRMED);
        dr.setConfirmedAt(Instant.now());
        dr.setConfirmedBy(actorResolver.currentUserId());
        dr.setNote(note);
        deliveryRecordRepository.save(dr);

        // ── Tra EX_CODE từ product_mapping ────────────────────────────────
        {
            var line = dr.getProductionRequestLine();
            var item = line != null ? line.getProduct() : null;
            var productionDate = line != null ? line.getProductionRequest().getProductionDate() : null;
            if (item != null && productionDate != null) {
                String groupCode = item.getItemGroup() != null ? item.getItemGroup().getCode() : null;
                if (groupCode != null) {
                    String matchedExCode = productMappingRepository.findByItemId(item.getId()).stream()
                            .map(ProductMapping::getExCode)
                            .filter(ec -> ExCodeDecoder.matchesProductionDate(ec, groupCode, productionDate))
                            .findFirst()
                            .orElse(null);
                    if (matchedExCode != null) {
                        dr.setExCode(matchedExCode);
                        deliveryRecordRepository.save(dr);
                        log.info("confirmDelivery: gán EX_CODE {} cho delivery {}", matchedExCode, deliveryRecordId);
                    } else {
                        log.warn("confirmDelivery: không tìm thấy EX_CODE cho item={} ngày={}", item.getCode(), productionDate);
                    }
                }
            }
        }

        // ── Chuyển kho KITCHEN → SHOP ─────────────────────────────────────
        if (qtyReceived.compareTo(BigDecimal.ZERO) > 0) {
            var line = dr.getProductionRequestLine();
            var item = line.getProduct();
            var productionDate = line.getProductionRequest().getProductionDate();

            // Lấy lot tại KITCHEN (lot được tạo khi completeLine)
            Warehouse kitchen = warehouseRoles.deliveryHold();   // 22: bánh chờ giao → bán hàng
            Warehouse shop = warehouseRoles.salesPoint();

            // FEFO: lấy lot KITCHEN của item này, trừ dần theo qtyReceived
            List<StockLot> kitchenLots = stockLotRepository
                    .findByItemIdAndQtyRemainingGreaterThanOrderByReceivedDateAscCreatedAtAsc(
                            item.getId(), BigDecimal.ZERO)
                    .stream()
                    .filter(l -> kitchen.getId().equals(l.getWarehouse().getId()))
                    .toList();

            BigDecimal toTransfer = qtyReceived;
            for (StockLot kLot : kitchenLots) {
                if (toTransfer.compareTo(BigDecimal.ZERO) <= 0) break;

                BigDecimal take = kLot.getQtyRemaining().min(toTransfer);

                // OUT từ KITCHEN lot
                kLot.setQtyRemaining(kLot.getQtyRemaining().subtract(take));
                stockLotRepository.save(kLot);

                StockMovement outMv = new StockMovement();
                outMv.setLot(kLot);
                outMv.setMovementType(MovementType.OUT);
                outMv.setQty(take);
                outMv.setRefId(deliveryRecordId);
                outMv.setRefType("DELIVERY_CONFIRM");
                outMv.setNote("Giao shop xác nhận — DR " + deliveryRecordId);
                stockMovementRepository.save(outMv);

                // IN vào SHOP lot mới
                StockLot shopLot = new StockLot();
                shopLot.setItem(item);
                shopLot.setWarehouse(shop);
                shopLot.setQtyInitial(take);
                shopLot.setQtyRemaining(take);
                shopLot.setUnitCost(kLot.getUnitCost());
                shopLot.setReceivedDate(productionDate);
                if (kLot.getExpiryDate() != null) shopLot.setExpiryDate(kLot.getExpiryDate());
                shopLot.setExCode(dr.getExCode()); // gán EX_CODE đã tra ở trên
                StockLot savedShopLot = stockLotRepository.save(shopLot);

                StockMovement inMv = new StockMovement();
                inMv.setLot(savedShopLot);
                inMv.setMovementType(MovementType.IN);
                inMv.setQty(take);
                inMv.setRefId(deliveryRecordId);
                inMv.setRefType("DELIVERY_CONFIRM");
                inMv.setNote("Nhận từ bếp — DR " + deliveryRecordId);
                stockMovementRepository.save(inMv);

                toTransfer = toTransfer.subtract(take);
            }

            if (toTransfer.compareTo(BigDecimal.ZERO) > 0) {
                log.warn("confirmDelivery: không đủ tồn kho KITCHEN để chuyển, còn thiếu {}", toTransfer);
            }
        }

        DeliveryRecord fresh = deliveryRecordRepository.findById(deliveryRecordId).orElseThrow();
        DeliveryRecordResponse resp = toDeliveryResponse(fresh, designService.responsesFor(List.of(deliveryRecordId)),
                designService.accessoriesFor(List.of(deliveryRecordId)));
        resp.setStockWarnings(designResult.stockWarnings());
        return resp;
    }
}
