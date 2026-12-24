package com.bakery.api.inventory.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 28/BE-4: máy trạng thái thuần của phiếu trả NCC (thiết kế §7.2). Nhóm DEFECT sau duyệt cấp 2 vào HOLDING rồi RETURNED;
 * nhóm WRONG_BRAND sau duyệt cấp 2 vào RECORDED (không động tồn). Bước hợp lệ do trạng thái quyết định, không do người bấm.
 */
public final class SupplierReturnFlow {

    private SupplierReturnFlow() {}

    public static final String PENDING_MANAGER = "PENDING_MANAGER", PENDING_ADMIN = "PENDING_ADMIN", HOLDING = "HOLDING",
            RETURNED = "RETURNED", RECORDED = "RECORDED", REJECTED = "REJECTED";
    public static final String DEFECT = "DEFECT", WRONG_BRAND = "WRONG_BRAND";

    public enum Step { APPROVE, REJECT, RESUBMIT, HANDOVER }

    static final Map<String, String> LABELS = Map.of(
            PENDING_MANAGER, "Chờ QL duyệt", PENDING_ADMIN, "Chờ Admin duyệt", HOLDING, "Hàng chờ trả",
            RETURNED, "Đã trả NCC", RECORDED, "Đã ghi nhận", REJECTED, "Bị từ chối");

    public static String label(String status) { return LABELS.getOrDefault(status, status); }

    public static boolean validGroup(String group) { return DEFECT.equals(group) || WRONG_BRAND.equals(group); }

    private static boolean pending(String s) { return PENDING_MANAGER.equals(s) || PENDING_ADMIN.equals(s); }

    /** Trạng thái kế tiếp; sai trạng thái → IllegalStateException (422). */
    public static String next(String status, String group, Step step, String rejectedStep) {
        String to = switch (step) {
            case APPROVE -> PENDING_MANAGER.equals(status) ? PENDING_ADMIN
                    : PENDING_ADMIN.equals(status) ? (DEFECT.equals(group) ? HOLDING : RECORDED) : null;
            case REJECT -> pending(status) ? REJECTED : null;
            case RESUBMIT -> REJECTED.equals(status) && pending(rejectedStep) ? rejectedStep : null;
            case HANDOVER -> HOLDING.equals(status) ? RETURNED : null;
        };
        if (to == null) throw new IllegalStateException("Phiếu đang ở trạng thái \"" + label(status) + "\", không thực hiện được thao tác này");
        return to;
    }

    /** Thao tác (màn SUPPLIER_RETURNS, trừ RESUBMIT là PURCHASE_FLOW:EDIT_LOCKED) người bấm phải có ở trạng thái này. */
    public static String permissionFor(String status, String group, Step step) {
        next(status, group, step, REJECTED.equals(status) ? PENDING_MANAGER : null);   // kiểm trạng thái trước
        return switch (step) {
            case APPROVE, REJECT -> PENDING_MANAGER.equals(status) ? "APPROVE_MANAGER" : "APPROVE_ADMIN";
            case RESUBMIT -> "EDIT_LOCKED";
            case HANDOVER -> "HANDOVER";
        };
    }

    /** Nút FE được hiện. {@code can} nhận "SCREEN:ACTION" (vd "SUPPLIER_RETURNS:CREATE"). */
    /** D52: bước chờ QL chỉ người có quyền trên vai trò duyệt được, Admin không duyệt thay. Null = bước thường. */
    public static String roleOnlyApprover(String status) { return PENDING_MANAGER.equals(status) ? "QL Kho Tổng" : null; }

    public static List<String> allowedActions(String status, String group, Predicate<String> can, Predicate<String> canByRole) {
        List<String> out = new ArrayList<>();
        if (PENDING_MANAGER.equals(status) && can.test("SUPPLIER_RETURNS:CREATE")) out.add("EDIT");
        if (REJECTED.equals(status) && can.test("PURCHASE_FLOW:EDIT_LOCKED")) { out.add("EDIT"); out.add("RESUBMIT"); }
        if (PENDING_MANAGER.equals(status) && canByRole.test("SUPPLIER_RETURNS:APPROVE_MANAGER")) { out.add("APPROVE"); out.add("REJECT"); }
        if (PENDING_ADMIN.equals(status) && can.test("SUPPLIER_RETURNS:APPROVE_ADMIN")) { out.add("APPROVE"); out.add("REJECT"); }
        if (HOLDING.equals(status) && can.test("SUPPLIER_RETURNS:HANDOVER")) out.add("HANDOVER");
        if (RECORDED.equals(status) && WRONG_BRAND.equals(group) && can.test("PURCHASE_FLOW:PRICE")) out.add("AMOUNT");
        return out;
    }

    /** Còn trả được = nhận − đã trả (phiếu trả không bị từ chối); không âm. */
    public static BigDecimal returnable(BigDecimal received, BigDecimal returned) {
        return (received == null ? BigDecimal.ZERO : received).subtract(returned == null ? BigDecimal.ZERO : returned).max(BigDecimal.ZERO);
    }

    /** Tiền một lô đã trả = số × giá lô, làm tròn 2 số lẻ. */
    public static BigDecimal lotAmount(BigDecimal qty, BigDecimal unitCost) {
        return qty.multiply(unitCost == null ? BigDecimal.ZERO : unitCost).setScale(2, RoundingMode.HALF_UP);
    }
}
