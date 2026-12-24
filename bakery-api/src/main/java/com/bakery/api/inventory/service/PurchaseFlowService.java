package com.bakery.api.inventory.service;

import java.io.IOException;
import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.auth.service.UserNames;
import com.bakery.api.inventory.dto.PurchaseFlowItemResponse;
import com.bakery.api.master.dto.ItemBySupplierResponse;
import com.bakery.api.master.service.ItemService;
import com.bakery.api.inventory.dto.PurchaseFlowRequest;
import com.bakery.api.inventory.dto.PurchaseFlowResponse;
import com.bakery.api.inventory.entity.Attachment;
import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.api.inventory.entity.InventoryRequestEdit;
import com.bakery.api.inventory.entity.InventoryRequestLine;
import com.bakery.api.inventory.entity.PaymentStatus;
import com.bakery.api.inventory.repository.AttachmentRepository;
import com.bakery.api.inventory.repository.InventoryRequestEditRepository;
import com.bakery.api.inventory.repository.InventoryRequestLineRepository;
import com.bakery.api.inventory.repository.InventoryRequestRepository;
import com.bakery.api.inventory.service.PurchaseFlow.Step;
import com.bakery.api.master.entity.Item;
import com.bakery.api.master.entity.ItemPackaging;
import com.bakery.api.master.entity.Supplier;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.entity.WarehouseRole;
import com.bakery.api.master.repository.CodeValueRepository;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.master.repository.ItemPackagingRepository;
import com.bakery.api.master.repository.SupplierRepository;
import com.bakery.api.master.service.WarehouseRoles;
import com.bakery.api.pricing.repository.IngredientPriceRepository;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.entity.EntityStatus;
import com.bakery.framework.entity.InventoryRequestType;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.security.BakeryActorResolver;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * 28/BE-3: phiếu nhập nhiều cấp của kho bật {@code purchase_workflow} (thiết kế §6). Trạng thái đi theo
 * {@link PurchaseFlow}; ở đây chỉ kiểm quyền, dữ liệu từng bước và ghi DB. Phiếu thường (Kho Chính) không qua đây.
 */
@Service
@RequiredArgsConstructor
public class PurchaseFlowService {

    static final String SCREEN = "PURCHASE_FLOW";
    static final String RECEIVE_PHOTO = "RECEIVE";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final InventoryRequestRepository repository;
    private final InventoryRequestLineRepository lineRepository;
    private final AttachmentRepository attachmentRepository;
    private final InventoryRequestEditRepository editRepository;
    private final SupplierRepository supplierRepository;
    private final ItemLookupRepository itemRepository;
    private final ItemPackagingRepository packagingRepository;
    private final IngredientPriceRepository ingredientPriceRepository;
    private final CodeValueRepository codeValueRepository;
    private final WarehouseRoles warehouseRoles;
    private final InventoryRequestService inventoryRequestService;
    private final AccessScope scope;
    private final StepHistoryService stepHistory;
    private final UserNames userNames;
    private final LowStockService lowStock;
    private final ItemService itemService;
    private final BakeryActorResolver actorResolver;
    private final AttachmentStore attachments;

