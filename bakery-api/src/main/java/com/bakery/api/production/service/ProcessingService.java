package com.bakery.api.production.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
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
import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.api.inventory.entity.InventoryRequestLine;
import com.bakery.api.inventory.repository.InventoryRequestRepository;
import com.bakery.api.inventory.service.StockTransfer;
import com.bakery.api.master.entity.Item;
import com.bakery.api.master.entity.ProcessingKind;
import com.bakery.api.master.entity.SemiProduct;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.repository.CodeValueRepository;
import com.bakery.api.master.repository.ItemLookupRepository;
import com.bakery.api.master.repository.WarehouseRepository;
import com.bakery.api.production.dto.ProcessingDto.*;
import com.bakery.api.production.dto.ProductionPoolDto.CreatedPick;
import com.bakery.api.production.dto.ProductionPoolDto.Ref;
import com.bakery.api.production.entity.ProductionRequest;
import com.bakery.api.production.entity.ProductionRequestLine;
import com.bakery.api.production.repository.ProductionRequestRepository;
import com.bakery.framework.entity.ApprovalStatus;
import com.bakery.framework.entity.EntityStatus;
import com.bakery.framework.entity.InventoryRequestType;
import com.bakery.framework.entity.ProductionLineStatus;
import com.bakery.framework.entity.ProductionType;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.security.BakeryActorResolver;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 28/BE-5: màn Bộ phận Gia công (thiết kế §8): tạo phiếu gia công (đã duyệt) + phiếu lấy NL từ kho nguồn của bộ phận, xem tồn
 * bộ phận, trả NL về kho nguồn. Lấy NL hai bước ở {@link ProductionPickService}; hoàn thành dòng dùng endpoint phiếu SX sẵn có.
 */
@Service
@RequiredArgsConstructor
public class ProcessingService {

    static final String SCREEN = "PROCESSING";
    private static final java.time.format.DateTimeFormatter DATE_FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    private final WarehouseRepository warehouseRepository;
    private final ProductionRequestRepository productionRequestRepository;
    private final InventoryRequestRepository requestRepository;
    private final ItemLookupRepository itemRepository;
    private final CodeValueRepository codeValueRepository;
    private final ProductionNeeds needs;
    private final org.springframework.beans.factory.ObjectProvider<RepackService> repack;
    private final ProductionPickService pickService;
    private final StockTransfer stockTransfer;
    private final WipDocs docs;
    private final AccessScope scope;
    private final BakeryActorResolver actorResolver;
    private final EntityManager em;
    private final UserNames userNames;

    // ── Quy tắc thuần (có test) ──────────────────────────────────────────────

    /** Dòng tạo phiếu gia công: mặt hàng phải là hàng gia công, số kế hoạch > 0. Trả lý do hoặc null. */
    static String productionLineBlocker(String name, boolean semi, boolean hasRecipe, BigDecimal plannedQty) {
        if (!semi) return name + " không phải hàng gia công";
        if (!hasRecipe) return name + " chưa có công thức";
        if (plannedQty == null || plannedQty.signum() <= 0) return name + ": số lượng phải lớn hơn 0";
        return null;
    }

    /** Dòng trả NL: số > 0, lý do hợp lệ, lý do Khác cần ghi chú. */
    static String returnLineBlocker(String name, BigDecimal qty, String reasonCode, String note, Set<String> validReasons) {
        if (qty == null || qty.signum() <= 0) return name + ": số lượng trả phải lớn hơn 0";
        if (reasonCode == null || reasonCode.isBlank()) return name + ": cần chọn lý do trả";
        if (!validReasons.contains(reasonCode)) return name + ": lý do không hợp lệ";
        if ("OTHER".equals(reasonCode) && (note == null || note.isBlank())) return name + ": lý do Khác cần ghi chú";
        return null;
    }

    /** NV Xử lý (chỉ phần việc được giao) thấy phiếu khi hàng đầu ra hoặc một NL của phiếu thuộc mình; người khác thấy hết. */
    static boolean visible(boolean assignedOnly, Set<UUID> related, Set<UUID> mine) {
        if (!assignedOnly) return true;
        for (UUID id : related) if (mine.contains(id)) return true;
        return false;
    }

    /** Trạng thái hiển thị của phiếu gia công theo dòng. */
    static String productionStatus(List<ProductionLineStatus> lines) {
        return !lines.isEmpty() && lines.stream().allMatch(s -> s == ProductionLineStatus.COMPLETED) ? "COMPLETED" : "OPEN";
    }

