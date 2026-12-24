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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import jakarta.persistence.criteria.Predicate;

import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.auth.service.UserNames;
import com.bakery.api.inventory.dto.PurchaseFlowResponse;
import com.bakery.api.inventory.dto.SupplierReturnRequest;
import com.bakery.api.inventory.dto.SupplierReturnResponse;
import com.bakery.api.inventory.entity.Attachment;
import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.api.inventory.entity.InventoryRequestLine;
import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.inventory.entity.StockMovement;
import com.bakery.api.inventory.repository.AttachmentRepository;
import com.bakery.api.inventory.repository.InventoryRequestLineRepository;
import com.bakery.api.inventory.repository.InventoryRequestRepository;
import com.bakery.api.inventory.repository.StockLotRepository;
import com.bakery.api.inventory.repository.StockMovementRepository;
import com.bakery.api.inventory.service.SupplierReturnFlow.Step;
import com.bakery.api.master.entity.ItemPackaging;
import com.bakery.api.master.entity.Supplier;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.service.WarehouseRoles;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.entity.EntityStatus;
import com.bakery.framework.entity.InventoryRequestType;
import com.bakery.framework.entity.MovementType;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.security.BakeryActorResolver;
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
 * 28/BE-4: phiếu trả NCC (thiết kế §7). DEFECT: duyệt cấp 2 chuyển hàng sang kho Hàng chờ trả, "Đã trả NCC" trừ hẳn và tính
 * tiền theo giá lô; WRONG_BRAND: chỉ ghi nhận, Kế toán nhập tiền. Kế tiếp theo {@link SupplierReturnFlow}.
 */
@Service
@RequiredArgsConstructor
public class SupplierReturnService {

    static final String SCREEN = "SUPPLIER_RETURNS";
    static final String REF_TYPE = "SUPPLIER_RETURN";
    static final String PHOTO = "RETURN";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final InventoryRequestRepository repository;
    private final InventoryRequestLineRepository lineRepository;
    private final AttachmentRepository attachmentRepository;
    private final AttachmentStore attachmentStore;
    private final StockLotRepository stockLotRepository;
    private final StockMovementRepository stockMovementRepository;
    private final StockTransfer stockTransfer;
    private final WarehouseRoles warehouseRoles;
    private final AccessScope scope;
    private final StepHistoryService stepHistory;
    private final UserNames userNames;
    private final BakeryActorResolver actorResolver;

