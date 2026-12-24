package com.bakery.api.master.service;

import java.util.Comparator;
import java.util.List;

import com.bakery.api.master.entity.ProcessingKind;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.api.master.entity.WarehouseRole;
import com.bakery.api.master.repository.WarehouseRepository;
import com.bakery.framework.entity.EntityStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 22: nơi duy nhất trả lời "kho nào làm việc X". Mọi luồng hỏi ở đây; không đoạn code nào được so mã hay loại kho.
 * Đọc DB mỗi lần gọi (không cache) để Admin đổi cấu hình có hiệu lực ngay.
 */
@Component
@RequiredArgsConstructor
public class WarehouseRoles {

    static final Comparator<Warehouse> ORDER =
            Comparator.comparingInt(Warehouse::getSortOrder).thenComparing(Warehouse::getCode);

    private final WarehouseRepository repository;

    /** Kho bán hàng (đúng một kho). */
    public Warehouse salesPoint() { return single(WarehouseRole.SALES_POINT, "bán hàng"); }

    /** Kho bánh chờ giao (đúng một kho). */
    public Warehouse deliveryHold() { return single(WarehouseRole.DELIVERY_HOLD, "bánh chờ giao"); }

    /** 24: kho bảng tạm của cửa hàng chứa kho Bánh chờ giao (B chỉ chạy cho cửa hàng đó). */
    public Warehouse workInProgress() {
        Warehouse hold = deliveryHold();
        if (hold.getStore() != null) {
            for (Warehouse w : withRole(WarehouseRole.WORK_IN_PROGRESS)) {
                if (w.getStore() != null && w.getStore().getId().equals(hold.getStore().getId())) return w;
            }
        }
        throw new IllegalStateException("Chưa cấu hình kho bảng tạm");
    }

    /** 28: kho giữ NL của phiếu SX: Bộ phận Gia công nếu là phiếu gia công, không thì kho bảng tạm của bếp (24). */
    public Warehouse wipFor(com.bakery.api.production.entity.ProductionRequest pr) {
        return pr != null && pr.getProcessingWarehouse() != null ? pr.getProcessingWarehouse() : workInProgress();
    }

    /** 28: kho nhận này đi luồng nhập nhiều cấp? */
    public boolean purchaseWorkflow(Warehouse w) { return has(w, WarehouseRole.PURCHASE_WORKFLOW); }

    /** 28: các kho bộ phận loại {@code kind} (PROCESSING | PACKING), xếp theo thứ tự rồi mã. */
    public List<Warehouse> processing(ProcessingKind kind) {
        return withRole(kind == ProcessingKind.PROCESSING ? WarehouseRole.PROCESSING : WarehouseRole.PACKING);
    }

    /** 28: kho Hàng chờ trả (đúng một kho). */
    public Warehouse returnHold() { return single(WarehouseRole.RETURN_HOLD, "hàng chờ trả"); }

    /** 28: cụm Kho Tổng = các kho cùng nhóm với kho nhập nhiều cấp đầu tiên; rỗng nếu chưa có kho nhập nhiều cấp. */
    public List<Warehouse> khoTongGroup() { return khoTongGroup(active()); }

    /** Kho đang dùng có việc {@code r}, xếp theo thứ tự rồi mã. */
    public List<Warehouse> withRole(WarehouseRole r) {
        return filter(active(), r);
    }

    public boolean has(Warehouse w, WarehouseRole r) {
        return w != null && w.has(r);
    }

    /** Nhóm 1 (§5.2): lấy NL cho sản xuất và không nhận NCC (Phòng Bánh Mì, Phòng Lạnh). */
    public List<Warehouse> productionPrimary() { return primary(active()); }

    /** Nhóm 2 (§5.2): lấy NL cho sản xuất và nhận NCC (Kho Chính); chỉ dùng khi nhóm 1 thiếu. */
    public List<Warehouse> productionFallback() { return fallback(active()); }

    // ── Hàm thuần (không cần Spring/DB) cho unit test ───────────────────────

    /** Hàm thuần của {@link #khoTongGroup()}; kho nhập nhiều cấp không thuộc nhóm nào thì cụm chỉ gồm chính nó. */
    public static List<Warehouse> khoTongGroup(List<Warehouse> all) {
        List<Warehouse> pw = filter(all, WarehouseRole.PURCHASE_WORKFLOW);
        if (pw.isEmpty()) return List.of();
        Warehouse first = pw.get(0);
        if (first.getStore() == null) return List.of(first);
        return all.stream().filter(w -> !w.isExternal() && w.getStore() != null
                && w.getStore().getId().equals(first.getStore().getId())).sorted(ORDER).toList();
    }

    static List<Warehouse> filter(List<Warehouse> all, WarehouseRole r) {
        return all.stream().filter(w -> !w.isExternal() && w.has(r)).sorted(ORDER).toList();
    }

    static List<Warehouse> primary(List<Warehouse> all) {
        return filter(all, WarehouseRole.PRODUCTION_SOURCE).stream().filter(w -> !w.isCanReceivePurchase()).toList();
    }

    static List<Warehouse> fallback(List<Warehouse> all) {
        return filter(all, WarehouseRole.PRODUCTION_SOURCE).stream().filter(Warehouse::isCanReceivePurchase).toList();
    }

    private List<Warehouse> active() {
        return repository.findAllByStatus(EntityStatus.ACTIVE);
    }

    private Warehouse single(WarehouseRole r, String label) {
        return withRole(r).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Chưa cấu hình kho " + label));
    }
}
