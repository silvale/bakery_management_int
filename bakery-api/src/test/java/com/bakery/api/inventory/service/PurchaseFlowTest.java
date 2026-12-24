package com.bakery.api.inventory.service;

import static com.bakery.api.inventory.service.PurchaseFlow.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.bakery.api.inventory.service.PurchaseFlow.Step;
import org.junit.jupiter.api.Test;

/** 28/BE-3: máy trạng thái phiếu nhập nhiều cấp và các quy tắc thuần của PurchaseFlowService. */
class PurchaseFlowTest {

    private static BigDecimal n(String v) { return new BigDecimal(v); }

    @Test
    void duyetDiTungBuoc() {
        assertThat(next(PENDING_MANAGER, Step.APPROVE, null)).isEqualTo(PENDING_ADMIN);
        assertThat(next(PENDING_ADMIN, Step.APPROVE, null)).isEqualTo(PENDING_ACCOUNTING);
        assertThat(next(PENDING_ACCOUNTING, Step.APPROVE, null)).isEqualTo(LOCKED);
        assertThat(next(LOCKED, Step.SEND, null)).isEqualTo(SENT);
        assertThat(next(SENT, Step.SEND, null)).isEqualTo(READY);
        assertThat(next(READY, Step.RECEIVE_FULL, null)).isEqualTo(COMPLETED);
        assertThat(next(READY, Step.RECEIVE_SHORT, null)).isEqualTo(SHORT);
        assertThat(next(READY, Step.CANCEL, null)).isEqualTo(CANCELLED);
        assertThat(next(SHORT, Step.SETTLE, null)).isEqualTo(COMPLETED);
    }

    @Test
    void khongNhayBuoc() {
        // duyệt khi chưa tới / đã qua bước, gửi NCC khi chưa khóa, nhận khi chưa chờ vận chuyển, sửa phiếu đã xong
        for (String[] c : new String[][] {
                {LOCKED, "APPROVE"}, {READY, "APPROVE"}, {COMPLETED, "APPROVE"}, {PENDING_MANAGER, "SEND"}, {PENDING_ACCOUNTING, "SEND"},
                {LOCKED, "RECEIVE_FULL"}, {SENT, "RECEIVE_SHORT"}, {SHORT, "RECEIVE_FULL"}, {COMPLETED, "SETTLE"}, {READY, "SETTLE"},
                {SENT, "CANCEL"}, {LOCKED, "REJECT"}, {CANCELLED, "RESUBMIT"}, {PENDING_ADMIN, "RESUBMIT"}}) {
            assertThatThrownBy(() -> next(c[0], Step.valueOf(c[1]), PENDING_MANAGER)).as(c[0] + " + " + c[1])
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("không thực hiện được");
        }
    }