    // ── Đọc ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<PurchaseFlowResponse> list(String flowStatus, LocalDate from, LocalDate to, String q, int page, int size) {
        gate("VIEW");
        if (flowStatus != null && !flowStatus.isBlank() && !PurchaseFlow.LABELS.containsKey(flowStatus)) {
            throw new IllegalStateException("Trạng thái phiếu không hợp lệ");
        }
        Set<UUID> mine = scope.isAdmin() ? null : scope.warehouseIds();
        String needle = q == null ? "" : q.trim().toLowerCase().replace("%", "").replace("_", "");
        // flow_status not null → dùng được idx_inv_req_flow_status; kho nhận lọc theo kho user được gán
        Specification<InventoryRequest> spec = (r, cq, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            ps.add(cb.equal(r.get("requestType"), InventoryRequestType.PURCHASE));
            ps.add(cb.isNotNull(r.get("flowStatus")));
            ps.add(cb.equal(r.get("status"), EntityStatus.ACTIVE));
            if (flowStatus != null && !flowStatus.isBlank()) ps.add(cb.equal(r.get("flowStatus"), flowStatus));
            if (from != null) ps.add(cb.greaterThanOrEqualTo(r.get("requestDate"), from));
            if (to != null) ps.add(cb.lessThanOrEqualTo(r.get("requestDate"), to));
            if (!needle.isEmpty()) ps.add(cb.like(cb.lower(r.get("code")), "%" + needle + "%"));
            if (mine != null) {
                if (mine.isEmpty()) ps.add(cb.disjunction());
                else ps.add(r.get("targetWarehouse").get("id").in(mine));
            }
            return cb.and(ps.toArray(new Predicate[0]));
        };
        Page<InventoryRequest> p = repository.findAll(spec, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Order.desc("requestDate"), Sort.Order.desc("createdAt"))));
        List<UUID> ids = p.getContent().stream().map(InventoryRequest::getId).toList();
        Map<UUID, InventoryRequest> loaded = new HashMap<>();
        if (!ids.isEmpty()) repository.findByIdIn(ids).forEach(x -> loaded.put(x.getId(), x));
        Map<UUID, List<InventoryRequestLine>> lines = new HashMap<>();
        if (!ids.isEmpty()) {
            lineRepository.findWithItemByRequestIds(ids)
                    .forEach(l -> lines.computeIfAbsent(l.getInventoryRequest().getId(), k -> new ArrayList<>()).add(l));
        }
        Map<String, String> names = userNames.of(loaded.values().stream().map(InventoryRequest::getCreatedBy).toList());
        List<PurchaseFlowResponse> out = ids.stream()
                .map(id -> toResponse(loaded.get(id), lines.getOrDefault(id, List.of()), false, names)).toList();
        return new PageImpl<>(out, p.getPageable(), p.getTotalElements());
    }

    @Transactional(readOnly = true)
    public PurchaseFlowResponse detail(UUID id) {
        gate("VIEW");
        InventoryRequest e = load(id);
        return toResponse(e, e.getLines(), true).withHistory(stepHistory.of(e.getId(), PurchaseFlow::label));
    }

    // ── Tạo, sửa ─────────────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse create(PurchaseFlowRequest req) {
        gate("CREATE");
        if (req == null) throw new IllegalArgumentException("Thiếu nội dung phiếu");
        InventoryRequest e = new InventoryRequest();
        e.setRequestType(InventoryRequestType.PURCHASE);
        e.setRequestDate(LocalDate.now(VN));
        // 28/BE-20 (D56): ngày giao do Admin / Kế toán chọn ở bước giá, lúc tạo bỏ qua
        e.setNote(req.note());
        e.setTargetWarehouse(resolveTarget(req.targetWarehouseId()));
        if (req.supplierId() == null) throw new IllegalStateException("Chọn nhà cung cấp");
        e.setSupplier(findActiveSupplier(req.supplierId()));
        e.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        e.setFlowStatus(PurchaseFlow.PENDING_MANAGER);
        e.setCode(nextCode());
        rebuildLines(e, req.lines(), false, false);   // giá lúc tạo bị bỏ qua (§6.1)
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse update(UUID id, PurchaseFlowRequest req) {
        gate("VIEW");
        InventoryRequest e = load(id);
        if (req == null) throw new IllegalArgumentException("Thiếu nội dung phiếu");
        String st = e.getFlowStatus();
        switch (st) {
            case PurchaseFlow.PENDING_MANAGER -> {
                // gửi riêng supplierId (không kèm dòng) bởi người có SUPPLIER_CHANGE = đổi NCC, không phải sửa nội dung phiếu
                // 28/BE-20 (D56): người tạo (CREATE) hoặc QL (APPROVE_MANAGER) sửa dòng, ghi chú; không nhận ngày giao, đơn giá
                boolean editor = scope.can(SCREEN, "CREATE") || scope.can(SCREEN, "APPROVE_MANAGER");
                if (editor && !(req.lines() == null && scope.can(SCREEN, "SUPPLIER_CHANGE"))) {
                    applyHeader(e, req, false);
                    boolean changed = changeSupplier(e, req.supplierId());
                    rebuildLines(e, req.lines(), false, changed);
                } else supplierOnly(e, req);
            }
            case PurchaseFlow.PENDING_ADMIN -> { if (scope.can(SCREEN, "APPROVE_ADMIN")) priceStep(e, req); else supplierOnly(e, req); }
            case PurchaseFlow.PENDING_ACCOUNTING -> { if (scope.can(SCREEN, "ACCOUNTING")) priceStep(e, req); else supplierOnly(e, req); }
            case PurchaseFlow.REJECTED -> {
                scope.require(SCREEN, "EDIT_LOCKED");
                applyHeader(e, req, true);
                boolean changed = changeSupplier(e, req.supplierId());
                rebuildLines(e, req.lines(), true, changed);
            }
            case PurchaseFlow.LOCKED, PurchaseFlow.SENT, PurchaseFlow.READY ->
                    throw new IllegalStateException("Phiếu đã khóa, hãy dùng \"Sửa phiếu đã khóa\"");
            default -> throw new IllegalStateException("Phiếu đang ở trạng thái \"" + PurchaseFlow.label(st) + "\", không sửa được");
        }
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    private void applyHeader(InventoryRequest e, PurchaseFlowRequest req, boolean takeDate) {
        if (takeDate && req.expectedDeliveryDate() != null) e.setExpectedDeliveryDate(req.expectedDeliveryDate());
        e.setNote(req.note());
        if (req.targetWarehouseId() != null && !req.targetWarehouseId().equals(e.getTargetWarehouse().getId())) {
            e.setTargetWarehouse(resolveTarget(req.targetWarehouseId()));
        }
    }

    /**
     * Bước Admin / Kế toán (28/BE-20, D56): sửa số lượng và đơn giá của dòng có sẵn, ngày giao dự kiến, NCC (SUPPLIER_CHANGE).
     * Không thêm / bớt / đổi hàng: dòng gửi lên phải khớp đủ dòng hiện có theo (mặt hàng, quy cách).
     */
    private void priceStep(InventoryRequest e, PurchaseFlowRequest req) {
        Map<String, InventoryRequestLine> have = new LinkedHashMap<>();
        e.getLines().forEach(l -> have.put(key(l), l));
        Map<String, BigDecimal> sentCost = new HashMap<>(), sentQty = new HashMap<>();
        final String fixedLines = "Ở bước này chỉ sửa được số lượng, đơn giá, ngày giao và nhà cung cấp, không thêm, bớt hoặc đổi hàng";
        if (req.lines() != null) {
            Set<String> seen = new HashSet<>();
            for (PurchaseFlowRequest.Line r : req.lines()) {
                String k = key(r.itemId(), r.packagingId());
                InventoryRequestLine l = have.get(k);
                if (l == null || !seen.add(k)) throw new IllegalStateException(fixedLines);
                if (r.purchaseQty() != null) {
                    if (r.purchaseQty().signum() <= 0) throw new IllegalStateException(l.getItem().getName() + ": số lượng phải lớn hơn 0");
                    sentQty.put(k, r.purchaseQty());
                }
                if (r.unitCost() != null) sentCost.put(k, r.unitCost());
            }
            if (seen.size() != have.size()) throw new IllegalStateException(fixedLines);
        }
        LocalDate day = req.expectedDeliveryDate();
        if (day != null && !day.equals(e.getExpectedDeliveryDate())) {
            if (day.isBefore(LocalDate.now(VN))) throw new IllegalStateException("Ngày giao dự kiến không được trước hôm nay");
            e.setExpectedDeliveryDate(day);
        }
        sentQty.forEach((k, q) -> {
            InventoryRequestLine l = have.get(k);
            l.setPurchaseQty(q);
            l.setQuantity(l.getPackaging() != null ? q.multiply(l.getPackaging().getQtyPerPack()) : q);
        });
        boolean supplierChanged = changeSupplier(e, req.supplierId());
        if (supplierChanged) requireLinesBelong(e, true);
        for (Map.Entry<String, InventoryRequestLine> en : have.entrySet()) {
            InventoryRequestLine l = en.getValue();
            BigDecimal sent = sentCost.get(en.getKey());
            if (sent != null) {
                if (sent.signum() < 0) throw new IllegalStateException("Đơn giá không được âm");
                l.setUnitCost(sent);
            } else if (supplierChanged || l.getUnitCost() == null) {
                l.setUnitCost(suggestPrice(e.getSupplier(), l.getItem(), l.getPackaging()));   // giá hiện có của NCC, có thì gợi ý
            }
        }
    }

    /**
     * D53: đổi NCC cả phiếu (chỉ khi gửi NCC khác NCC hiện tại; trùng thì bỏ qua). Cần SUPPLIER_CHANGE (Admin luôn có), NCC mới
     * phải đang hoạt động. Kiểm dòng thuộc NCC mới do nơi gọi làm (sau khi biết danh sách dòng cuối).
     */
    private boolean changeSupplier(InventoryRequest e, UUID newId) {
        if (newId == null || (e.getSupplier() != null && e.getSupplier().getId().equals(newId))) {
            if (e.getSupplier() == null) throw new IllegalStateException("Chọn nhà cung cấp");
            return false;
        }
        scope.require(SCREEN, "SUPPLIER_CHANGE");
        e.setSupplier(findActiveSupplier(newId));
        return true;
    }

    /** Người chỉ có SUPPLIER_CHANGE (không có quyền của bước): chỉ đổi NCC, hàng / số lượng / giá do người khác sửa. */
    private void supplierOnly(InventoryRequest e, PurchaseFlowRequest req) {
        // 28/BE-23 (QC L-2): chỉ nêu "Đổi nhà cung cấp" khi người gọi thật sự gửi NCC khác; còn lại là không có quyền sửa ở bước này
        boolean differs = req.supplierId() != null && (e.getSupplier() == null || !e.getSupplier().getId().equals(req.supplierId()));
        if (!differs && !scope.can(SCREEN, "SUPPLIER_CHANGE")) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "Không có quyền sửa phiếu ở bước này");
        }
        scope.require(SCREEN, "SUPPLIER_CHANGE");
        if (changeSupplier(e, req.supplierId())) {
            requireLinesBelong(e, true);
            e.getLines().forEach(l -> l.setUnitCost(suggestPrice(e.getSupplier(), l.getItem(), l.getPackaging())));
        }
    }

    /** D53: mọi dòng phải là mặt hàng thuộc NCC của phiếu (cùng query với /items/by-supplier); kho nhận ở đây luôn là kho nhiều cấp. */
    private void requireLinesBelong(InventoryRequest e, boolean change) {
        Supplier s = e.getSupplier();
        if (s == null || e.getLines().isEmpty()) return;
        Set<UUID> belong = new HashSet<>();
        for (Object[] row : itemRepository.findIdsBySupplier(s.getId())) belong.add((UUID) row[0]);
        Map<UUID, String> lines = new LinkedHashMap<>();
        e.getLines().forEach(l -> lines.put(l.getItem().getId(), l.getItem().getName()));
        String m = PurchaseFlow.supplierBlocker(s.getName(), PurchaseFlow.outsiders(belong, lines), change);
        if (m != null) throw new IllegalStateException(m);
    }

    /** GET /items?supplierId=: NL thuộc NCC (cùng định nghĩa 12/BE-1) kèm tồn cụm Kho Tổng, ngưỡng, mức nhập, số gợi ý nhập. */
    @Transactional(readOnly = true)
    public List<PurchaseFlowItemResponse> items(UUID supplierId) {
        gate("CREATE");
        List<ItemBySupplierResponse> base = itemService.findBySupplier(supplierId);
        Map<UUID, BigDecimal> stock = lowStock.stockOf(base.stream().map(ItemBySupplierResponse::getId).toList());
        return base.stream().map(i -> new PurchaseFlowItemResponse(i.getId(), i.getCode(), i.getName(), i.getUnit(), i.getItemType(),
                i.getImageUrl(), i.getPackagings(), i.getMatchedBy(), stock.get(i.getId()), i.getMinStockQuantity(), i.getRestockQuantity(),
                LowStockService.suggested(i.getRestockQuantity(), stock.get(i.getId())))).toList();
    }

    /** GET /suppliers: NCC đang hoạt động để chọn lúc tạo / đổi, chỉ id, mã, tên (NV không cần màn danh mục NCC). */
    @Transactional(readOnly = true)
    public List<PurchaseFlowResponse.Ref> suppliers() {
        scope.assertKhoTong();
        if (!scope.can(SCREEN, "SUPPLIER_CHANGE")) scope.require(SCREEN, "CREATE");
        java.text.Collator vi = java.text.Collator.getInstance(java.util.Locale.forLanguageTag("vi"));
        return supplierRepository.findByStatusOrderByName(EntityStatus.ACTIVE).stream()
                .sorted(java.util.Comparator.comparing(Supplier::getName, vi))
                .map(s -> new PurchaseFlowResponse.Ref(s.getId(), s.getCode(), s.getName())).toList();
    }

    // ── Chuyển bước ──────────────────────────────────────────────

    /** D52: ở bước QL / Kế toán chỉ vai trò có quyền duyệt được; Admin → 403 nêu rõ ai duyệt bước này. */
    private void requireApprover(String status, Step step) {
        String perm = PurchaseFlow.permissionFor(status, step);
        String owner = PurchaseFlow.roleOnlyApprover(status);
        if (owner == null || scope.canByRole(SCREEN, perm)) { scope.require(SCREEN, perm); return; }
        if (scope.isAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bước này do " + owner + " duyệt");
        scope.require(SCREEN, perm);
    }

    @Transactional
    public PurchaseFlowResponse approve(UUID id) {
        InventoryRequest e = stepDoc(id);
        String from = e.getFlowStatus();
        requireApprover(from, Step.APPROVE);
        if (PurchaseFlow.PENDING_ADMIN.equals(from) || PurchaseFlow.PENDING_ACCOUNTING.equals(from)) {
            String m = priceBlocker(e.getLines().stream().map(InventoryRequestLine::getUnitCost).toList());
            if (m != null) throw new IllegalStateException(m);
            if (PurchaseFlow.PENDING_ACCOUNTING.equals(from) && e.getExpectedDeliveryDate() == null) {
                throw new IllegalStateException("Chưa chọn ngày giao dự kiến");   // D56: Kế toán chốt phải có ngày giao
            }
        }
        e.setFlowStatus(PurchaseFlow.next(from, Step.APPROVE, null));
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse reject(UUID id, String reason) {
        InventoryRequest e = stepDoc(id);
        String from = e.getFlowStatus();
        requireApprover(from, Step.REJECT);
        if (reason == null || reason.isBlank()) throw new IllegalStateException("Cần ghi lý do từ chối");
        e.setFlowStatus(PurchaseFlow.next(from, Step.REJECT, null));
        e.setRejectedStep(from);
        e.setRejectedReason(reason.trim());
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse resubmit(UUID id) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, PurchaseFlow.permissionFor(e.getFlowStatus(), Step.RESUBMIT));
        e.setFlowStatus(PurchaseFlow.next(e.getFlowStatus(), Step.RESUBMIT, e.getRejectedStep()));
        e.setRejectedStep(null);
        e.setRejectedReason(null);
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse send(UUID id) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, PurchaseFlow.permissionFor(e.getFlowStatus(), Step.SEND));
        e.setFlowStatus(PurchaseFlow.next(e.getFlowStatus(), Step.SEND, null));
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse cancel(UUID id) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, PurchaseFlow.permissionFor(e.getFlowStatus(), Step.CANCEL));
        cancelDoc(e, "Hủy đơn");
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public PurchaseFlowResponse settle(UUID id, String note) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, PurchaseFlow.permissionFor(e.getFlowStatus(), Step.SETTLE));
        if (note == null || note.isBlank()) throw new IllegalStateException("Cần ghi chú khi kết thúc với số thực tế");
        complete(e);
        e.setNote(((e.getNote() == null || e.getNote().isBlank()) ? "" : e.getNote() + " | ") + "Kết thúc với số thực tế: " + note.trim());
        // phiếu bù đang chờ nhận thì hủy theo
        for (InventoryRequest c : repository.findByRefillOfId(e.getId())) {
            if (PurchaseFlow.READY.equals(c.getFlowStatus())) { cancelDoc(c, "Phiếu gốc đã kết thúc với số thực tế"); repository.save(c); }
        }
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    private void cancelDoc(InventoryRequest e, String why) {
        e.setFlowStatus(PurchaseFlow.next(e.getFlowStatus(), Step.CANCEL, null));
        e.setApprovalStatus(ApprovalStatus.REJECTED);
        e.setRejectedReason(why);
    }

    /** Xong hẳn: COMPLETED + APPROVED để màn / báo cáo cũ đếm đúng (§4.4). */
    private void complete(InventoryRequest e) {
        e.setFlowStatus(PurchaseFlow.COMPLETED);
        e.setApprovalStatus(ApprovalStatus.APPROVED);
        e.setApprovedAt(Instant.now());
        e.setApprovedBy(actorResolver.currentUsername());
    }

    // ── Nhận hàng ────────────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse receive(UUID id, PurchaseFlowRequest.Receive req) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, PurchaseFlow.permissionFor(e.getFlowStatus(), Step.RECEIVE_FULL));
        if (attachmentRepository.countByOwnerIdAndKind(id, RECEIVE_PHOTO) < 1) {
            throw new IllegalStateException("Cần ít nhất một ảnh nhận hàng");
        }
        if (req == null || req.lines() == null || req.lines().isEmpty()) throw new IllegalArgumentException("Thiếu danh sách dòng nhận hàng");
        Map<UUID, PurchaseFlowRequest.ReceiveLine> sent = new HashMap<>();
        for (PurchaseFlowRequest.ReceiveLine l : req.lines()) {
            if (l == null || l.lineId() == null) throw new IllegalArgumentException("Mỗi dòng phải có dòng phiếu");
            if (sent.put(l.lineId(), l) != null) throw new IllegalArgumentException("Dòng phiếu bị trùng: " + l.lineId());
        }
        Set<UUID> lineIds = e.getLines().stream().map(InventoryRequestLine::getId).collect(Collectors.toCollection(LinkedHashSet::new));
        if (!lineIds.equals(sent.keySet())) {
            throw new IllegalArgumentException("Phải gửi đủ và đúng mọi dòng của phiếu (" + lineIds.size() + " dòng)");
        }
        Set<String> reasons = reasonCodes("RECEIVE_DIFF_REASON");
        List<String> errors = new ArrayList<>();
        Map<UUID, BigDecimal> received = new HashMap<>();
        for (InventoryRequestLine line : e.getLines()) {
            PurchaseFlowRequest.ReceiveLine r = sent.get(line.getId());
            BigDecimal qty = receivedQty(line, r);
            received.put(line.getId(), qty);
            String m = receiveLineBlocker(line.getItem().getName(), line.getQuantity(), qty, r.reasonCode(), r.note(), reasons);
            if (m != null) errors.add(m);
        }
        if (!errors.isEmpty()) throw new IllegalStateException("Số nhận không hợp lệ: " + String.join("; ", errors));
        if (received.values().stream().allMatch(v -> v.signum() == 0)) {
            throw new IllegalStateException("Tất cả số nhận bằng 0 — hãy hủy đơn");
        }

        List<BigDecimal> ordered = new ArrayList<>(), got = new ArrayList<>();
        for (InventoryRequestLine line : e.getLines()) {
            PurchaseFlowRequest.ReceiveLine r = sent.get(line.getId());
            BigDecimal qty = received.get(line.getId());
            boolean diff = qty.compareTo(line.getQuantity()) != 0;
            line.setReceivedQty(qty);
            line.setReasonCode(diff ? r.reasonCode() : null);
            line.setNote(diff && r.note() != null && !r.note().isBlank() ? r.note().trim() : line.getNote());
            ordered.add(line.getQuantity());
            got.add(qty);
        }
        e.setReceivedDate(LocalDate.now(VN));
        e.setReceivedBy(actorResolver.currentUsername());
        inventoryRequestService.approvePurchase(e);   // tạo lô theo số thực nhận (giá, hạn dùng, quy cách lô)

        if (PurchaseFlow.receiveStep(ordered, got) == Step.RECEIVE_FULL) complete(e);
        else e.setFlowStatus(PurchaseFlow.next(e.getFlowStatus(), Step.RECEIVE_SHORT, null));
        repository.save(e);
        if (e.getRefillOf() != null) completeRootIfFilled(e.getRefillOf());
        return toResponse(e, e.getLines(), true);
    }

    /** Tổng nhận (gốc + mọi phiếu bù không hủy) đủ số đặt → phiếu gốc đang SHORT tự sang COMPLETED. */
    private void completeRootIfFilled(InventoryRequest root) {
        if (!PurchaseFlow.SHORT.equals(root.getFlowStatus())) return;
        Map<String, BigDecimal> missing = PurchaseFlow.shortage(orderedByKey(root), receivedDocs(root, false));
        if (PurchaseFlow.allZero(missing)) {
            complete(root);
            repository.save(root);
        }
    }

    private static BigDecimal receivedQty(InventoryRequestLine line, PurchaseFlowRequest.ReceiveLine r) {
        ItemPackaging pack = line.getPackaging();
        BigDecimal perPack = pack != null && pack.getQtyPerPack() != null && pack.getQtyPerPack().signum() > 0 ? pack.getQtyPerPack() : null;
        if (r.receivedPacks() != null && perPack != null) return r.receivedPacks().multiply(perPack);   // số bao → đơn vị gốc
        if (r.receivedQty() != null) return r.receivedQty();
        if (r.receivedPacks() != null) throw new IllegalArgumentException(line.getItem().getName() + ": dòng không có quy cách, hãy gửi số lượng thực nhận");
        throw new IllegalArgumentException(line.getItem().getName() + ": thiếu số thực nhận");
    }

    // ── Giao bù ──────────────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse refill(UUID id, PurchaseFlowRequest.Refill req) {
        InventoryRequest root = stepDoc(id);
        scope.require(SCREEN, "REFILL");
        if (!PurchaseFlow.SHORT.equals(root.getFlowStatus())) {
            throw new IllegalStateException("Chỉ giao bù cho phiếu đang giao thiếu");
        }
        if (root.getRefillOf() != null) throw new IllegalStateException("Phiếu bù không tạo tiếp phiếu bù, hãy tạo từ phiếu gốc");
        if (req == null || req.lines() == null || req.lines().isEmpty()) throw new IllegalArgumentException("Chưa chọn dòng nào để giao bù");
        Map<String, BigDecimal> remaining = PurchaseFlow.shortage(orderedByKey(root), receivedDocs(root, true));
        Map<UUID, InventoryRequestLine> byId = new HashMap<>();
        root.getLines().forEach(l -> byId.put(l.getId(), l));

        InventoryRequest c = new InventoryRequest();
        c.setRequestType(InventoryRequestType.PURCHASE);
        c.setRequestDate(LocalDate.now(VN));
        c.setExpectedDeliveryDate(req.expectedDeliveryDate() != null ? req.expectedDeliveryDate() : root.getExpectedDeliveryDate());
        c.setNote("Giao bù phiếu " + root.getCode());
        c.setTargetWarehouse(root.getTargetWarehouse());
        c.setSupplier(root.getSupplier());
        c.setRefillOf(root);
        c.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        c.setFlowStatus(PurchaseFlow.READY);   // bỏ qua duyệt / khóa / gửi NCC (§6.3)
        c.setCode(nextCode());
        Set<UUID> seen = new HashSet<>();
        int i = 0;
        for (PurchaseFlowRequest.RefillLine r : req.lines()) {
            InventoryRequestLine src = r == null || r.lineId() == null ? null : byId.get(r.lineId());
            if (src == null) throw new IllegalArgumentException("Dòng không thuộc phiếu này");
            if (!seen.add(r.lineId())) throw new IllegalArgumentException("Dòng phiếu bị trùng: " + r.lineId());
            BigDecimal left = remaining.getOrDefault(key(src), BigDecimal.ZERO);
            String name = src.getItem().getName();
            if (r.qty() == null || r.qty().signum() <= 0) throw new IllegalStateException(name + ": số giao bù phải lớn hơn 0");
            if (r.qty().compareTo(left) > 0) {
                throw new IllegalStateException(name + ": chỉ còn thiếu " + left.stripTrailingZeros().toPlainString() + " " + src.getUnit());
            }
            InventoryRequestLine l = new InventoryRequestLine();
            l.setInventoryRequest(c);
            l.setItem(src.getItem());
            l.setPackaging(src.getPackaging());
            l.setUnit(src.getUnit());
            l.setQuantity(r.qty());
            ItemPackaging p = src.getPackaging();
            l.setPurchaseQty(p != null && p.getQtyPerPack() != null && p.getQtyPerPack().signum() > 0
                    ? r.qty().divide(p.getQtyPerPack(), 4, RoundingMode.HALF_UP) : r.qty());
            l.setUnitCost(src.getUnitCost());   // cùng đơn giá (D41)
            l.setSortOrder(++i);
            c.getLines().add(l);
        }
        repository.save(c);
        return toResponse(c, c.getLines(), true);
    }

    // ── Sửa phiếu đã khóa ────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse editLocked(UUID id, PurchaseFlowRequest.EditLocked req) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, "EDIT_LOCKED");
        if (!Set.of(PurchaseFlow.LOCKED, PurchaseFlow.SENT, PurchaseFlow.READY).contains(e.getFlowStatus())) {
            throw new IllegalStateException("Chỉ sửa được phiếu đã khóa, đang xử lý hoặc chờ vận chuyển");
        }
        if (req == null || req.reasonCode() == null || !reasonCodes("PURCHASE_EDIT_REASON").contains(req.reasonCode())) {
            throw new IllegalStateException("Cần chọn lý do sửa phiếu");
        }
        Map<UUID, InventoryRequestLine> byId = new HashMap<>();
        e.getLines().forEach(l -> byId.put(l.getId(), l));
        List<Map<String, Object>> changes = new ArrayList<>();
        if (req.expectedDeliveryDate() != null && !req.expectedDeliveryDate().equals(e.getExpectedDeliveryDate())) {
            changes.add(change(null, "expectedDeliveryDate", e.getExpectedDeliveryDate(), req.expectedDeliveryDate()));
            e.setExpectedDeliveryDate(req.expectedDeliveryDate());
        }
        if (req.lines() != null) {
            Set<UUID> seen = new HashSet<>();
            for (PurchaseFlowRequest.EditLine r : req.lines()) {
                InventoryRequestLine l = r == null || r.lineId() == null ? null : byId.get(r.lineId());
                if (l == null) throw new IllegalArgumentException("Dòng không thuộc phiếu này");
                if (!seen.add(r.lineId())) throw new IllegalArgumentException("Dòng phiếu bị trùng: " + r.lineId());
                if (r.purchaseQty() != null && r.purchaseQty().compareTo(l.getPurchaseQty()) != 0) {
                    if (r.purchaseQty().signum() <= 0) throw new IllegalStateException(l.getItem().getName() + ": số lượng phải lớn hơn 0");
                    changes.add(change(l.getId(), "purchaseQty", l.getPurchaseQty(), r.purchaseQty()));
                    ItemPackaging p = l.getPackaging();
                    l.setPurchaseQty(r.purchaseQty());
                    l.setQuantity(p != null ? r.purchaseQty().multiply(p.getQtyPerPack()) : r.purchaseQty());
                }
                if (r.unitCost() != null && (l.getUnitCost() == null || r.unitCost().compareTo(l.getUnitCost()) != 0)) {
                    if (r.unitCost().signum() < 0) throw new IllegalStateException("Đơn giá không được âm");
                    changes.add(change(l.getId(), "unitCost", l.getUnitCost(), r.unitCost()));
                    l.setUnitCost(r.unitCost());
                }
            }
        }
        if (changes.isEmpty()) throw new IllegalStateException("Không có thay đổi nào để lưu");
        InventoryRequestEdit log = new InventoryRequestEdit();
        log.setRequestId(e.getId());
        log.setReasonCode(req.reasonCode());
        log.setNote(req.note());
        log.setChanges(changes);
        log.setEditedBy(actorResolver.currentUsername());
        editRepository.save(log);
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    private static Map<String, Object> change(UUID lineId, String field, Object oldV, Object newV) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lineId", lineId);
        m.put("field", field);
        m.put("old", oldV == null ? null : oldV.toString());
        m.put("new", newV.toString());
        return m;
    }

    // ── Ảnh ──────────────────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse.Att addAttachment(UUID id, String kind, MultipartFile file) throws IOException {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, "RECEIVE");
        if (!RECEIVE_PHOTO.equals(kind)) throw new IllegalStateException("Loại ảnh không hợp lệ");
        if (!PurchaseFlow.READY.equals(e.getFlowStatus())) throw new IllegalStateException("Chỉ thêm ảnh khi phiếu đang chờ vận chuyển");
        return toAtt(attachments.save(id, kind, file));
    }

    @Transactional
    public void deleteAttachment(UUID id, UUID attachmentId) {
        InventoryRequest e = stepDoc(id);
        scope.require(SCREEN, "RECEIVE");
        if (!PurchaseFlow.READY.equals(e.getFlowStatus())) throw new IllegalStateException("Chỉ xóa ảnh khi phiếu đang chờ vận chuyển");
        attachments.delete(id, attachmentId);
    }

    // ── Quy tắc thuần (có test) ──────────────────────────────────

    /** Duyệt cấp Admin / Kế toán cần đơn giá đủ mọi dòng (NCC đã chọn từ lúc tạo, 28/BE-14). */
    static String priceBlocker(List<BigDecimal> unitCosts) {
        if (unitCosts.stream().anyMatch(c -> c == null)) return "Còn dòng chưa có đơn giá";
        return null;
    }

    /** Kiểm một dòng khi nhận: không âm; lệch số đặt thì cần lý do hợp lệ, lý do Khác cần ghi chú. */
    static String receiveLineBlocker(String name, BigDecimal ordered, BigDecimal received, String reasonCode, String note, Set<String> validReasons) {
        if (received == null || received.signum() < 0) return name + ": số nhận không được âm";
        if (received.compareTo(ordered) == 0) return null;
        if (reasonCode == null || reasonCode.isBlank()) return name + ": số nhận lệch số đặt, cần chọn lý do";
        if (!validReasons.contains(reasonCode)) return name + ": lý do không hợp lệ";
        if ("OTHER".equals(reasonCode) && (note == null || note.isBlank())) return name + ": lý do Khác cần ghi chú";
        return null;
    }

    static String key(UUID itemId, UUID packagingId) { return itemId + "|" + (packagingId == null ? "-" : packagingId); }

    static String key(InventoryRequestLine l) { return key(l.getItem().getId(), l.getPackaging() == null ? null : l.getPackaging().getId()); }

    // ── Hỗ trợ ───────────────────────────────────────────────────

    private void gate(String action) {
        scope.require(SCREEN, action);
        scope.assertKhoTong();
    }

    /** Phiếu của luồng này + user được gán kho nhận. */
    private InventoryRequest load(UUID id) {
        scope.assertKhoTong();
        InventoryRequest e = repository.findById(id)
                .filter(x -> x.getRequestType() == InventoryRequestType.PURCHASE && x.getFlowStatus() != null)
                .orElseThrow(() -> new ResourceNotFoundException("InventoryRequest", id));
        scope.assertWarehouse(e.getTargetWarehouse());
        return e;
    }

    /** Phiếu cho một thao tác chuyển bước: quyền cụ thể kiểm sau khi biết trạng thái. */
    private InventoryRequest stepDoc(UUID id) { return load(id); }

    private Warehouse resolveTarget(UUID id) {
        List<Warehouse> ws = warehouseRoles.withRole(WarehouseRole.PURCHASE_WORKFLOW);
        Warehouse w;
        if (id == null) {
            if (ws.isEmpty()) throw new IllegalStateException("Chưa có kho nào dùng luồng nhập nhiều cấp");
            if (ws.size() > 1) throw new IllegalStateException("Cần chọn kho nhận hàng");
            w = ws.get(0);
        } else {
            w = ws.stream().filter(x -> x.getId().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Kho này không dùng luồng nhập nhiều cấp"));
        }
        scope.assertWarehouse(w);
        return w;
    }

    private Supplier findActiveSupplier(UUID id) {
        Supplier s = supplierRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Supplier", id));
        if (s.getStatus() != EntityStatus.ACTIVE) throw new IllegalStateException("Nhà cung cấp " + s.getName() + " không còn hoạt động");
        return s;
    }

    private String nextCode() {
        String prefix = "PO-" + LocalDate.now(VN).format(DATE_FMT) + "-";
        return repository.nextCode(prefix);
    }

    private Set<String> reasonCodes(String group) {
        return codeValueRepository.findByGroupKeyAndStatusOrderBySortOrderAsc(group, EntityStatus.ACTIVE).stream()
                .map(c -> c.getCode()).collect(Collectors.toSet());
    }

    /** Thay toàn bộ dòng (tạo, sửa phiếu chờ QL, sửa phiếu bị từ chối). {@code takeCost}: nhận đơn giá client gửi. */
    private void rebuildLines(InventoryRequest e, List<PurchaseFlowRequest.Line> in, boolean takeCost, boolean resuggest) {
        if (in == null || in.isEmpty()) throw new IllegalStateException("Phiếu phải có ít nhất một dòng");
        Map<String, BigDecimal> oldCost = new HashMap<>();
        for (InventoryRequestLine l : e.getLines()) oldCost.put(key(l), l.getUnitCost());
        e.getLines().clear();
        Set<String> seen = new HashSet<>();
        int i = 0;
        for (PurchaseFlowRequest.Line r : in) {
            if (r == null || r.itemId() == null) throw new IllegalStateException("Mỗi dòng phải chọn mặt hàng");
            Item item = itemRepository.findById(r.itemId()).orElseThrow(() -> new ResourceNotFoundException("Item", r.itemId()));
            if (r.purchaseQty() == null || r.purchaseQty().signum() <= 0) throw new IllegalStateException(item.getName() + ": số lượng phải lớn hơn 0");
            ItemPackaging pack = null;
            if (r.packagingId() != null) {
                pack = packagingRepository.findById(r.packagingId())
                        .orElseThrow(() -> new IllegalStateException("Quy cách đóng gói không tồn tại"));
                if (!pack.getItem().getId().equals(item.getId())) throw new IllegalStateException(item.getName() + ": quy cách không thuộc mặt hàng");
            }
            String k = key(item.getId(), pack == null ? null : pack.getId());
            if (!seen.add(k)) throw new IllegalStateException(item.getName() + ": bị trùng dòng");
            InventoryRequestLine l = new InventoryRequestLine();
            l.setInventoryRequest(e);
            l.setItem(item);
            l.setPackaging(pack);
            l.setPurchaseQty(r.purchaseQty());
            l.setQuantity(pack != null ? r.purchaseQty().multiply(pack.getQtyPerPack()) : r.purchaseQty());
            l.setUnit(item.getUnit());
            BigDecimal cost = takeCost && r.unitCost() != null ? r.unitCost()
                    : resuggest ? suggestPrice(e.getSupplier(), item, pack) : oldCost.get(k);   // đổi NCC → gợi ý lại giá
            if (cost != null && cost.signum() < 0) throw new IllegalStateException("Đơn giá không được âm");
            l.setUnitCost(cost);
            l.setSortOrder(++i);
            e.getLines().add(l);
        }
        requireLinesBelong(e, resuggest);
    }

    /** Giá hiện có của NCC cho mặt hàng (giá/bao nếu dòng có quy cách); không có → null. */
    private BigDecimal suggestPrice(Supplier supplier, Item item, ItemPackaging pack) {
        if (supplier == null) return null;
        var prices = ingredientPriceRepository.findByItemIdAndSupplierIdOrderByEffectiveDateDesc(item.getId(), supplier.getId());
        if (prices.isEmpty()) return null;
        BigDecimal perUnit = prices.get(0).getPrice();
        return pack != null && pack.getQtyPerPack() != null && pack.getQtyPerPack().signum() > 0
                ? perUnit.multiply(pack.getQtyPerPack()).setScale(4, RoundingMode.HALF_UP) : perUnit;
    }

    private static Map<String, BigDecimal> orderedByKey(InventoryRequest root) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        root.getLines().forEach(l -> m.merge(key(l), l.getQuantity(), BigDecimal::add));
        return m;
    }

    /**
     * Số đã nhận theo từng phiếu (gốc + phiếu bù không hủy). {@code countPending}: phiếu bù chưa nhận (READY) tính theo số
     * đã đặt để giao bù lần hai không đặt trùng.
     */
    private List<Map<String, BigDecimal>> receivedDocs(InventoryRequest root, boolean countPending) {
        List<Map<String, BigDecimal>> out = new ArrayList<>();
        out.add(receivedByKey(root, false));
        for (InventoryRequest c : repository.findByRefillOfId(root.getId())) {
            if (PurchaseFlow.CANCELLED.equals(c.getFlowStatus())) continue;
            out.add(receivedByKey(c, countPending && PurchaseFlow.READY.equals(c.getFlowStatus())));
        }
        return out;
    }

    private static Map<String, BigDecimal> receivedByKey(InventoryRequest d, boolean useOrdered) {
        Map<String, BigDecimal> m = new HashMap<>();
        for (InventoryRequestLine l : d.getLines()) {
            BigDecimal q = useOrdered ? l.getQuantity() : l.getReceivedQty();
            if (q != null) m.merge(key(l), q, BigDecimal::add);
        }
        return m;
    }

    // ── Response ─────────────────────────────────────────────────

    private PurchaseFlowResponse toResponse(InventoryRequest e, List<InventoryRequestLine> lines, boolean detail) {
        return toResponse(e, lines, detail, userNames.of(e.getCreatedBy() == null ? List.of() : List.of(e.getCreatedBy())));
    }

    private PurchaseFlowResponse toResponse(InventoryRequest e, List<InventoryRequestLine> lines, boolean detail, Map<String, String> names) {
        boolean seePrice = scope.can(SCREEN, "PRICE");
        boolean seeSupplier = scope.can(SCREEN, "SUPPLIER_VIEW");   // D55: hai cờ độc lập, thấy NCC không kéo theo thấy giá
        String st = e.getFlowStatus();
        boolean received = PurchaseFlow.SHORT.equals(st) || PurchaseFlow.COMPLETED.equals(st);
        InventoryRequest root = e.getRefillOf() != null ? e.getRefillOf() : e;
        boolean isRoot = e.getRefillOf() == null;

        Map<String, BigDecimal> remainingByKey = null;
        List<InventoryRequest> children = List.of();
        if (detail && isRoot) {
            children = repository.findByRefillOfId(e.getId());
        }
        if (detail && received && isRoot) {
            remainingByKey = PurchaseFlow.shortage(orderedByKey(e), receivedDocs(e, false));
        }
        final Map<String, BigDecimal> remaining = remainingByKey;

        List<PurchaseFlowResponse.Line> ls = lines.stream().map(l -> {
            ItemPackaging p = l.getPackaging();
            BigDecimal left = !received ? null
                    : remaining != null ? remaining.get(key(l))
                    : l.getReceivedQty() == null ? null : l.getQuantity().subtract(l.getReceivedQty()).max(BigDecimal.ZERO);
            BigDecimal total = seePrice ? InventoryRequestService.lineTotal(l, received) : null;
            return new PurchaseFlowResponse.Line(l.getId(), l.getItem().getId(),
                    new PurchaseFlowResponse.Ref(l.getItem().getId(), l.getItem().getCode(), l.getItem().getName()),
                    p == null ? null : new PurchaseFlowResponse.Ref(p.getId(), p.getCode(), p.getName()),
                    p == null ? null : p.getQtyPerPack(), l.getUnit(), l.getPurchaseQty(), l.getQuantity(), l.getReceivedQty(), left,
                    l.getReasonCode(), l.getNote(), seePrice ? l.getUnitCost() : null, total);
        }).toList();

        BigDecimal totalAmount = !seePrice ? null : ls.stream().map(PurchaseFlowResponse.Line::totalCost)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);

        List<PurchaseFlowResponse.Att> atts = null;
        List<PurchaseFlowResponse.Edit> edits = null;
        List<PurchaseFlowResponse.Refill> refills = null;
        List<String> actions = null;
        if (detail) {
            atts = attachmentRepository.findByOwnerIdOrderByCreatedAtAsc(e.getId()).stream().map(PurchaseFlowService::toAtt).toList();
            edits = editRepository.findByRequestIdOrderByEditedAtDesc(e.getId()).stream()
                    .map(x -> new PurchaseFlowResponse.Edit(x.getId(), x.getReasonCode(), x.getNote(), x.getChanges(), x.getEditedBy(), x.getEditedAt()))
                    .toList();
            refills = children.stream().map(c -> new PurchaseFlowResponse.Refill(c.getId(), c.getCode(), c.getFlowStatus())).toList();
            boolean refillable = PurchaseFlow.SHORT.equals(st) && isRoot
                    && !PurchaseFlow.allZero(PurchaseFlow.shortage(orderedByKey(e), receivedDocs(e, true)));
            java.util.function.Predicate<String> can = a -> scope.can(SCREEN, a);
            actions = PurchaseFlow.allowedActions(st, can, a -> scope.canByRole(SCREEN, a), refillable, e.getPaymentStatus() != PaymentStatus.PAID, seePrice);
        }
        Warehouse w = e.getTargetWarehouse();
        Supplier s = e.getSupplier();
        return new PurchaseFlowResponse(e.getId(), e.getCode(), st, PurchaseFlow.label(st), e.getRejectedStep(), e.getRejectedReason(),
                e.getRequestDate(), e.getExpectedDeliveryDate(), e.getNote(),
                w == null ? null : new PurchaseFlowResponse.Ref(w.getId(), w.getCode(), w.getName()),
                seeSupplier && s != null ? new PurchaseFlowResponse.Ref(s.getId(), s.getCode(), s.getName()) : null,
                !seeSupplier, !seePrice,
                e.getRefillOf() == null ? null : new PurchaseFlowResponse.Ref(root.getId(), root.getCode(), null),
                e.getPaymentStatus() == null ? null : e.getPaymentStatus().name(), totalAmount,
                e.getCreatedBy(), names.get(e.getCreatedBy()), e.getCreatedAt(), ls, atts, edits, refills, actions, null);
    }

    private static PurchaseFlowResponse.Att toAtt(Attachment a) {
        return new PurchaseFlowResponse.Att(a.getId(), a.getKind(), a.getUrl(), a.getCreatedBy(), a.getCreatedAt());
    }
}
