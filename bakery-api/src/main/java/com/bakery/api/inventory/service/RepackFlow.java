package com.bakery.api.inventory.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 28/BE-6: quy tắc thuần của phiếu đóng gói (thiết kế §9): số bao đích, giá bình quân, hao hụt, trạng thái.
 * Bước hợp lệ do trạng thái phiếu quyết định, không do người bấm.
 */
public final class RepackFlow {

    private RepackFlow() {}

    public static final String PENDING_PICK = "PENDING_PICK", PICKED = "PICKED", COMPLETED = "COMPLETED", CANCELLED = "CANCELLED";

    static final Map<String, String> LABELS = Map.of(PENDING_PICK, "Chờ lấy hàng", PICKED, "Đang đóng gói",
            COMPLETED, "Hoàn thành", CANCELLED, "Đã hủy");

    public static String label(String status) { return LABELS.getOrDefault(status, status); }

    /** Một lô đã lấy cho phiếu. */
    public record LotPart(BigDecimal qty, BigDecimal unitCost, LocalDate expiry, Object supplierKey) {}

    /** Kết quả gộp các lô của một dòng: tổng kg, giá bình quân theo kg, hạn sớm nhất, NCC chung (null nếu lẫn). */
    public record Pooled(BigDecimal qty, BigDecimal avgCost, LocalDate earliestExpiry, Object commonSupplier) {}

    /** Số bao đích = số bao nguồn × quy đổi nguồn ÷ quy đổi đích, làm tròn xuống. */
    public static BigDecimal plannedPacks(BigDecimal sourcePacks, BigDecimal sourcePerPack, BigDecimal targetPerPack) {
        return sourcePacks.multiply(sourcePerPack).divide(targetPerPack, 0, RoundingMode.DOWN);
    }

    /** Giá vốn theo kg giữ nguyên: bình quân gia quyền theo số lượng các lô đã trừ. */
    public static Pooled pool(List<LotPart> lots) {
        BigDecimal qty = BigDecimal.ZERO, value = BigDecimal.ZERO;
        LocalDate earliest = null;
        Object supplier = null;
        boolean first = true, mixed = false;
        for (LotPart l : lots) {
            qty = qty.add(l.qty());
            value = value.add(l.qty().multiply(l.unitCost() == null ? BigDecimal.ZERO : l.unitCost()));
            if (l.expiry() != null && (earliest == null || l.expiry().isBefore(earliest))) earliest = l.expiry();
            if (first) { supplier = l.supplierKey(); first = false; }
            else if (!java.util.Objects.equals(supplier, l.supplierKey())) mixed = true;
        }
        BigDecimal avg = qty.signum() == 0 ? BigDecimal.ZERO : value.divide(qty, 4, RoundingMode.HALF_UP);
        return new Pooled(qty, avg, earliest, mixed ? null : supplier);
    }

    /** Hao hụt (kg) = đã lấy − làm ra; làm ra vượt đã lấy → lỗi. */
    public static BigDecimal loss(String itemName, BigDecimal takenQty, BigDecimal madeQty) {
        if (madeQty.compareTo(takenQty) > 0) throw new IllegalStateException(itemName + ": Số làm ra vượt số đã lấy");
        return takenQty.subtract(madeQty);
    }

    /**
     * 28/BE-19: số kg còn tạo được của một quy cách nguồn = tồn chưa giữ − số bao các phiếu khác đang chờ lấy × kg/bao; không âm.
     * Phiếu đã lấy hàng không tính thêm vì tồn chưa giữ đã giảm rồi.
     */
    public static BigDecimal creatableQty(BigDecimal freeQty, BigDecimal waitingPacks, BigDecimal perPack) {
        return freeQty.subtract(waitingPacks.multiply(perPack)).max(BigDecimal.ZERO);
    }

    /** Vế báo thêm vào câu thiếu tồn: " (đang chờ lấy 30)"; không có phiếu chờ thì rỗng. */
    public static String waitingSuffix(BigDecimal waitingPacks) {
        return waitingPacks.signum() > 0 ? " (đang chờ lấy " + waitingPacks.stripTrailingZeros().toPlainString() + ")" : "";
    }

    /** Tiền hao hụt = kg hao hụt × giá bình quân theo kg. */
    public static BigDecimal lossAmount(BigDecimal lossQty, BigDecimal avgCost) {
        return lossQty.multiply(avgCost).setScale(2, RoundingMode.HALF_UP);
    }

    /** Hành động còn làm được của phiếu theo trạng thái và quyền; {@code can} nhận mã hành động của màn PROCESSING. */
    public static List<String> allowedActions(String status, Predicate<String> can) {
        List<String> out = new ArrayList<>();
        if (PENDING_PICK.equals(status)) {
            if (can.test("PICK")) out.add("PICK");
            if (can.test("CREATE")) out.add("CANCEL");
        } else if (PICKED.equals(status)) {
            if (can.test("COMPLETE")) out.add("COMPLETE");
            if (can.test("CREATE")) out.add("CANCEL");
        }
        return out;
    }

    /** approval_status lưu cho báo cáo cũ: xong = APPROVED, hủy = REJECTED, còn lại chờ. */
    public static boolean done(String status) { return COMPLETED.equals(status) || CANCELLED.equals(status); }
}
