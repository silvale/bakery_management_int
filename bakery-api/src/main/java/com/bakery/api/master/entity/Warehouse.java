package com.bakery.api.master.entity;

import com.bakery.framework.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "warehouse")
public class Warehouse extends BaseEntity {

    @Column(name = "code", nullable = false, unique = true, length = 50)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "address", length = 500)
    private String address;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 20)
    private WarehouseKind kind = WarehouseKind.INTERNAL;

    @Column(name = "can_receive_purchase", nullable = false)
    private boolean canReceivePurchase;

    @Column(name = "is_production_source", nullable = false)
    private boolean productionSource;

    @Column(name = "can_store_semi", nullable = false)
    private boolean canStoreSemi;

    @Column(name = "is_delivery_hold", nullable = false)
    private boolean deliveryHold;

    @Column(name = "is_sales_point", nullable = false)
    private boolean salesPoint;

    @Column(name = "can_export_external", nullable = false)
    private boolean canExportExternal;

    /** 24: kho bảng tạm "Đang sản xuất" của cửa hàng; không bật cờ nào khác. */
    @Column(name = "is_work_in_progress", nullable = false)
    private boolean workInProgress;

    /** 28: phiếu PURCHASE vào kho này đi luồng nhiều cấp; chỉ bật được khi kho nhận NCC. */
    @Column(name = "purchase_workflow", nullable = false)
    private boolean purchaseWorkflow;

    /** 28: kho bộ phận (gia công / đóng gói); null = không phải bộ phận. Có giá trị thì bắt buộc kho lấy + kho ra. */
    @Enumerated(EnumType.STRING)
    @Column(name = "processing_kind", length = 20)
    private ProcessingKind processingKind;

    @ManyToOne
    @JoinColumn(name = "processing_source_id")
    private Warehouse processingSource;

    @ManyToOne
    @JoinColumn(name = "processing_output_id")
    private Warehouse processingOutput;

    /** 28: kho "Hàng chờ trả" của phiếu trả NCC (tối đa một kho). */
    @Column(name = "is_return_hold", nullable = false)
    private boolean returnHold;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /** 23: cửa hàng chứa kho này; null = không thuộc cửa hàng nào (EXTERNAL luôn null). Bảng nhỏ nên EAGER. */
    @ManyToOne
    @JoinColumn(name = "store_id")
    private Store store;

    public boolean has(WarehouseRole role) {
        return switch (role) {
            case RECEIVE_PURCHASE -> canReceivePurchase;
            case PRODUCTION_SOURCE -> productionSource;
            case STORE_SEMI -> canStoreSemi;
            case DELIVERY_HOLD -> deliveryHold;
            case SALES_POINT -> salesPoint;
            case EXPORT_EXTERNAL -> canExportExternal;
            case WORK_IN_PROGRESS -> workInProgress;
            case PURCHASE_WORKFLOW -> purchaseWorkflow;
            case PROCESSING -> processingKind == ProcessingKind.PROCESSING;
            case PACKING -> processingKind == ProcessingKind.PACKING;
            case RETURN_HOLD -> returnHold;
        };
    }

    public boolean isExternal() { return kind == WarehouseKind.EXTERNAL; }
}