    @Test
    void tuChoiRoiGuiLaiVeDungBuoc() {
        for (String step : List.of(PENDING_MANAGER, PENDING_ADMIN, PENDING_ACCOUNTING)) {
            assertThat(next(step, Step.REJECT, null)).isEqualTo(REJECTED);
            assertThat(next(REJECTED, Step.RESUBMIT, step)).isEqualTo(step);
        }
        // thiếu / sai bước bị từ chối → không gửi lại được
        assertThatThrownBy(() -> next(REJECTED, Step.RESUBMIT, null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> next(REJECTED, Step.RESUBMIT, LOCKED)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void quyenTheoTrangThaiKhongTheoNguoiBam() {
        // Admin hay ai cũng vậy: quyền đòi hỏi do trạng thái quyết định, "chỉ có APPROVE_ADMIN" không duyệt được cấp 1
        assertThat(permissionFor(PENDING_MANAGER, Step.APPROVE)).isEqualTo("APPROVE_MANAGER");
        assertThat(permissionFor(PENDING_ADMIN, Step.APPROVE)).isEqualTo("APPROVE_ADMIN");
        assertThat(permissionFor(PENDING_ACCOUNTING, Step.APPROVE)).isEqualTo("ACCOUNTING");
        assertThat(permissionFor(PENDING_ADMIN, Step.REJECT)).isEqualTo("APPROVE_ADMIN");
        assertThat(permissionFor(LOCKED, Step.SEND)).isEqualTo("SEND");
        assertThat(permissionFor(READY, Step.RECEIVE_FULL)).isEqualTo("RECEIVE");
        assertThat(permissionFor(READY, Step.CANCEL)).isEqualTo("SETTLE");
        assertThat(permissionFor(SHORT, Step.SETTLE)).isEqualTo("SETTLE");
        assertThat(permissionFor(REJECTED, Step.RESUBMIT)).isEqualTo("EDIT_LOCKED");
        assertThatThrownBy(() -> permissionFor(LOCKED, Step.APPROVE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void adminKhongDuyetThayOBuocQlVaKeToan() {   // D52
        Predicate<String> admin = a -> true, noRole = a -> false;   // Admin: can = mọi quyền, canByRole = không có dòng quyền
        assertThat(allowedActions(PENDING_MANAGER, admin, noRole, false, true, true)).containsExactly("EDIT");
        assertThat(allowedActions(PENDING_ACCOUNTING, admin, noRole, false, true, true)).containsExactly("EDIT");
        assertThat(allowedActions(PENDING_ADMIN, admin, noRole, false, true, true)).containsExactly("EDIT", "APPROVE", "REJECT");   // bước của Admin
        Predicate<String> ql = Set.of("APPROVE_MANAGER")::contains;
        assertThat(allowedActions(PENDING_MANAGER, ql, ql, false, true, false)).containsExactly("EDIT", "APPROVE", "REJECT");   // D56: QL sửa được ở Chờ QL
        assertThat(allowedActions(PENDING_ADMIN, ql, ql, false, true, false)).isEmpty();
        assertThat(PurchaseFlow.roleOnlyApprover(PENDING_MANAGER)).isEqualTo("QL Kho Tổng");
        assertThat(PurchaseFlow.roleOnlyApprover(PENDING_ACCOUNTING)).isEqualTo("Kế toán");
        assertThat(PurchaseFlow.roleOnlyApprover(PENDING_ADMIN)).isNull();
        assertThat(PurchaseFlow.roleOnlyApprover(READY)).isNull();
    }

    @Test
    void lichSuBuocTheoTrangThai() {
        java.time.Instant t = java.time.Instant.parse("2026-12-19T01:00:00Z");
        var revs = java.util.List.of(
                new StepHistory.Rev(PENDING_MANAGER, "u1", t, null),
                new StepHistory.Rev(PENDING_MANAGER, "u1", t.plusSeconds(5), null),   // sửa nội dung, không đổi trạng thái → bỏ
                new StepHistory.Rev(PENDING_ADMIN, "u2", t.plusSeconds(10), null),
                new StepHistory.Rev(REJECTED, "u3", t.plusSeconds(20), "Sai giá"),
                new StepHistory.Rev(PENDING_ADMIN, "u1", t.plusSeconds(30), null));
        var h = StepHistory.build(revs, PurchaseFlow::label, java.util.Map.of("u2", "Lan", "u3", "Hà"));
        assertThat(h).extracting("status").containsExactly(PENDING_MANAGER, PENDING_ADMIN, REJECTED, PENDING_ADMIN);
        assertThat(h.get(1).byName()).isEqualTo("Lan");
        assertThat(h.get(1).label()).isEqualTo("Chờ Admin duyệt");
        assertThat(h.get(2).note()).isEqualTo("Sai giá");
        assertThat(h.get(0).note()).isNull();
        assertThat(h.get(0).byName()).isNull();   // không tra được tên
    }

    @Test
    void nutHienTheoTrangThaiVaQuyen() {
        Predicate<String> all = a -> true, none = a -> false;
        Predicate<String> officeOnly = Set.of("CREATE", "RECEIVE")::contains;
        assertThat(allowedActions(PENDING_MANAGER, all, all, false, true, true)).containsExactly("EDIT", "APPROVE", "REJECT");
        assertThat(allowedActions(PENDING_MANAGER, officeOnly, officeOnly, false, true, false)).containsExactly("EDIT");   // tạo được, không duyệt
        assertThat(allowedActions(PENDING_ADMIN, officeOnly, officeOnly, false, true, false)).isEmpty();
        assertThat(allowedActions(READY, officeOnly, officeOnly, false, true, false)).containsExactly("RECEIVE");
        assertThat(allowedActions(READY, all, all, false, true, true)).contains("RECEIVE", "CANCEL", "EDIT_LOCKED", "PRINT");
        assertThat(allowedActions(SHORT, all, all, true, true, true)).contains("SETTLE", "REFILL").doesNotContain("RECEIVE");
        assertThat(allowedActions(SHORT, all, all, false, true, true)).doesNotContain("REFILL");   // hết phần thiếu để bù
        assertThat(allowedActions(COMPLETED, all, all, false, true, true)).contains("PAY");
        assertThat(allowedActions(COMPLETED, all, all, false, false, true)).doesNotContain("PAY");   // đã thanh toán
        assertThat(allowedActions(REJECTED, all, all, false, true, true)).containsExactly("EDIT", "RESUBMIT");
        assertThat(allowedActions(CANCELLED, all, all, false, true, true)).isEmpty();
        assertThat(allowedActions(READY, none, none, false, true, false)).isEmpty();
    }

    @Test
    void phanConThieuTruSoDaNhanCuaGocVaPhieuBu() {
        Map<String, BigDecimal> ordered = Map.of("a", n("100"), "b", n("10"));
        List<Map<String, BigDecimal>> docs = List.of(Map.of("a", n("60"), "b", n("10")), Map.of("a", n("30")));
        Map<String, BigDecimal> left = shortage(ordered, docs);
        assertThat(left.get("a")).isEqualByComparingTo("10");
        assertThat(left.get("b")).isEqualByComparingTo("0");
        assertThat(allZero(left)).isFalse();
        // nhận dư không ra số âm
        assertThat(shortage(Map.of("a", n("5")), List.of(Map.of("a", n("8")))).get("a")).isEqualByComparingTo("0");
        assertThat(allZero(shortage(ordered, List.of(Map.of("a", n("100"), "b", n("12")))))).isTrue();
    }

    @Test
    void nhanDuHoacThieuTheoDong() {
        assertThat(receiveStep(List.of(n("10"), n("5")), List.of(n("10"), n("5")))).isEqualTo(Step.RECEIVE_FULL);
        assertThat(receiveStep(List.of(n("10"), n("5")), List.of(n("12"), n("5")))).isEqualTo(Step.RECEIVE_FULL);   // dư vẫn là đủ
        assertThat(receiveStep(List.of(n("10"), n("5")), List.of(n("10"), n("4")))).isEqualTo(Step.RECEIVE_SHORT);
    }

    @Test
    void duyetCapAdminVaKeToanChiCanDonGia() {   // NCC đã chọn từ lúc tạo (28/BE-14)
        assertThat(PurchaseFlowService.priceBlocker(java.util.Arrays.asList(n("1"), null))).isEqualTo("Còn dòng chưa có đơn giá");
        assertThat(PurchaseFlowService.priceBlocker(List.of(n("0"), n("5")))).isNull();
    }

    @Test
    void dongKhongThuocNccTheoDinhNghia12() {
        java.util.UUID a = java.util.UUID.randomUUID(), b = java.util.UUID.randomUUID(), c = java.util.UUID.randomUUID();
        Map<java.util.UUID, String> lines = new java.util.LinkedHashMap<>();
        lines.put(a, "Bột mì"); lines.put(b, "Đường"); lines.put(c, "Muối");
        assertThat(outsiders(Set.of(a, b, c), lines)).isEmpty();
        assertThat(outsiders(Set.of(a), lines)).containsExactly("Đường", "Muối");   // đúng thứ tự dòng
        assertThat(outsiders(Set.of(), Map.of())).isEmpty();
    }

    @Test
    void cauBaoDongNgoaiNcc() {
        assertThat(supplierBlocker("NCC A", List.of(), false)).isNull();
        assertThat(supplierBlocker("NCC A", List.of("Đường"), false)).isEqualTo("Đường: không thuộc NCC NCC A");
        assertThat(supplierBlocker("NCC A", List.of("Đường", "Muối"), false)).isEqualTo("Đường: không thuộc NCC NCC A; Muối: không thuộc NCC NCC A");
        // đổi NCC: liệt kê tên các dòng không thuộc
        assertThat(supplierBlocker("NCC B", List.of("Đường", "Muối"), true))
                .contains("NCC B").contains("Đường, Muối").doesNotContain("không thuộc NCC NCC B");
    }

    @Test
    void lechSoDatCanLyDoHopLe() {
        Set<String> reasons = Set.of("SUPPLIER_SHORT", "DAMAGED", "OTHER");
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("10"), null, null, reasons)).isNull();
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("8"), null, null, reasons)).contains("cần chọn lý do");
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("8"), "XYZ", null, reasons)).contains("lý do không hợp lệ");
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("8"), "OTHER", " ", reasons)).contains("cần ghi chú");
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("8"), "DAMAGED", null, reasons)).isNull();
        assertThat(PurchaseFlowService.receiveLineBlocker("Bột", n("10"), n("-1"), "DAMAGED", null, reasons)).contains("không được âm");
    }

    @Test
    void phieuNhieuCapChiThanhToanKhiHoanThanh() {
        var e = new com.bakery.api.inventory.entity.InventoryRequest();
        e.setRequestType(com.bakery.framework.entity.InventoryRequestType.PURCHASE);
        e.setFlowStatus(SHORT);
        assertThat(InventoryRequestService.paymentBlocker(e)).isEqualTo("chưa hoàn thành");
        e.setFlowStatus(COMPLETED);
        assertThat(InventoryRequestService.paymentBlocker(e)).isEqualTo("chưa xác nhận");   // COMPLETED luôn đi kèm APPROVED
        e.setApprovalStatus(com.bakery.framework.entity.ApprovalStatus.APPROVED);
        var line = new com.bakery.api.inventory.entity.InventoryRequestLine();
        line.setUnitCost(n("1"));
        e.getLines().add(line);
        assertThat(InventoryRequestService.paymentBlocker(e)).isNull();
    }
}
