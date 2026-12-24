package com.bakery.api.inventory.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 28/BE-3: máy trạng thái thuần của phiếu nhập nhiều cấp (thiết kế §6.1). Không Spring, không DB.
 * Admin vẫn đi đúng thứ tự: trạng thái phiếu quyết định bước tiếp theo, quyền chỉ quyết định ai bấm.
 */
public final class PurchaseFlow {

    private PurchaseFlow() {}

    public static final String PENDING_MANAGER = "PENDING_MANAGER", PENDING_ADMIN = "PENDING_ADMIN",
            PENDING_ACCOUNTING = "PENDING_ACCOUNTING", LOCKED = "LOCKED", SENT = "SENT", READY = "READY", SHORT = "SHORT",
            COMPLETED = "COMPLETED", CANCELLED = "CANCELLED", REJECTED = "REJECTED";

    private static final Set<String> PENDING = Set.of(PENDING_MANAGER, PENDING_ADMIN, PENDING_ACCOUNTING);

    public enum Step { APPROVE, REJECT, RESUBMIT, SEND, RECEIVE_FULL, RECEIVE_SHORT, CANCEL, SETTLE }

    static final Map<String, String> LABELS = Map.of(
            PENDING_MANAGER, "Chờ QL duyệt", PENDING_ADMIN, "Chờ Admin duyệt", PENDING_ACCOUNTING, "Chờ Kế toán",
            LOCKED, "Đã khóa", SENT, "Đang xử lý", READY, "Chờ vận chuyển", SHORT, "Giao thiếu",
            COMPLETED, "Hoàn thành", CANCELLED, "Đã hủy", REJECTED, "Bị từ chối");

    public static String label(String status) { return LABELS.getOrDefault(status, status); }

    /** Trạng thái kế tiếp; không hợp lệ → IllegalStateException (422). {@code rejectedStep} chỉ cần với RESUBMIT. */
    public static String next(String status, Step step, String rejectedStep) {
        String to = switch (step) {
            case APPROVE -> switch (status) {
                case PENDING_MANAGER -> PENDING_ADMIN;
                case PENDING_ADMIN -> PENDING_ACCOUNTING;
                case PENDING_ACCOUNTING -> LOCKED;
                default -> null;
            };
            case REJECT -> PENDING.contains(status) ? REJECTED : null;
            case RESUBMIT -> REJECTED.equals(status) && rejectedStep != null && PENDING.contains(rejectedStep) ? rejectedStep : null;
            case SEND -> switch (status) { case LOCKED -> SENT; case SENT -> READY; default -> null; };
            case RECEIVE_FULL -> READY.equals(status) ? COMPLETED : null;
            case RECEIVE_SHORT -> READY.equals(status) ? SHORT : null;
            case CANCEL -> READY.equals(status) ? CANCELLED : null;
            case SETTLE -> SHORT.equals(status) ? COMPLETED : null;
        };
        if (to == null) throw new IllegalStateException("Phiếu đang ở trạng thái \"" + label(status) + "\", không thực hiện được thao tác này");
        return to;
    }

    /** Thao tác của màn PURCHASE_FLOW mà người bấm phải có ở trạng thái này (kiểm trạng thái hợp lệ trước). */
    public static String permissionFor(String status, Step step) {
        next(status, step, REJECTED.equals(status) ? PENDING_MANAGER : null);   // chỉ để ném lỗi trạng thái
        return switch (step) {
            case APPROVE, REJECT -> switch (status) {
                case PENDING_MANAGER -> "APPROVE_MANAGER";
                case PENDING_ADMIN -> "APPROVE_ADMIN";
                default -> "ACCOUNTING";
            };
            case RESUBMIT -> "EDIT_LOCKED";
            case SEND -> "SEND";
            case RECEIVE_FULL, RECEIVE_SHORT -> "RECEIVE";
            case CANCEL, SETTLE -> "SETTLE";
        };
    }

    /**
     * D52: bước chỉ người có quyền trên VAI TRÒ mới duyệt / từ chối, Admin không duyệt thay. Trả tên người duyệt bước đó,
     * null = bước thường (Admin bấm được như mọi quyền khác).
     */
    public static String roleOnlyApprover(String status) {
        return PENDING_MANAGER.equals(status) ? "QL Kho Tổng" : PENDING_ACCOUNTING.equals(status) ? "Kế toán" : null;
    }

