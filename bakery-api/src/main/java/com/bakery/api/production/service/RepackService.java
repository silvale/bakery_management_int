package com.bakery.api.production.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.auth.service.UserNames;
import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.api.inventory.entity.InventoryRequestLine;
import com.bakery.framework.entity.MovementType;
import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.inventory.entity.StockMovement;
import com.bakery.api.inventory.repository.InventoryRequestRepository;
import com.bakery.api.inventory.repository.StockLotRepository;
import com.bakery.api.inventory.repository.StockMovementRepository;
import com.bakery.api.inventory.service.PackFilter;
import com.bakery.api.inventory.service.RepackFlow;
import com.bakery.api.inventory.service.RepackFlow.LotPart;
import com.bakery.api.inventory.service.RepackFlow.Pooled;
import com.bakery.api.inventory.service.StockTransfer;
import com.bakery.api.master.entity.Item;
import com.bakery.api.master.entity.ItemPackaging;
import com.bakery.api.master.entity.ProcessingKind;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.master.repository.ItemPackagingRepository;
import com.bakery.api.production.dto.ProcessingDto.DocRow;
import com.bakery.api.production.dto.ProductionPoolDto.Ref;
import com.bakery.api.production.dto.RepackDto.*;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.entity.InventoryRequestType;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.security.BakeryActorResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 28/BE-6: Bộ phận Đóng gói (thiết kế §9). Phiếu {@code REPACK}: tạo (QL) → lấy hàng (NV Xử lý, chuyển lô đúng quy cách nguồn
 * sang bộ phận, giữ cho phiếu) → xác nhận số thực làm ra (NV Văn phòng, trừ lô giữ, tạo lô quy cách đích) hoặc hủy.
 * Kho bộ phận là kho đích của phiếu, {@code processing_source} là kho nguồn.
 */
@Service
@RequiredArgsConstructor
public class RepackService {

    private static final String SCREEN = "PROCESSING";
    private static final String REF = "REPACK";
    private static final java.time.format.DateTimeFormatter DATE_FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    private final InventoryRequestRepository requestRepository;
    private final com.bakery.api.inventory.repository.InventoryRequestLineRepository lineRepository;
    private final StockLotRepository stockLotRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ItemLookupRepository itemRepository;
    private final ItemPackagingRepository packagingRepository;
    private final StockTransfer stockTransfer;
    private final ProcessingService processing;
    private final AccessScope scope;
    private final UserNames userNames;
    private final BakeryActorResolver actorResolver;

    // ── Tạo ──────────────────────────────────────────────────────────────────

    @Transactional
    public Doc create(UUID whId, CreateBody req) {
        Warehouse dept = processing.dept(whId, ProcessingKind.PACKING);
        scope.require(SCREEN, "CREATE");
        if (req == null || req.lines() == null || req.lines().isEmpty()) throw new IllegalStateException("Chưa chọn mặt hàng nào để đóng gói");
        InventoryRequest e = new InventoryRequest();
        e.setRequestType(InventoryRequestType.REPACK);
        e.setRequestDate(WipDocs.today());
        e.setSourceWarehouse(dept.getProcessingSource());
        e.setTargetWarehouse(dept);
        e.setNote(req.note());
        e.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        e.setFlowStatus(RepackFlow.PENDING_PICK);
        String prefix = "DG-" + WipDocs.today().format(DATE_FMT) + "-";
        e.setCode(requestRepository.nextCode(prefix));
        Set<String> seen = new HashSet<>();
        for (CreateLine l : req.lines()) {
            if (l == null || l.itemId() == null) throw new IllegalStateException("Mỗi dòng phải chọn mặt hàng");
            Item item = itemRepository.findById(l.itemId()).orElseThrow(() -> new ResourceNotFoundException("Item", l.itemId()));
            if (item.getRepackPackagingId() == null) throw new IllegalStateException(item.getName() + " chưa có quy cách đóng gói quy định");
            ItemPackaging target = packagingRepository.findById(item.getRepackPackagingId())
                    .orElseThrow(() -> new IllegalStateException(item.getName() + ": quy cách đóng gói quy định không còn"));
            ItemPackaging src = l.sourcePackagingId() == null ? null : packagingRepository.findById(l.sourcePackagingId()).orElse(null);
            String m = lineBlocker(item.getName(), src != null && src.getItem().getId().equals(item.getId()),
                    src != null && src.getId().equals(target.getId()), l.sourcePacks(),
                    src == null ? null : RepackFlow.plannedPacks(l.sourcePacks() == null ? BigDecimal.ZERO : l.sourcePacks(), src.getQtyPerPack(), target.getQtyPerPack()));
            if (m != null) throw new IllegalStateException(m);
            if (!seen.add(item.getId() + "|" + src.getId())) throw new IllegalStateException(item.getName() + ": bị trùng dòng cùng quy cách nguồn");
            requireCreatable(item, src, l.sourcePacks(), e.getSourceWarehouse().getId());
            InventoryRequestLine line = new InventoryRequestLine();
            line.setInventoryRequest(e);
            line.setItem(item);
            line.setUnit(item.getUnit());
            line.setPackaging(src);
            line.setPurchaseQty(l.sourcePacks());
            line.setQuantity(l.sourcePacks().multiply(src.getQtyPerPack()));
            line.setTargetPackaging(target);
            line.setPlannedPacks(RepackFlow.plannedPacks(l.sourcePacks(), src.getQtyPerPack(), target.getQtyPerPack()));
            line.setSortOrder(e.getLines().size());
            e.getLines().add(line);
        }
        return toDoc(requestRepository.save(e));
    }