    // ── Đọc ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public View view(UUID whId) {
        Warehouse dept = dept(whId, null);
        scope.require(SCREEN, "VIEW");
        boolean only = scope.assignedOnly();
        Set<UUID> mine = only ? scope.assignedItemIds() : Set.of();
        Map<UUID, BigDecimal> shared = new LinkedHashMap<>();
        Map<UUID, List<HeldRow>> held = new LinkedHashMap<>();
        Map<UUID, String> codes = new HashMap<>();
        for (Object[] r : (List<Object[]>) em.createNativeQuery(
                "SELECT item_id, reserved_for_request_id, reserved_for_doc_id, SUM(qty_remaining) FROM stock_lot "
                + "WHERE warehouse_id = :w AND qty_remaining > 0 GROUP BY item_id, reserved_for_request_id, reserved_for_doc_id")
                .setParameter("w", dept.getId()).getResultList()) {
            UUID item = (UUID) r[0], pr = (UUID) r[1], doc = (UUID) r[2];
            if (only && !mine.contains(item)) continue;
            BigDecimal q = (BigDecimal) r[3];
            if (pr == null && doc == null) { shared.merge(item, q, BigDecimal::add); continue; }
            String code = pr != null
                    ? codes.computeIfAbsent(pr, k -> productionRequestRepository.findById(k).map(ProductionRequest::getCode).orElse(null))
                    : codes.computeIfAbsent(doc, k -> requestRepository.findById(k).map(InventoryRequest::getCode).orElse(null));
            held.computeIfAbsent(item, k -> new ArrayList<>()).add(new HeldRow(pr, doc, code, q));
        }
        Set<UUID> ids = new LinkedHashSet<>(shared.keySet());
        ids.addAll(held.keySet());
        List<StockRow> rows = new ArrayList<>();
        for (UUID id : ids) {
            Item it = itemRepository.findById(id).orElse(null);
            if (it == null) continue;
            rows.add(new StockRow(id, it.getName(), it.getUnit(), shared.getOrDefault(id, BigDecimal.ZERO), held.getOrDefault(id, List.of())));
        }
        rows.sort(Comparator.comparing(StockRow::name, java.text.Collator.getInstance(java.util.Locale.forLanguageTag("vi"))));
        return new View(Ref.of(dept), dept.getProcessingKind().name(), Ref.of(dept.getProcessingSource()), Ref.of(dept.getProcessingOutput()), rows);
    }

    /** 28/BE-15: phiếu lấy chưa gửi → PICK, đã gửi chờ QL duyệt → APPROVE, còn lại (đã xác nhận / từ chối) → null. */
    static String waitingOf(boolean pendingApproval, boolean submitted) {
        return !pendingApproval ? null : submitted ? "APPROVE" : "PICK";
    }

    /** 28/BE-14: nút của một phiếu lấy NL. {@code ownsAll} = mọi dòng thuộc phần việc của user (NV Xử lý không gửi thay phần của người khác). */
    static List<String> pickActions(boolean pendingApproval, boolean submitted, boolean canPick, boolean canApprove, boolean ownsAll) {
        List<String> out = new ArrayList<>();
        if (!pendingApproval) return out;
        if (!submitted && canPick && ownsAll) out.add("SUBMIT");
        if (submitted && canApprove) { out.add("APPROVE"); out.add("SEND_BACK"); }
        return out;
    }

    /** Ghi chú QL trả lại gần nhất: {@code sendBack} nối "QL trả lại: …" vào cuối ghi chú, các lần cách nhau " | ". */
    static String lastSendBack(String note) {
        if (note == null) return null;
        int i = note.lastIndexOf("QL trả lại: ");
        if (i < 0) return null;
        String s = note.substring(i + "QL trả lại: ".length());
        int j = s.indexOf(" | ");
        return (j < 0 ? s : s.substring(0, j)).trim();
    }

    static boolean waitingMatches(String waiting, int pendingPick, int pendingApprove) {
        return waiting == null || waiting.isBlank() || ("PICK".equals(waiting) ? pendingPick > 0 : pendingApprove > 0);
    }

    private static void checkWaiting(String waiting) {
        if (waiting != null && !waiting.isBlank() && !"PICK".equals(waiting) && !"APPROVE".equals(waiting)) {
            throw new IllegalStateException("Bộ lọc chờ lấy / chờ duyệt không hợp lệ");
        }
    }

    /** Gia công: phiếu SX của bộ phận. Đóng gói: phiếu REPACK (BE-6). {@code waiting} = PICK | APPROVE (28/BE-15). */
    @Transactional(readOnly = true)
    public Page<DocRow> docs(UUID whId, String status, String waiting, LocalDate from, LocalDate to, int page, int size) {
        Warehouse dept = dept(whId, null);
        scope.require(SCREEN, "VIEW");
        checkWaiting(waiting);
        if (dept.getProcessingKind() == ProcessingKind.PACKING) {
            List<DocRow> all = repack.getObject().docs(dept, status, waiting, from, to);
            int p = Math.max(page, 0), s = Math.min(Math.max(size, 1), 100);
            int fromIdx = Math.min(p * s, all.size());
            return new PageImpl<>(all.subList(fromIdx, Math.min(fromIdx + s, all.size())), PageRequest.of(p, s), all.size());
        }
        LocalDate t = to != null ? to : WipDocs.today();
        LocalDate f = from != null ? from : t.minusDays(30);
        boolean only = scope.assignedOnly();
        Set<UUID> mine = only ? scope.assignedItemIds() : Set.of();
        List<ProductionRequest> prs = new ArrayList<>();
        for (ProductionRequest pr : productionRequestRepository.findByProcessingWarehouseIdAndProductionDateBetweenOrderByProductionDateDescCreatedAtDesc(
                dept.getId(), f, t)) {
            if (pr.getStatus() != EntityStatus.ACTIVE) continue;
            if (only) {
                Set<UUID> related = new HashSet<>(needs.forRequest(pr, false).keySet());
                pr.getLines().forEach(l -> related.add(l.getProduct().getId()));
                if (!visible(true, related, mine)) continue;
            }
            String st = productionStatus(pr.getLines().stream().map(ProductionRequestLine::getLineStatus).toList());
            if (status != null && !status.isBlank() && !status.equals(st)) continue;
            prs.add(pr);
        }
        // 28/BE-15: đếm phiếu lấy chờ lấy / chờ duyệt, một query cho cả danh sách
        Map<UUID, int[]> counts = new HashMap<>();
        if (!prs.isEmpty()) {
            for (InventoryRequest e : requestRepository.findByProductionRequestIdInAndRequestType(
                    prs.stream().map(ProductionRequest::getId).toList(), InventoryRequestType.PICK)) {
                String w = waitingOf(e.getApprovalStatus() == ApprovalStatus.PENDING_APPROVAL, e.getPickSubmittedAt() != null);
                if (w == null) continue;
                if (only && e.getLines().stream().noneMatch(l -> mine.contains(l.getItem().getId()))) continue;
                counts.computeIfAbsent(e.getProductionRequest().getId(), k -> new int[2])["PICK".equals(w) ? 0 : 1]++;
            }
        }
        Map<String, String> names = userNames.of(prs.stream().map(ProductionRequest::getCreatedBy).toList());
        List<DocRow> all = new ArrayList<>();
        for (ProductionRequest pr : prs) {
            int[] c = counts.getOrDefault(pr.getId(), new int[2]);
            if (!waitingMatches(waiting, c[0], c[1])) continue;
            String st = productionStatus(pr.getLines().stream().map(ProductionRequestLine::getLineStatus).toList());
            all.add(new DocRow(pr.getId(), pr.getCode(), st, pr.getCreatedAt(), pr.getCreatedBy(), names.get(pr.getCreatedBy()),
                    pr.getLines().size(), c[0], c[1]));
        }
        int p = Math.max(page, 0), s = Math.min(Math.max(size, 1), 100);
        int fromIdx = Math.min(p * s, all.size());
        return new PageImpl<>(all.subList(fromIdx, Math.min(fromIdx + s, all.size())), PageRequest.of(p, s), all.size());
    }

    /**
     * 28/BE-14: phiếu gia công kèm các phiếu lấy NL của nó (màn Bộ phận). Cần PROCESSING:VIEW + được gán kho bộ phận; NV Xử lý chỉ
     * thấy khi hàng đầu ra hoặc một NL thuộc mình, và chỉ thấy dòng NL của mình (28/D31).
     */
    @Transactional(readOnly = true)
    public ProductionDetail productionDetail(UUID prId) {
        scope.assertKhoTong();
        scope.require(SCREEN, "VIEW");
        ProductionRequest pr = productionRequestRepository.findById(prId).orElseThrow(() -> new ResourceNotFoundException("ProductionRequest", prId));
        Warehouse dept = pr.getProcessingWarehouse();
        if (dept == null || pr.getStatus() != EntityStatus.ACTIVE) throw new IllegalStateException("Đây không phải phiếu của bộ phận gia công");
        scope.assertWarehouse(dept);
        boolean only = scope.assignedOnly();
        Set<UUID> mine = only ? scope.assignedItemIds() : Set.of();
        if (only) {
            Set<UUID> related = new HashSet<>(needs.forRequest(pr, false).keySet());
            pr.getLines().forEach(l -> related.add(l.getProduct().getId()));
            if (!visible(true, related, mine)) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "Phiếu này không thuộc phần việc của bạn");
            }
        }
        List<InventoryRequest> picks = requestRepository.findByProductionRequestIdAndRequestType(prId, InventoryRequestType.PICK).stream()
                .sorted(Comparator.comparing(InventoryRequest::getCreatedAt)).toList();
        Set<String> actors = new HashSet<>();
        actors.add(pr.getCreatedBy());
        picks.forEach(e -> actors.add(e.getCreatedBy()));
        Map<String, String> names = userNames.of(actors);
        boolean seeCost = scope.canSeeCost(), canPick = scope.can(SCREEN, "PICK"), canApprove = scope.can(SCREEN, "APPROVE_PICK");
        List<com.bakery.api.production.dto.ProductionPoolDto.Doc> docsOut = new ArrayList<>();
        for (InventoryRequest e : picks) {
            List<InventoryRequestLine> vis = only ? e.getLines().stream().filter(l -> mine.contains(l.getItem().getId())).toList() : e.getLines();
            if (only && vis.isEmpty()) continue;
            boolean pending = e.getApprovalStatus() == ApprovalStatus.PENDING_APPROVAL;
            docsOut.add(com.bakery.api.production.dto.ProductionPoolDto.Doc.from(e, vis, seeCost, scope.canSeeStockOf(e.getSourceWarehouse()))
                    .withExtras(names.get(e.getCreatedBy()), lastSendBack(e.getNote()),
                            pickActions(pending, e.getPickSubmittedAt() != null, canPick, canApprove, vis.size() == e.getLines().size())));
        }
        List<ProdLineRow> lines = pr.getLines().stream().map(l -> new ProdLineRow(l.getId(), l.getProduct().getId(), l.getProduct().getCode(),
                l.getProduct().getName(), l.getProduct().getUnit(), l.getPlannedQty(), l.getQtyProduced(), l.getLineStatus().name())).toList();
        boolean open = pr.getLines().stream().anyMatch(l -> l.getLineStatus() != ProductionLineStatus.COMPLETED);
        List<String> actions = scope.can(SCREEN, "COMPLETE") && open ? List.of("COMPLETE") : List.of();
        return new ProductionDetail(pr.getId(), pr.getCode(), productionStatus(pr.getLines().stream().map(ProductionRequestLine::getLineStatus).toList()),
                pr.getProductionDate(), pr.getNote(), Ref.of(dept), pr.getCreatedBy(), names.get(pr.getCreatedBy()), pr.getCreatedAt(), lines, docsOut, actions);
    }

    // ── Tạo phiếu gia công ───────────────────────────────────────────────────

    /** Phiếu SX SEMI đã duyệt ngay + phiếu lấy NL từ kho nguồn của bộ phận, lô giữ cho phiếu. */
    @Transactional
    public CreatedProduction createProduction(UUID whId, ProductionBody req) {
        Warehouse dept = dept(whId, ProcessingKind.PROCESSING);
        scope.require(SCREEN, "CREATE");
        if (req == null || req.lines() == null || req.lines().isEmpty()) throw new IllegalStateException("Chưa chọn hàng gia công nào");
        LocalDate date = req.productionDate() != null ? req.productionDate() : WipDocs.today();
        ProductionRequest pr = new ProductionRequest();
        pr.setProductionType(ProductionType.SEMI);
        pr.setProductionDate(date);
        pr.setNote(req.note());
        pr.setProcessingWarehouse(dept);
        pr.setApprovalStatus(ApprovalStatus.APPROVED);   // tạo ra là đã duyệt (§11 mục 9)
        pr.setApprovedAt(java.time.Instant.now());
        pr.setApprovedBy(actorResolver.currentUserId());
        String prefix = "PR-" + date.format(DATE_FMT) + "-";
        pr.setCode(prefix + (productionRequestRepository.countByCodeStartingWith(prefix) + 1));
        Set<UUID> seen = new HashSet<>();
        int i = 0;
        for (ProdLine l : req.lines()) {
            if (l == null || l.itemId() == null) throw new IllegalStateException("Mỗi dòng phải chọn hàng gia công");
            Item item = itemRepository.findById(l.itemId()).orElseThrow(() -> new ResourceNotFoundException("Item", l.itemId()));
            if (!seen.add(item.getId())) throw new IllegalStateException(item.getName() + ": bị trùng dòng");
            ProductionRequestLine line = new ProductionRequestLine();
            line.setProductionRequest(pr);
            line.setProduct(item);
            line.setPlannedQty(l.plannedQty() == null ? BigDecimal.ZERO : l.plannedQty());
            line.setSortOrder(++i);
            boolean semi = Hibernate.unproxy(item) instanceof SemiProduct;
            String m = productionLineBlocker(item.getName(), semi, semi && needs.recipeOf(line, ProductionType.SEMI) != null, l.plannedQty());
            if (m != null) throw new IllegalStateException(m);
            pr.getLines().add(line);
        }
        ProductionRequest saved = productionRequestRepository.save(pr);
        var created = pickService.generateForRequest(saved);
        List<CreatedPick> picks = created.created();
        return new CreatedProduction(saved.getId(), saved.getCode(), picks);
    }

    // ── Trả / đổi NL về kho nguồn ────────────────────────────────────────────

    /** Phiếu RETURN từ bộ phận về kho nguồn, thi hành ngay; lý do bắt buộc. */
    @Transactional
    public CreatedReturn returnMaterial(UUID whId, ReturnBody req) {
        Warehouse dept = dept(whId, null);
        scope.require(SCREEN, "PICK");
        if (req == null || req.lines() == null || req.lines().isEmpty()) throw new IllegalStateException("Chưa chọn nguyên liệu nào để trả");
        Warehouse source = dept.getProcessingSource();
        Set<String> reasons = codeValueRepository.findByGroupKeyAndStatusOrderBySortOrderAsc("MATERIAL_RETURN_REASON", EntityStatus.ACTIVE)
                .stream().map(c -> c.getCode()).collect(Collectors.toSet());
        // kiểm hết dòng trước khi ghi
        Map<UUID, Item> items = new LinkedHashMap<>();
        for (ReturnLine l : req.lines()) {
            if (l == null || l.itemId() == null) throw new IllegalStateException("Mỗi dòng phải chọn nguyên liệu");
            Item item = itemRepository.findById(l.itemId()).orElseThrow(() -> new ResourceNotFoundException("Item", l.itemId()));
            String m = returnLineBlocker(item.getName(), l.qty(), l.reasonCode(), l.note(), reasons);
            if (m != null) throw new IllegalStateException(m);
            if (l.heldForRequestId() != null) {
                ProductionRequest pr = productionRequestRepository.findById(l.heldForRequestId())
                        .orElseThrow(() -> new ResourceNotFoundException("ProductionRequest", l.heldForRequestId()));
                if (pr.getProcessingWarehouse() == null || !pr.getProcessingWarehouse().getId().equals(dept.getId())) {
                    throw new IllegalStateException("Phiếu " + pr.getCode() + " không thuộc bộ phận này");
                }
            }
            items.put(item.getId(), item);
        }
        pickService.requireOwnItems(new ArrayList<>(items.values()));   // NL không thuộc mình → 403
        InventoryRequest rt = requestRepository.save(docs.newDoc(InventoryRequestType.RETURN, WipDocs.today(), dept, source, null, null, null, null));
        for (ReturnLine l : req.lines()) {
            Item item = items.get(l.itemId());
            InventoryRequestLine line = docs.addLine(rt, item, l.qty());
            line.setReceivedQty(l.qty());
            line.setReasonCode(l.reasonCode());
            line.setNote(l.note());
            BigDecimal left = stockTransfer.move(item, l.qty(), dept, source, l.heldForRequestId(), null, WipDocs.today(), WipDocs.REF_TYPE, rt.getId(),
                    "Trả NL về kho nguồn, phiếu " + rt.getCode(), "Nhận NL trả từ bộ phận, phiếu " + rt.getCode());
            if (left.signum() > 0) {
                throw new IllegalStateException(item.getName() + ": bộ phận chỉ còn " + WipDocs.plain(l.qty().subtract(left)) + " " + item.getUnit());
            }
        }
        requestRepository.save(rt);
        return new CreatedReturn(rt.getId(), rt.getCode());
    }

    // ── Hỗ trợ ───────────────────────────────────────────────────────────────

    /** Kho bộ phận (đúng loại nếu cần) mà user được gán; Admin bỏ qua. */
    Warehouse dept(UUID whId, ProcessingKind kind) {
        scope.assertKhoTong();
        Warehouse w = warehouseRepository.findById(whId).orElseThrow(() -> new ResourceNotFoundException("Warehouse", whId));
        if (w.getProcessingKind() == null || (kind != null && w.getProcessingKind() != kind)) {
            throw new IllegalStateException(kind == ProcessingKind.PROCESSING ? "Đây không phải Bộ phận Gia công" : "Đây không phải kho bộ phận");
        }
        scope.assertWarehouse(w);
        return w;
    }
}
