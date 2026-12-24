package com.bakery.api.inventory.entity;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.bakery.api.master.entity.Item;
import com.bakery.api.master.entity.ItemPackaging;
import com.bakery.api.master.entity.Supplier;
import com.bakery.api.master.entity.Warehouse;
import com.bakery.framework.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "stock_lot")
public class StockLot extends BaseEntity {

    /**
     * Vật tư của lot này — Ingredient hoặc SemiProduct.
     * FK duy nhất trỏ về bảng item.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "item_id", nullable = false)
    private Item item;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "supplier_id")
    private Supplier supplier;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(name = "qty_initial", nullable = false, precision = 15, scale = 4)
    private BigDecimal qtyInitial;

    @Column(name = "qty_remaining", nullable = false, precision = 15, scale = 4)
    private BigDecimal qtyRemaining;

    @Column(name = "unit_cost", nullable = false, precision = 15, scale = 4)
    private BigDecimal unitCost;

    @Column(name = "received_date", nullable = false)
    private LocalDate receivedDate;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    /**
     * Đóng gói của lô này — lưu để hiển thị "5 Bao 20kg" thay vì "100 KG".
     * null nếu lot không có packaging (sản xuất nội bộ, điều chỉnh...).
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "packaging_id")
    private ItemPackaging packaging;

    /**
     * Số pack nhận ban đầu (số bao, số thùng...).
     * Dùng để hiển thị: "còn X bao" = qtyRemaining / packaging.qtyPerPack.
     */
    @Column(name = "qty_received_pack", precision = 15, scale = 4)
    private BigDecimal qtyReceivedPack;

    /**
     * EX_CODE của lô bánh thành phẩm tại kho SHOP.
     * Lấy từ product_mapping theo item + ngày sản xuất khi shop confirm giao nhận.
     */
    @Column(name = "ex_code", length = 50)
    private String exCode;

    /** 24: lô ở kho bảng tạm được giữ cho phiếu SX này; null = NL dư chung. */
    @Column(name = "reserved_for_request_id")
    private java.util.UUID reservedForRequestId;

    /** 28: lô giữ cho phiếu kho (phiếu trả NCC, đóng gói, lấy NL bộ phận); null = không giữ cho phiếu kho nào. */
    @Column(name = "reserved_for_doc_id")
    private java.util.UUID reservedForDocId;
}
