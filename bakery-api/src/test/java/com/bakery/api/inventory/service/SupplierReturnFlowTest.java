package com.bakery.api.inventory.service;

import static com.bakery.api.inventory.service.SupplierReturnFlow.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.inventory.service.SupplierReturnFlow.Step;
import org.junit.jupiter.api.Test;

/** 28/BE-4: máy trạng thái phiếu trả NCC, số còn trả được, tiền theo giá lô, lô giữ cho phiếu kho. */
class SupplierReturnFlowTest {

    private static BigDecimal n(String v) { return new BigDecimal(v); }

    @Test
    void defectDiQuaHoldingRoiTraNcc() {
        assertThat(next(PENDING_MANAGER, DEFECT, Step.APPROVE, null)).isEqualTo(PENDING_ADMIN);
        assertThat(next(PENDING_ADMIN, DEFECT, Step.APPROVE, null)).isEqualTo(HOLDING);
        assertThat(next(HOLDING, DEFECT, Step.HANDOVER, null)).isEqualTo(RETURNED);
    }

    @Test
    void wrongBrandChiGhiNhan() {
        assertThat(next(PENDING_ADMIN, WRONG_BRAND, Step.APPROVE, null)).isEqualTo(RECORDED);
        assertThatThrownBy(() -> next(RECORDED, WRONG_BRAND, Step.HANDOVER, null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tuChoiRoiGuiLaiVeDungBuoc() {
        for (String step : List.of(PENDING_MANAGER, PENDING_ADMIN)) {
            assertThat(next(step, DEFECT, Step.REJECT, null)).isEqualTo(REJECTED);
            assertThat(next(REJECTED, DEFECT, Step.RESUBMIT, step)).isEqualTo(step);
        }
        assertThatThrownBy(() -> next(REJECTED, DEFECT, Step.RESUBMIT, HOLDING)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> next(HOLDING, DEFECT, Step.REJECT, null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void khongNhayBuoc() {
        for (String[] c : new String[][] {{PENDING_MANAGER, "HANDOVER"}, {PENDING_ADMIN, "HANDOVER"}, {HOLDING, "APPROVE"},
                {RETURNED, "APPROVE"}, {RECORDED, "REJECT"}, {REJECTED, "APPROVE"}}) {
            assertThatThrownBy(() -> next(c[0], DEFECT, Step.valueOf(c[1]), PENDING_MANAGER)).as(c[0] + " " + c[1])
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void quyenTheoTrangThai() {
        assertThat(permissionFor(PENDING_MANAGER, DEFECT, Step.APPROVE)).isEqualTo("APPROVE_MANAGER");
        assertThat(permissionFor(PENDING_ADMIN, DEFECT, Step.REJECT)).isEqualTo("APPROVE_ADMIN");
        assertThat(permissionFor(HOLDING, DEFECT, Step.HANDOVER)).isEqualTo("HANDOVER");
        assertThat(permissionFor(REJECTED, DEFECT, Step.RESUBMIT)).isEqualTo("EDIT_LOCKED");
    }

    @Test
    void nutHienTheoQuyen() {
        Predicate<String> office = Set.of("SUPPLIER_RETURNS:CREATE", "SUPPLIER_RETURNS:HANDOVER")::contains;
        Predicate<String> accountant = Set.of("PURCHASE_FLOW:PRICE")::contains;
        assertThat(allowedActions(PENDING_MANAGER, DEFECT, office, office)).containsExactly("EDIT");
        assertThat(allowedActions(HOLDING, DEFECT, office, office)).containsExactly("HANDOVER");
        assertThat(allowedActions(RECORDED, WRONG_BRAND, accountant, accountant)).containsExactly("AMOUNT");
        assertThat(allowedActions(RECORDED, WRONG_BRAND, office, office)).isEmpty();
        assertThat(allowedActions(RETURNED, DEFECT, a -> true, a -> true)).isEmpty();
    }

    @Test
    void adminKhongDuyetThayOBuocQl() {   // D52: Admin có mọi quyền nhưng không có dòng quyền trên vai trò
        Predicate<String> admin = a -> true, noRole = a -> false;
        assertThat(allowedActions(PENDING_MANAGER, DEFECT, admin, noRole)).containsExactly("EDIT");
        assertThat(allowedActions(PENDING_ADMIN, DEFECT, admin, noRole)).containsExactly("APPROVE", "REJECT");
        Predicate<String> ql = "SUPPLIER_RETURNS:APPROVE_MANAGER"::equals;
        assertThat(allowedActions(PENDING_MANAGER, DEFECT, ql, ql)).containsExactly("APPROVE", "REJECT");
        assertThat(SupplierReturnFlow.roleOnlyApprover(PENDING_MANAGER)).isEqualTo("QL Kho Tổng");
        assertThat(SupplierReturnFlow.roleOnlyApprover(PENDING_ADMIN)).isNull();
    }

    @Test
    void conTraDuocVaTienTheoGiaLo() {
        assertThat(returnable(n("100"), n("30"))).isEqualByComparingTo("70");
        assertThat(returnable(n("100"), null)).isEqualByComparingTo("100");
        assertThat(returnable(n("10"), n("12"))).isEqualByComparingTo("0");   // không âm
        assertThat(lotAmount(n("20"), n("2040.5"))).isEqualByComparingTo("40810.00");
        assertThat(lotAmount(n("1"), null)).isEqualByComparingTo("0");
    }

    @Test
    void loGiuChoPhieuKhoChiBiTruKhiDungPhieu() {
        UUID doc = UUID.randomUUID();
        StockLot common = new StockLot(), held = new StockLot();
        held.setReservedForDocId(doc);
        // lô chung không bị luồng trả lấy; lô giữ cho phiếu thì không bị luồng khác (fromDoc = null) lấy
        assertThat(StockTransfer.eligible(List.of(common, held), null, null, null)).containsExactly(common);
        assertThat(StockTransfer.eligible(List.of(common, held), null, null, doc)).containsExactly(held);
        assertThat(StockTransfer.eligible(List.of(common, held), null)).containsExactly(common);
    }

    @Test
    void duoiAnhHopLe() {
        List<String> ok = List.of("jpg", "png");
        assertThat(AttachmentStore.extensionOf("a.PNG", ok)).isEqualTo("png");
        assertThatThrownBy(() -> AttachmentStore.extensionOf("a.exe", ok)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AttachmentStore.extensionOf(null, ok)).isInstanceOf(IllegalStateException.class);
    }
}