    /** Nút FE được hiện (thiết kế §6.1): theo trạng thái + quyền; {@code refillable} = còn phần thiếu và là phiếu gốc. */
    public static List<String> allowedActions(String status, Predicate<String> can, Predicate<String> canByRole,
                                              boolean refillable, boolean unpaid, boolean seePrice) {
        List<String> out = new ArrayList<>();
        if (status == null) return out;
        boolean pending = PENDING.contains(status);
        String stepPerm = switch (status) { case PENDING_MANAGER -> "APPROVE_MANAGER"; case PENDING_ADMIN -> "APPROVE_ADMIN"; default -> "ACCOUNTING"; };
        // D56: ở Chờ QL duyệt, người tạo (CREATE) hoặc QL (APPROVE_MANAGER) sửa được
        if (pending && (status.equals(PENDING_MANAGER) ? can.test("CREATE") || can.test("APPROVE_MANAGER") : can.test(stepPerm))) out.add("EDIT");
        if (REJECTED.equals(status) && can.test("EDIT_LOCKED")) { out.add("EDIT"); out.add("RESUBMIT"); }
        // D52: bước QL / Kế toán xét quyền trên vai trò (Admin không có nút duyệt ở đó)
        if (pending && (roleOnlyApprover(status) != null ? canByRole : can).test(stepPerm)) { out.add("APPROVE"); out.add("REJECT"); }
        if (LOCKED.equals(status) && can.test("SEND")) out.add("SEND");
        if (SENT.equals(status) && can.test("SEND")) out.add("READY");
        if (READY.equals(status) && can.test("RECEIVE")) out.add("RECEIVE");
        if (READY.equals(status) && can.test("SETTLE")) out.add("CANCEL");
        if (SHORT.equals(status) && can.test("SETTLE")) out.add("SETTLE");
        if (SHORT.equals(status) && refillable && can.test("REFILL")) out.add("REFILL");
        if (Set.of(LOCKED, SENT, READY).contains(status) && can.test("EDIT_LOCKED")) out.add("EDIT_LOCKED");
        if (COMPLETED.equals(status) && unpaid && can.test("PAY")) out.add("PAY");
        if (Set.of(LOCKED, SENT, READY, SHORT, COMPLETED).contains(status) && seePrice) out.add("PRINT");
        return out;
    }

    /**
     * 28/BE-14 (D53): tên các dòng có mặt hàng KHÔNG thuộc NCC của phiếu (giữ thứ tự dòng, bỏ trùng). {@code lines} = id → tên
     * mặt hàng; {@code belong} = id mặt hàng thuộc NCC theo định nghĩa 12/BE-1 ({@code ItemLookupRepository.findIdsBySupplier}).
     */
    public static List<String> outsiders(Set<java.util.UUID> belong, Map<java.util.UUID, String> lines) {
        List<String> out = new ArrayList<>();
        lines.forEach((id, name) -> { if (!belong.contains(id) && !out.contains(name)) out.add(name); });
        return out;
    }

    /** Câu 422 cho dòng ngoài NCC; {@code change} = đang đổi NCC của phiếu có sẵn (liệt kê cả danh sách), không thì từng dòng. */
    public static String supplierBlocker(String supplierName, List<String> outsiders, boolean change) {
        if (outsiders.isEmpty()) return null;
        if (change) return "Không đổi sang NCC " + supplierName + " được vì các dòng sau không thuộc NCC này: " + String.join(", ", outsiders);
        return outsiders.stream().map(n -> n + ": không thuộc NCC " + supplierName).collect(java.util.stream.Collectors.joining("; "));
    }

    /** Phần còn thiếu theo mặt hàng = đặt − Σ nhận của phiếu gốc và các phiếu bù không hủy; không âm. */
    public static <K> Map<K, BigDecimal> shortage(Map<K, BigDecimal> ordered, List<Map<K, BigDecimal>> receivedPerDoc) {
        Map<K, BigDecimal> out = new HashMap<>();
        ordered.forEach((item, qty) -> {
            BigDecimal got = BigDecimal.ZERO;
            for (Map<K, BigDecimal> r : receivedPerDoc) got = got.add(r.getOrDefault(item, BigDecimal.ZERO));
            out.put(item, qty.subtract(got).max(BigDecimal.ZERO));
        });
        return out;
    }

    public static boolean allZero(Map<?, BigDecimal> m) { return m.values().stream().allMatch(v -> v.signum() == 0); }

    /** Nhận một phiếu: đủ mọi dòng (nhận ≥ đặt) → COMPLETED, còn dòng thiếu → SHORT. */
    public static Step receiveStep(List<BigDecimal> ordered, List<BigDecimal> received) {
        for (int i = 0; i < ordered.size(); i++) if (received.get(i).compareTo(ordered.get(i)) < 0) return Step.RECEIVE_SHORT;
        return Step.RECEIVE_FULL;
    }
}