    /**
     * 28/BE-11 + BE-19: số bao xin phải ≤ tồn chưa giữ của đúng quy cách nguồn trừ số bao các phiếu khác đang chờ lấy. Không giữ lô
     * lúc tạo (lô giữ lúc lấy hàng). Không có đường sửa phiếu đóng gói (sai thì hủy rồi tạo lại).
     * ponytail: không khóa, hai người tạo cùng lúc vẫn lọt; bước lấy hàng kiểm lại và chặn (không âm kho).
     */
    private void requireCreatable(Item item, ItemPackaging src, BigDecimal packs, UUID sourceWhId) {
        BigDecimal have = StockTransfer.freeQty(stockLotRepository
                .findByItemIdAndWarehouseIdAndQtyRemainingGreaterThanOrderByReceivedDateAscCreatedAtAsc(
                        item.getId(), sourceWhId, BigDecimal.ZERO), PackFilter.of(src));
        BigDecimal waiting = lineRepository.waitingRepackPacks(item.getId(), src.getId(), sourceWhId);
        BigDecimal creatable = RepackFlow.creatableQty(have, waiting, src.getQtyPerPack());
        if (creatable.compareTo(packs.multiply(src.getQtyPerPack())) < 0) {
            throw new IllegalStateException(PackFilter.shortMessage(item.getName(), src, item.getUnit(), creatable) + RepackFlow.waitingSuffix(waiting));
        }
    }

    /** Dòng tạo phiếu hợp lệ? Trả lý do hoặc null (hàm thuần để test). */
    static String lineBlocker(String name, boolean srcOfItem, boolean sameAsTarget, BigDecimal sourcePacks, BigDecimal plannedPacks) {
        if (!srcOfItem) return name + ": chọn quy cách nguồn của mặt hàng này";
        if (sameAsTarget) return name + ": quy cách nguồn trùng quy cách đích, không cần đóng gói";
        if (sourcePacks == null || sourcePacks.signum() <= 0) return name + ": số bao nguồn phải lớn hơn 0";
        if (plannedPacks == null || plannedPacks.signum() <= 0) return name + ": số bao nguồn quá ít, không đóng được bao đích nào";
        return null;
    }

    // ── Lấy hàng ─────────────────────────────────────────────────────────────

