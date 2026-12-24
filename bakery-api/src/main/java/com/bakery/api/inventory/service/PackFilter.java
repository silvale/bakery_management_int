package com.bakery.api.inventory.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.master.entity.ItemPackaging;

/**
 * 28/BE-2: chỉ trừ lô đúng quy cách. {@code packagingId} null = "lẻ" (lô không có quy cách).
 * Không truyền bộ lọc (null) = mọi lô như trước 28.
 */
public record PackFilter(UUID packagingId) {

    public static final PackFilter LOOSE = new PackFilter(null);

    public static PackFilter of(ItemPackaging p) { return p == null ? LOOSE : new PackFilter(p.getId()); }

    public boolean matches(StockLot lot) {
        ItemPackaging p = lot.getPackaging();
        return packagingId == null ? p == null : p != null && packagingId.equals(p.getId());
    }

    /** Số bao = số lượng ÷ quy đổi (có thể lẻ, 4 số thập phân). */
    public static BigDecimal packsOf(BigDecimal qty, BigDecimal qtyPerPack) {
        return qty.divide(qtyPerPack, 4, RoundingMode.HALF_UP);
    }

    static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }

    /** "Bao 100kg": tên quy cách + quy đổi + đơn vị gốc. */
    public static String label(ItemPackaging p, String unit) {
        return p.getName() + " " + plain(p.getQtyPerPack()) + (unit == null ? "" : unit.toLowerCase());
    }

    /** Câu báo thiếu: "Bột: chỉ còn 2 Bao 100kg" / "Bột: chỉ còn 3.5 kg lẻ". */
    public static String shortMessage(String itemName, ItemPackaging p, String unit, BigDecimal haveQty) {
        if (p == null) return itemName + ": chỉ còn " + plain(haveQty) + " " + (unit == null ? "" : unit.toLowerCase()) + " lẻ";
        return itemName + ": chỉ còn " + plain(packsOf(haveQty, p.getQtyPerPack())) + " " + label(p, unit);
    }

    /**
     * Dòng TRANSFER / EXPORT xuất từ kho Kho Tổng: phải chọn đúng một trong hai — quy cách + số bao, hoặc lẻ + số lượng.
     * Trả lý do hoặc null.
     */
    public static String lineBlocker(String itemName, ItemPackaging packaging, BigDecimal purchaseQty, boolean loose, BigDecimal quantity) {
        if (packaging != null && loose) return itemName + ": chỉ chọn quy cách hoặc lẻ, không chọn cả hai";
        if (packaging != null) {
            return purchaseQty == null || purchaseQty.signum() <= 0 ? itemName + ": nhập số bao cần xuất" : null;
        }
        if (!loose) return itemName + ": chọn quy cách (hoặc lẻ) khi xuất từ Kho Tổng";
        return quantity == null || quantity.signum() <= 0 ? itemName + ": nhập số lượng lẻ cần xuất" : null;
    }
}