    // ── Đọc ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<SupplierReturnResponse> list(String flowStatus, String returnGroup, LocalDate from, LocalDate to, int page, int size) {
        gate("VIEW");
        if (flowStatus != null && !flowStatus.isBlank() && !SupplierReturnFlow.LABELS.containsKey(flowStatus)) {
            throw new IllegalStateException("Trạng thái phiếu không hợp lệ");
        }
        if (returnGroup != null && !returnGroup.isBlank() && !SupplierReturnFlow.validGroup(returnGroup)) {
            throw new IllegalStateException("Nhóm trả hàng không hợp lệ");
        }
        Set<UUID> mine = scope.isAdmin() ? null : scope.warehouseIds();
        // request_type + request_date dùng idx_inventory_request_type_date; flow_status/return_group lọc tiếp trên tập đã nhỏ
        Specification<InventoryRequest> spec = (r, cq, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            ps.add(cb.equal(r.get("requestType"), InventoryRequestType.SUPPLIER_RETURN));
            ps.add(cb.equal(r.get("status"), EntityStatus.ACTIVE));
            if (flowStatus != null && !flowStatus.isBlank()) ps.add(cb.equal(r.get("flowStatus"), flowStatus));
            if (returnGroup != null && !returnGroup.isBlank()) ps.add(cb.equal(r.get("returnGroup"), returnGroup));
            if (from != null) ps.add(cb.greaterThanOrEqualTo(r.get("requestDate"), from));
            if (to != null) ps.add(cb.lessThanOrEqualTo(r.get("requestDate"), to));
            if (mine != null) {
                if (mine.isEmpty()) ps.add(cb.disjunction());
                else ps.add(r.get("sourceWarehouse").get("id").in(mine));
            }
            return cb.and(ps.toArray(new Predicate[0]));
        };
        Page<InventoryRequest> p = repository.findAll(spec, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Order.desc("requestDate"), Sort.Order.desc("createdAt"))));
        List<UUID> ids = p.getContent().stream().map(InventoryRequest::getId).toList();
        Map<UUID, InventoryRequest> loaded = new HashMap<>();
        Map<UUID, List<InventoryRequestLine>> lines = new HashMap<>();
        if (!ids.isEmpty()) {
            repository.findByIdIn(ids).forEach(x -> loaded.put(x.getId(), x));
            lineRepository.findWithItemByRequestIds(ids)
                    .forEach(l -> lines.computeIfAbsent(l.getInventoryRequest().getId(), k -> new ArrayList<>()).add(l));
        }
        Map<String, String> names = userNames.of(loaded.values().stream().map(InventoryRequest::getCreatedBy).toList());
        List<SupplierReturnResponse> out = ids.stream().map(id -> toResponse(loaded.get(id), lines.getOrDefault(id, List.of()), false, names)).toList();
        return new PageImpl<>(out, p.getPageable(), p.getTotalElements());
    }

    @Transactional(readOnly = true)
    public SupplierReturnResponse detail(UUID id) {
        gate("VIEW");
        InventoryRequest e = load(id);
        return toResponse(e, e.getLines(), true).withHistory(stepHistory.of(e.getId(), SupplierReturnFlow::label));
    }

    /** Dòng của phiếu nhập gốc + số còn trả được. */
    @Transactional(readOnly = true)
    public List<SupplierReturnResponse.Returnable> returnable(UUID purchaseId) {
        gate("CREATE");
        InventoryRequest orig = loadOriginal(purchaseId);
        Map<String, BigDecimal> returned = returnedByKey(orig.getId(), null);
        return orig.getLines().stream().map(l -> {
            ItemPackaging p = l.getPackaging();
            BigDecimal ret = returned.getOrDefault(PurchaseFlowService.key(l), BigDecimal.ZERO);
            return new SupplierReturnResponse.Returnable(l.getId(),
                    new SupplierReturnResponse.Ref(l.getItem().getId(), l.getItem().getCode(), l.getItem().getName()),
                    p == null ? null : new SupplierReturnResponse.Ref(p.getId(), p.getCode(), p.getName()), l.getUnit(),
                    l.getReceivedQty(), ret, SupplierReturnFlow.returnable(l.getReceivedQty(), ret));
        }).toList();
    }

    // ── Tạo, sửa ─────────────────────────────────────────────────

    @Transactional
    public SupplierReturnResponse create(SupplierReturnRequest req) {
        gate("CREATE");
        if (req == null) throw new IllegalArgumentException("Thiếu nội dung phiếu");
        InventoryRequest orig = loadOriginal(req.returnOfId());
        InventoryRequest e = new InventoryRequest();
        e.setRequestType(InventoryRequestType.SUPPLIER_RETURN);
        e.setRequestDate(LocalDate.now(VN));
        e.setReturnOf(orig);
        e.setSupplier(orig.getSupplier());
        e.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        e.setFlowStatus(SupplierReturnFlow.PENDING_MANAGER);
        e.setCode(nextCode());
        applyHeader(e, req, orig);
        rebuildLines(e, orig, req.lines());
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public SupplierReturnResponse update(UUID id, SupplierReturnRequest req) {
        InventoryRequest e = load(id);
        if (req == null) throw new IllegalArgumentException("Thiếu nội dung phiếu");
        switch (e.getFlowStatus()) {
            case SupplierReturnFlow.PENDING_MANAGER -> scope.require(SCREEN, "CREATE");
            case SupplierReturnFlow.REJECTED -> scope.require("PURCHASE_FLOW", "EDIT_LOCKED");
            default -> throw new IllegalStateException("Phiếu đang ở trạng thái \"" + SupplierReturnFlow.label(e.getFlowStatus()) + "\", không sửa được");
        }
        if (req.returnOfId() != null && !req.returnOfId().equals(e.getReturnOf().getId())) {
            throw new IllegalStateException("Không đổi được phiếu nhập gốc, hãy tạo phiếu trả mới");
        }
        InventoryRequest orig = e.getReturnOf();
        applyHeader(e, req, orig);
        rebuildLines(e, orig, req.lines());
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    private void applyHeader(InventoryRequest e, SupplierReturnRequest req, InventoryRequest orig) {
        if (!SupplierReturnFlow.validGroup(req.returnGroup())) throw new IllegalStateException("Cần chọn nhóm trả hàng");
        e.setReturnGroup(req.returnGroup());
        e.setNote(req.note());
        // kho đang chứa hàng trả; mặc định kho nhận của phiếu gốc. Nhóm WRONG_BRAND không động tồn nên chỉ dùng để xác định phạm vi
        Warehouse src = orig.getTargetWarehouse();
        if (SupplierReturnFlow.DEFECT.equals(req.returnGroup()) && req.sourceWarehouseId() != null) {
            src = warehouseRoles.khoTongGroup().stream().filter(w -> w.getId().equals(req.sourceWarehouseId())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Kho này không thuộc Kho Tổng"));
        }
        String m = InventoryRequestService.khoTongWarehouseBlocker(InventoryRequestType.SUPPLIER_RETURN, src);
        if (m == null) m = InventoryRequestService.wipWarehouseBlocker(InventoryRequestType.SUPPLIER_RETURN, src);
        if (m == null) m = InventoryRequestService.externalWarehouseBlocker(src);
        if (m != null) throw new IllegalStateException(m);
        scope.assertWarehouse(src);
        e.setSourceWarehouse(src);
    }

    private void rebuildLines(InventoryRequest e, InventoryRequest orig, List<SupplierReturnRequest.Line> in) {
        if (in == null || in.isEmpty()) throw new IllegalStateException("Phiếu phải có ít nhất một dòng");
        Map<UUID, InventoryRequestLine> byId = new HashMap<>();
        orig.getLines().forEach(l -> byId.put(l.getId(), l));
        Map<String, BigDecimal> returned = returnedByKey(orig.getId(), e.getId());
        e.getLines().clear();
        Set<UUID> seen = new HashSet<>();
        int i = 0;
        for (SupplierReturnRequest.Line r : in) {
            InventoryRequestLine src = r == null || r.purchaseLineId() == null ? null : byId.get(r.purchaseLineId());
            if (src == null) throw new IllegalStateException("Dòng không thuộc phiếu nhập gốc");
            if (!seen.add(r.purchaseLineId())) throw new IllegalStateException(src.getItem().getName() + ": bị trùng dòng");
            String name = src.getItem().getName();
            if (r.qty() == null || r.qty().signum() <= 0) throw new IllegalStateException(name + ": số lượng trả phải lớn hơn 0");
            BigDecimal max = SupplierReturnFlow.returnable(src.getReceivedQty(), returned.get(PurchaseFlowService.key(src)));
            if (r.qty().compareTo(max) > 0) {
                throw new IllegalStateException(name + ": chỉ trả được tối đa " + max.stripTrailingZeros().toPlainString() + " " + src.getUnit());
            }
            ItemPackaging p = src.getPackaging();
            InventoryRequestLine l = new InventoryRequestLine();
            l.setInventoryRequest(e);
            l.setItem(src.getItem());
            l.setPackaging(p);
            l.setUnit(src.getUnit());
            l.setQuantity(r.qty());
            l.setPurchaseQty(p != null && p.getQtyPerPack() != null && p.getQtyPerPack().signum() > 0
                    ? r.qty().divide(p.getQtyPerPack(), 4, RoundingMode.HALF_UP) : r.qty());
            l.setUnitCost(src.getUnitCost());
            l.setSortOrder(++i);
            e.getLines().add(l);
        }
    }

    // ── Chuyển bước ──────────────────────────────────────────────

    /** D52: ở bước chờ QL chỉ vai trò có quyền duyệt được; Admin → 403 nêu rõ ai duyệt bước này. */
    private void requireApprover(String status, String group, Step step) {
        String perm = SupplierReturnFlow.permissionFor(status, group, step);
        String owner = SupplierReturnFlow.roleOnlyApprover(status);
        if (owner == null || scope.canByRole(SCREEN, perm)) { scope.require(SCREEN, perm); return; }
        if (scope.isAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bước này do " + owner + " duyệt");
        scope.require(SCREEN, perm);
    }

    @Transactional
    public SupplierReturnResponse approve(UUID id) {
        InventoryRequest e = load(id);
        String from = e.getFlowStatus(), group = e.getReturnGroup();
        requireApprover(from, group, Step.APPROVE);
        if (SupplierReturnFlow.PENDING_MANAGER.equals(from) && attachmentRepository.countByOwnerIdAndKind(id, PHOTO) < 1) {
            throw new IllegalStateException("Cần ít nhất một ảnh hàng trả");
        }
        String to = SupplierReturnFlow.next(from, group, Step.APPROVE, null);
        if (SupplierReturnFlow.PENDING_ADMIN.equals(from)) {
            revalidate(e);
            if (SupplierReturnFlow.HOLDING.equals(to)) moveToHold(e);
            else { if (e.getRefundAmount() == null) e.setRefundAmount(BigDecimal.ZERO); finish(e, to); }
        }
        e.setFlowStatus(to);
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public SupplierReturnResponse reject(UUID id, String reason) {
        InventoryRequest e = load(id);
        String from = e.getFlowStatus();
        requireApprover(from, e.getReturnGroup(), Step.REJECT);
        if (reason == null || reason.isBlank()) throw new IllegalStateException("Cần ghi lý do từ chối");
        e.setFlowStatus(SupplierReturnFlow.next(from, e.getReturnGroup(), Step.REJECT, null));
        e.setRejectedStep(from);
        e.setRejectedReason(reason.trim());
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    @Transactional
    public SupplierReturnResponse resubmit(UUID id) {
        InventoryRequest e = load(id);
        scope.require("PURCHASE_FLOW", SupplierReturnFlow.permissionFor(e.getFlowStatus(), e.getReturnGroup(), Step.RESUBMIT));
        e.setFlowStatus(SupplierReturnFlow.next(e.getFlowStatus(), e.getReturnGroup(), Step.RESUBMIT, e.getRejectedStep()));
        e.setRejectedStep(null);
        e.setRejectedReason(null);
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    /** Đã trả NCC: trừ hẳn lô ở kho Hàng chờ trả của phiếu này, tiền = Σ số × giá chính lô bị trừ (D27). */
    @Transactional
    public SupplierReturnResponse handover(UUID id) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, SupplierReturnFlow.permissionFor(e.getFlowStatus(), e.getReturnGroup(), Step.HANDOVER));
        Warehouse hold = warehouseRoles.returnHold();
        List<StockLot> lots = new ArrayList<>(stockLotRepository
                .findByWarehouseIdAndReservedForDocIdAndQtyRemainingGreaterThanOrderByReceivedDateAscCreatedAtAsc(hold.getId(), e.getId(), BigDecimal.ZERO));
        BigDecimal total = BigDecimal.ZERO;
        for (InventoryRequestLine line : e.getLines()) {
            PackFilter pf = PackFilter.of(line.getPackaging());
            BigDecimal remaining = line.getQuantity(), lineAmount = BigDecimal.ZERO;
            for (StockLot lot : lots) {
                if (remaining.signum() <= 0) break;
                if (!lot.getItem().getId().equals(line.getItem().getId()) || !pf.matches(lot) || lot.getQtyRemaining().signum() <= 0) continue;
                BigDecimal deduct = remaining.min(lot.getQtyRemaining());
                lot.setQtyRemaining(lot.getQtyRemaining().subtract(deduct));
                stockLotRepository.save(lot);
                StockMovement out = new StockMovement();
                out.setLot(lot);
                out.setMovementType(MovementType.OUT);
                out.setQty(deduct);
                out.setRefId(e.getId());
                out.setRefType(REF_TYPE);
                out.setNote("Trả NCC theo phiếu " + e.getCode());
                stockMovementRepository.save(out);
                lineAmount = lineAmount.add(SupplierReturnFlow.lotAmount(deduct, lot.getUnitCost()));
                remaining = remaining.subtract(deduct);
            }
            if (remaining.signum() > 0) {
                throw new IllegalStateException(line.getItem().getName() + ": kho hàng chờ trả không đủ hàng của phiếu này");
            }
            line.setAmount(lineAmount);
            total = total.add(lineAmount);
        }
        e.setRefundAmount(total);
        finish(e, SupplierReturnFlow.next(e.getFlowStatus(), e.getReturnGroup(), Step.HANDOVER, null));
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    /** Kế toán nhập tiền hoàn của nhóm WRONG_BRAND (sau khi ghi nhận). */
    @Transactional
    public SupplierReturnResponse setAmount(UUID id, BigDecimal amount) {
        InventoryRequest e = load(id);
        scope.require("PURCHASE_FLOW", "PRICE");   // D55: dùng chung quyền tiền với phiếu nhập
        if (!SupplierReturnFlow.WRONG_BRAND.equals(e.getReturnGroup()) || !SupplierReturnFlow.RECORDED.equals(e.getFlowStatus())) {
            throw new IllegalStateException("Chỉ nhập tiền cho phiếu khác thương hiệu đã ghi nhận");
        }
        if (amount == null || amount.signum() < 0) throw new IllegalStateException("Số tiền không được âm");
        e.setRefundAmount(amount.setScale(2, RoundingMode.HALF_UP));
        repository.save(e);
        return toResponse(e, e.getLines(), true);
    }

    private void finish(InventoryRequest e, String status) {
        e.setFlowStatus(status);
        e.setApprovalStatus(ApprovalStatus.APPROVED);
        e.setApprovedAt(Instant.now());
        e.setApprovedBy(actorResolver.currentUsername());
    }

    /** Duyệt cấp 2 nhóm DEFECT: chuyển lô từ kho đang chứa sang Hàng chờ trả, giữ cho phiếu này (giữ giá lô). */
    private void moveToHold(InventoryRequest e) {
        Warehouse hold = warehouseRoles.returnHold();
        Warehouse source = e.getSourceWarehouse();
        for (InventoryRequestLine line : e.getLines()) {
            BigDecimal missing = stockTransfer.move(line.getItem(), line.getQuantity(), source, hold, null, null, LocalDate.now(VN),
                    REF_TYPE, e.getId(), "Chuyển hàng trả NCC theo phiếu " + e.getCode(), "Hàng chờ trả theo phiếu " + e.getCode(),
                    PackFilter.of(line.getPackaging()), null, e.getId());
            if (missing.signum() > 0) {
                String pack = line.getPackaging() != null ? " " + line.getPackaging().getName() : "";
                throw new IllegalStateException(line.getItem().getName() + ": kho " + source.getName() + " không đủ hàng" + pack
                        + " để trả (thiếu " + missing.stripTrailingZeros().toPlainString() + " " + line.getUnit() + ")");
            }
        }
    }

    /** Trước khi duyệt cấp 2: phiếu trả khác tạo sau không làm tổng trả vượt số đã nhận. */
    private void revalidate(InventoryRequest e) {
        Map<String, BigDecimal> returned = returnedByKey(e.getReturnOf().getId(), e.getId());
        Map<String, BigDecimal> received = new HashMap<>();
        e.getReturnOf().getLines().forEach(l -> received.merge(PurchaseFlowService.key(l),
                l.getReceivedQty() == null ? BigDecimal.ZERO : l.getReceivedQty(), BigDecimal::add));
        for (InventoryRequestLine l : e.getLines()) {
            String k = PurchaseFlowService.key(l);
            BigDecimal max = SupplierReturnFlow.returnable(received.get(k), returned.get(k));
            if (l.getQuantity().compareTo(max) > 0) {
                throw new IllegalStateException(l.getItem().getName() + ": chỉ trả được tối đa " + max.stripTrailingZeros().toPlainString() + " " + l.getUnit());
            }
        }
    }

    // ── Ảnh ──────────────────────────────────────────────────────

    @Transactional
    public PurchaseFlowResponse.Att addAttachment(UUID id, String kind, MultipartFile file) throws IOException {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "CREATE");
        if (!PHOTO.equals(kind)) throw new IllegalStateException("Loại ảnh không hợp lệ");
        requireEditable(e);
        return toAtt(attachmentStore.save(id, kind, file));
    }

    @Transactional
    public void deleteAttachment(UUID id, UUID attachmentId) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "CREATE");
        requireEditable(e);
        attachmentStore.delete(id, attachmentId);
    }

    private static void requireEditable(InventoryRequest e) {
        if (!SupplierReturnFlow.PENDING_MANAGER.equals(e.getFlowStatus()) && !SupplierReturnFlow.REJECTED.equals(e.getFlowStatus())) {
            throw new IllegalStateException("Chỉ thêm hoặc xóa ảnh khi phiếu đang chờ duyệt cấp 1 hoặc bị từ chối");
        }
    }

    // ── Hỗ trợ ───────────────────────────────────────────────────

    private void gate(String action) {
        scope.require(SCREEN, action);
        scope.assertKhoTong();
    }

    private InventoryRequest load(UUID id) {
        scope.assertKhoTong();
        InventoryRequest e = repository.findById(id).filter(x -> x.getRequestType() == InventoryRequestType.SUPPLIER_RETURN)
                .orElseThrow(() -> new ResourceNotFoundException("InventoryRequest", id));
        scope.assertWarehouse(e.getSourceWarehouse());
        return e;
    }

    /** Phiếu nhập gốc: nhiều cấp, đã hoàn thành, thuộc kho user được gán. */
    private InventoryRequest loadOriginal(UUID id) {
        if (id == null) throw new IllegalStateException("Cần chọn phiếu nhập gốc");
        InventoryRequest o = repository.findById(id)
                .filter(x -> x.getRequestType() == InventoryRequestType.PURCHASE && x.getFlowStatus() != null)
                .orElseThrow(() -> new ResourceNotFoundException("InventoryRequest", id));
        if (!PurchaseFlow.COMPLETED.equals(o.getFlowStatus())) throw new IllegalStateException("Chỉ trả hàng từ phiếu nhập đã hoàn thành");
        scope.assertWarehouse(o.getTargetWarehouse());
        return o;
    }

    /** Số đã trả theo (mặt hàng, quy cách) của một phiếu gốc, bỏ phiếu bị từ chối và phiếu {@code exclude}. */
    private Map<String, BigDecimal> returnedByKey(UUID originalId, UUID exclude) {
        Map<String, BigDecimal> m = new HashMap<>();
        for (InventoryRequest r : repository.findByReturnOfId(originalId)) {
            if (r.getId().equals(exclude) || SupplierReturnFlow.REJECTED.equals(r.getFlowStatus())) continue;
            r.getLines().forEach(l -> m.merge(PurchaseFlowService.key(l), l.getQuantity(), BigDecimal::add));
        }
        return m;
    }

    private String nextCode() {
        String prefix = "TH-" + LocalDate.now(VN).format(DATE_FMT) + "-";
        return repository.nextCode(prefix);
    }

    private SupplierReturnResponse toResponse(InventoryRequest e, List<InventoryRequestLine> lines, boolean detail) {
        return toResponse(e, lines, detail, userNames.of(e.getCreatedBy() == null ? List.of() : List.of(e.getCreatedBy())));
    }

    private SupplierReturnResponse toResponse(InventoryRequest e, List<InventoryRequestLine> lines, boolean detail, Map<String, String> names) {
        boolean seeSupplier = scope.can("PURCHASE_FLOW", "SUPPLIER_VIEW");   // D55
        boolean seeAmount = scope.can("PURCHASE_FLOW", "PRICE");
        List<SupplierReturnResponse.Line> ls = lines.stream().map(l -> {
            ItemPackaging p = l.getPackaging();
            return new SupplierReturnResponse.Line(l.getId(), l.getItem().getId(),
                    new SupplierReturnResponse.Ref(l.getItem().getId(), l.getItem().getCode(), l.getItem().getName()),
                    p == null ? null : new SupplierReturnResponse.Ref(p.getId(), p.getCode(), p.getName()),
                    p == null ? null : p.getQtyPerPack(), l.getUnit(), l.getPurchaseQty(), l.getQuantity(),
                    seeAmount ? l.getUnitCost() : null);
        }).toList();
        List<PurchaseFlowResponse.Att> atts = null;
        List<String> actions = null;
        if (detail) {
            atts = attachmentRepository.findByOwnerIdOrderByCreatedAtAsc(e.getId()).stream().map(SupplierReturnService::toAtt).toList();
            actions = SupplierReturnFlow.allowedActions(e.getFlowStatus(), e.getReturnGroup(),
                    k -> scope.can(k.substring(0, k.indexOf(':')), k.substring(k.indexOf(':') + 1)),
                    k -> scope.canByRole(k.substring(0, k.indexOf(':')), k.substring(k.indexOf(':') + 1)));
        }
        InventoryRequest o = e.getReturnOf();
        Warehouse w = e.getSourceWarehouse();
        Supplier s = e.getSupplier();
        return new SupplierReturnResponse(e.getId(), e.getCode(), e.getFlowStatus(), SupplierReturnFlow.label(e.getFlowStatus()),
                e.getReturnGroup(), e.getRejectedStep(), e.getRejectedReason(), e.getRequestDate(), e.getNote(),
                o == null ? null : new SupplierReturnResponse.Ref(o.getId(), o.getCode(), null),
                w == null ? null : new SupplierReturnResponse.Ref(w.getId(), w.getCode(), w.getName()),
                seeSupplier && s != null ? new SupplierReturnResponse.Ref(s.getId(), s.getCode(), s.getName()) : null,
                !seeSupplier, !seeAmount, seeAmount ? e.getRefundAmount() : null, e.getCreatedBy(), names.get(e.getCreatedBy()), e.getCreatedAt(), ls, atts, actions, null);
    }

    private static PurchaseFlowResponse.Att toAtt(Attachment a) {
        return new PurchaseFlowResponse.Att(a.getId(), a.getKind(), a.getUrl(), a.getCreatedBy(), a.getCreatedAt());
    }
}