    /** NV Xử lý xác nhận số bao nguồn thực lấy; chỉ dòng của mình. Lấy đủ mọi dòng thì phiếu sang PICKED. */
    @Transactional
    public Doc pick(UUID id, PickBody req) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "PICK");
        requireStatus(e, RepackFlow.PENDING_PICK);
        Warehouse dept = e.getTargetWarehouse();
        Map<UUID, BigDecimal> in = new LinkedHashMap<>();
        for (PickLine pl : req == null || req.lines() == null ? List.<PickLine>of() : req.lines()) {
            if (pl == null || pl.lineId() == null || pl.sourcePacks() == null || pl.sourcePacks().signum() < 0) {
                throw new IllegalStateException("Số bao lấy không hợp lệ");
            }
            in.merge(pl.lineId(), pl.sourcePacks(), BigDecimal::add);
        }
        Set<UUID> mine = scope.assignedOnly() ? scope.assignedItemIds() : null;
        Map<UUID, InventoryRequestLine> byId = new HashMap<>();
        e.getLines().forEach(l -> byId.put(l.getId(), l));
        for (UUID lid : in.keySet()) {
            InventoryRequestLine l = byId.get(lid);
            if (l == null) throw new IllegalStateException("Dòng không thuộc phiếu này");
            if (mine != null && !mine.contains(l.getItem().getId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, l.getItem().getName() + " không thuộc phần việc của bạn");
            }
        }
        for (InventoryRequestLine l : new ArrayList<>(e.getLines())) {
            boolean visible = mine == null || mine.contains(l.getItem().getId());
            if (!visible || l.getReceivedQty() != null) continue;   // dòng người khác / đã lấy rồi
            BigDecimal packs = in.get(l.getId());
            if (packs == null) throw new IllegalStateException(l.getItem().getName() + ": chưa nhập số bao thực lấy");
            if (packs.compareTo(l.getPurchaseQty()) > 0) {
                throw new IllegalStateException(l.getItem().getName() + ": lấy nhiều hơn kế hoạch (" + WipDocs.plain(l.getPurchaseQty()) + " bao)");
            }
            if (packs.signum() == 0) { e.getLines().remove(l); continue; }
            BigDecimal qty = packs.multiply(l.getPackaging().getQtyPerPack());
            BigDecimal left = stockTransfer.move(l.getItem(), qty, e.getSourceWarehouse(), dept, null, null, WipDocs.today(), REF, e.getId(),
                    "Lấy hàng đóng gói, phiếu " + e.getCode(), "Nhận hàng đóng gói, phiếu " + e.getCode(),
                    PackFilter.of(l.getPackaging()), null, e.getId());
            if (left.signum() > 0) {
                throw new IllegalStateException(PackFilter.shortMessage(l.getItem().getName(), l.getPackaging(), l.getItem().getUnit(), qty.subtract(left)));
            }
            l.setReceivedQty(qty);
            l.setPlannedPacks(RepackFlow.plannedPacks(packs, l.getPackaging().getQtyPerPack(), l.getTargetPackaging().getQtyPerPack()));
        }
        if (e.getLines().isEmpty()) throw new IllegalStateException("Chưa lấy dòng nào, muốn bỏ phiếu thì hủy phiếu");
        if (e.getLines().stream().allMatch(l -> l.getReceivedQty() != null)) e.setFlowStatus(RepackFlow.PICKED);
        return toDoc(requestRepository.save(e));
    }

    // ── Xác nhận số thực tế ──────────────────────────────────────────────────

    @Transactional
    public Doc complete(UUID id, CompleteBody req) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "COMPLETE");
        requireStatus(e, RepackFlow.PICKED);
        Map<UUID, BigDecimal> actual = new HashMap<>();
        for (ActualLine a : req == null || req.lines() == null ? List.<ActualLine>of() : req.lines()) {
            if (a == null || a.lineId() == null || a.actualPacks() == null || a.actualPacks().signum() < 0) {
                throw new IllegalStateException("Số bao thực tế không hợp lệ");
            }
            actual.merge(a.lineId(), a.actualPacks(), BigDecimal::add);
        }
        Warehouse dept = e.getTargetWarehouse();
        Warehouse output = dept.getProcessingOutput();
        List<StockLot> held = stockLotRepository.findByWarehouseIdAndReservedForDocIdAndQtyRemainingGreaterThanOrderByReceivedDateAscCreatedAtAsc(
                dept.getId(), e.getId(), BigDecimal.ZERO);
        for (InventoryRequestLine l : e.getLines()) {
            BigDecimal packs = actual.get(l.getId());
            if (packs == null) throw new IllegalStateException(l.getItem().getName() + ": chưa nhập số bao thực tế");
            List<StockLot> mine = held.stream().filter(x -> x.getItem().getId().equals(l.getItem().getId())
                    && x.getPackaging() != null && x.getPackaging().getId().equals(l.getPackaging().getId())).toList();
            Pooled pooled = RepackFlow.pool(mine.stream().map(x -> new LotPart(x.getQtyRemaining(), x.getUnitCost(), x.getExpiryDate(),
                    x.getSupplier() == null ? null : x.getSupplier().getId())).toList());
            BigDecimal made = packs.multiply(l.getTargetPackaging().getQtyPerPack());
            BigDecimal loss = RepackFlow.loss(l.getItem().getName(), pooled.qty(), made);
            for (StockLot lot : mine) {   // trừ hết lô giữ cho phiếu
                StockMovement out = new StockMovement();
                out.setLot(lot);
                out.setMovementType(MovementType.OUT);
                out.setQty(lot.getQtyRemaining());
                out.setRefId(e.getId());
                out.setRefType(REF);
                out.setNote("Đóng gói, phiếu " + e.getCode());
                stockMovementRepository.save(out);
                lot.setQtyRemaining(BigDecimal.ZERO);
                stockLotRepository.save(lot);
            }
            if (made.signum() > 0) {
                StockLot in = new StockLot();
                in.setItem(l.getItem());
                in.setWarehouse(output);
                if (!mine.isEmpty() && pooled.commonSupplier() != null) in.setSupplier(mine.get(0).getSupplier());
                in.setQtyInitial(made);
                in.setQtyRemaining(made);
                in.setUnitCost(pooled.avgCost());
                in.setReceivedDate(WipDocs.today());
                in.setExpiryDate(pooled.earliestExpiry());
                in.setPackaging(l.getTargetPackaging());
                in.setQtyReceivedPack(packs);
                StockLot saved = stockLotRepository.save(in);
                StockMovement inMv = new StockMovement();
                inMv.setLot(saved);
                inMv.setMovementType(MovementType.IN);
                inMv.setQty(made);
                inMv.setRefId(e.getId());
                inMv.setRefType(REF);
                inMv.setNote("Nhận hàng đã đóng gói, phiếu " + e.getCode());
                stockMovementRepository.save(inMv);
            }
            l.setActualPacks(packs);
            l.setAmount(RepackFlow.lossAmount(loss, pooled.avgCost()));
        }
        e.setFlowStatus(RepackFlow.COMPLETED);
        e.setApprovalStatus(ApprovalStatus.APPROVED);
        e.setApprovedAt(java.time.Instant.now());
        e.setApprovedBy(actorResolver.currentUserId());
        e.setReceivedBy(actorResolver.currentUsername());
        e.setReceivedDate(WipDocs.today());
        return toDoc(requestRepository.save(e));
    }

    // ── Hủy ──────────────────────────────────────────────────────────────────

    /** Trả lô đã lấy về kho nguồn (giữ quy cách nguồn). Phiếu luôn giữ lại ở CANCELLED (28/BE-8), có lấy hàng hay chưa. */
    @Transactional
    public Doc cancel(UUID id) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "CREATE");
        if (!RepackFlow.PENDING_PICK.equals(e.getFlowStatus()) && !RepackFlow.PICKED.equals(e.getFlowStatus())) {
            throw new IllegalStateException("Phiếu đang ở trạng thái \"" + RepackFlow.label(e.getFlowStatus()) + "\", không hủy được");
        }
        for (InventoryRequestLine l : e.getLines()) {
            if (l.getReceivedQty() == null) continue;
            BigDecimal left = stockTransfer.move(l.getItem(), l.getReceivedQty(), e.getTargetWarehouse(), e.getSourceWarehouse(), null, null,
                    WipDocs.today(), REF, e.getId(), "Hủy phiếu đóng gói " + e.getCode(), "Nhận lại hàng, hủy phiếu đóng gói " + e.getCode(),
                    PackFilter.of(l.getPackaging()), e.getId(), null);
            if (left.signum() > 0) throw new IllegalStateException(l.getItem().getName() + ": không trả lại đủ hàng về kho nguồn");
        }
        e.setFlowStatus(RepackFlow.CANCELLED);
        e.setApprovalStatus(ApprovalStatus.REJECTED);
        return toDoc(requestRepository.save(e));
    }

    // ── Đọc ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Doc detail(UUID id) {
        InventoryRequest e = load(id);
        scope.require(SCREEN, "VIEW");
        if (!visible(e)) throw new ResourceNotFoundException("InventoryRequest", id);
        return toDoc(e);
    }

    @Transactional(readOnly = true)
    public List<DocRow> docs(Warehouse dept, String status, String waiting, LocalDate from, LocalDate to) {
        LocalDate t = to != null ? to : WipDocs.today();
        LocalDate f = from != null ? from : t.minusDays(30);
        List<InventoryRequest> kept = new ArrayList<>();
        for (InventoryRequest e : requestRepository.findByRequestTypeAndTargetWarehouseIdAndRequestDateBetweenOrderByRequestDateDescCreatedAtDesc(
                InventoryRequestType.REPACK, dept.getId(), f, t)) {
            if (!visible(e)) continue;
            if (status != null && !status.isBlank() && !status.equals(e.getFlowStatus())) continue;
            // 28/BE-15: đóng gói chỉ có "chờ lấy hàng"; không có bước QL duyệt số lấy
            boolean waitingPick = RepackFlow.PENDING_PICK.equals(e.getFlowStatus());
            if (!ProcessingService.waitingMatches(waiting, waitingPick ? 1 : 0, 0)) continue;
            kept.add(e);
        }
        java.util.Map<String, String> names = userNames.of(kept.stream().map(InventoryRequest::getCreatedBy).toList());
        List<DocRow> out = new ArrayList<>();
        for (InventoryRequest e : kept) {
            out.add(new DocRow(e.getId(), e.getCode(), e.getFlowStatus(), e.getCreatedAt(), e.getCreatedBy(), names.get(e.getCreatedBy()),
                    visibleLines(e).size(), RepackFlow.PENDING_PICK.equals(e.getFlowStatus()) ? 1 : 0, 0));
        }
        return out;
    }

    // ── Hỗ trợ ───────────────────────────────────────────────────────────────

    private InventoryRequest load(UUID id) {
        scope.assertKhoTong();
        InventoryRequest e = requestRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("InventoryRequest", id));
        if (e.getRequestType() != InventoryRequestType.REPACK) throw new ResourceNotFoundException("InventoryRequest", id);
        scope.assertWarehouse(e.getTargetWarehouse());
        return e;
    }

    private static void requireStatus(InventoryRequest e, String status) {
        if (!status.equals(e.getFlowStatus())) {
            throw new IllegalStateException("Phiếu đang ở trạng thái \"" + RepackFlow.label(e.getFlowStatus()) + "\", không làm được bước này");
        }
    }

    /** NV Xử lý chỉ thấy phiếu có mặt hàng được giao. */
    private boolean visible(InventoryRequest e) { return !visibleLines(e).isEmpty(); }

    private List<InventoryRequestLine> visibleLines(InventoryRequest e) {
        if (!scope.assignedOnly()) return e.getLines();
        Set<UUID> mine = scope.assignedItemIds();
        return e.getLines().stream().filter(l -> mine.contains(l.getItem().getId())).toList();
    }

    private Doc toDoc(InventoryRequest e) {
        boolean seeCost = scope.canSeeCost();
        List<Line> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (InventoryRequestLine l : visibleLines(e)) {
            boolean done = RepackFlow.COMPLETED.equals(e.getFlowStatus());
            BigDecimal srcPer = l.getPackaging().getQtyPerPack();
            BigDecimal made = done && l.getActualPacks() != null ? l.getActualPacks().multiply(l.getTargetPackaging().getQtyPerPack()) : null;
            BigDecimal loss = made != null && l.getReceivedQty() != null ? l.getReceivedQty().subtract(made) : null;
            if (done && l.getAmount() != null) total = total.add(l.getAmount());
            lines.add(new Line(l.getId(), new Ref(l.getItem().getId(), l.getItem().getCode(), l.getItem().getName()), l.getUnit(),
                    pack(l.getPackaging()), l.getPurchaseQty(),
                    l.getReceivedQty() == null ? null : PackFilter.packsOf(l.getReceivedQty(), srcPer),
                    pack(l.getTargetPackaging()), l.getPlannedPacks(), l.getActualPacks(), l.getReceivedQty(), made, loss,
                    seeCost && done ? l.getAmount() : null));
        }
        return new Doc(e.getId(), e.getCode(), e.getFlowStatus(), RepackFlow.label(e.getFlowStatus()), e.getRequestDate(), e.getCreatedAt(),
                e.getCreatedBy(), userNames.of(e.getCreatedBy()), e.getNote(), Ref.of(e.getTargetWarehouse()), lines,
                RepackFlow.allowedActions(e.getFlowStatus(), a -> scope.can(SCREEN, a)), seeCost ? total : null);
    }

    private static Pack pack(ItemPackaging p) { return p == null ? null : new Pack(p.getId(), p.getName(), p.getQtyPerPack()); }
}
