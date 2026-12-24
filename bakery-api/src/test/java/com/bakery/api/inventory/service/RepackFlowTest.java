package com.bakery.api.inventory.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.bakery.api.inventory.service.RepackFlow.LotPart;
import org.junit.jupiter.api.Test;

class RepackFlowTest {

    private static BigDecimal n(String s) { return new BigDecimal(s); }

    @Test
    void plannedPacksFloors() {
        assertThat(RepackFlow.plannedPacks(n("1"), n("100"), n("10"))).isEqualByComparingTo("10");   // 1 Bao 100kg → 10 bao 10kg
        assertThat(RepackFlow.plannedPacks(n("1"), n("25"), n("10"))).isEqualByComparingTo("2");     // 25kg → 2 bao, dư 5kg tính hao hụt
        assertThat(RepackFlow.plannedPacks(n("0.5"), n("100"), n("10"))).isEqualByComparingTo("5");
        assertThat(RepackFlow.plannedPacks(n("1"), n("5"), n("10"))).isEqualByComparingTo("0");
    }

    @Test
    void lossAndPricePerKgStaysWhole() {
        // 1 Bao 100kg giá 20000/kg → làm ra 9 bao 10kg: hao hụt 10kg; lô mới giá = giá/kg lô nguồn
        var pooled = RepackFlow.pool(List.of(new LotPart(n("100"), n("20000"), null, null)));
        assertThat(pooled.avgCost()).isEqualByComparingTo("20000");
        BigDecimal loss = RepackFlow.loss("Bột", pooled.qty(), n("9").multiply(n("10")));
        assertThat(loss).isEqualByComparingTo("10");
        assertThat(RepackFlow.lossAmount(loss, pooled.avgCost())).isEqualByComparingTo("200000");
    }

    @Test
    void poolAveragesByQtyAndKeepsEarliestExpiry() {
        var a = new LotPart(n("100"), n("10000"), LocalDate.of(2027, 3, 1), "S1");
        var b = new LotPart(n("300"), n("20000"), LocalDate.of(2027, 1, 1), "S1");
        var p = RepackFlow.pool(List.of(a, b));
        assertThat(p.avgCost()).isEqualByComparingTo("17500");
        assertThat(p.earliestExpiry()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(p.commonSupplier()).isEqualTo("S1");
        assertThat(RepackFlow.pool(List.of(a, new LotPart(n("1"), n("1"), null, "S2"))).commonSupplier()).isNull();
    }

    @Test
    void madeMoreThanTakenIsRejected() {
        assertThatThrownBy(() -> RepackFlow.loss("Bột", n("100"), n("101"))).hasMessageContaining("vượt số đã lấy");
        assertThat(RepackFlow.loss("Bột", n("100"), n("100"))).isEqualByComparingTo("0");
    }

    @Test
    void allowedActionsByStatus() {
        assertThat(RepackFlow.allowedActions("PENDING_PICK", a -> a.equals("PICK") || a.equals("CREATE"))).containsExactly("PICK", "CANCEL");
        assertThat(RepackFlow.allowedActions("PICKED", a -> a.equals("PICK"))).isEmpty();   // lấy rồi, quyền lấy không còn tác dụng
        assertThat(RepackFlow.allowedActions("PICKED", a -> true)).containsExactly("COMPLETE", "CANCEL");
        assertThat(RepackFlow.allowedActions("COMPLETED", a -> true)).isEmpty();
    }

    @Test
    void soConTaoDuocTruSoDangChoLay() {   // 28/BE-19: còn 50 bao × 25kg chưa giữ
        BigDecimal free = new BigDecimal("1250"), per = new BigDecimal("25");
        assertThat(RepackFlow.creatableQty(free, BigDecimal.ZERO, per)).isEqualByComparingTo("1250");      // 50 bao
        assertThat(RepackFlow.creatableQty(free, new BigDecimal("30"), per)).isEqualByComparingTo("500");  // A chờ 30 → còn 20 bao
        assertThat(RepackFlow.creatableQty(free, new BigDecimal("50"), per)).isEqualByComparingTo("0");
        assertThat(RepackFlow.creatableQty(free, new BigDecimal("60"), per)).isEqualByComparingTo("0");    // chờ vượt tồn: không âm
        // B chờ 20: còn 30 bao tạo được; 35 > 30 chặn, 25 được (phiếu đóng gói không có đường sửa, chỉ minh họa phép tính)
        BigDecimal left = RepackFlow.creatableQty(free, new BigDecimal("20"), per);
        assertThat(left.compareTo(new BigDecimal("35").multiply(per)) < 0).isTrue();
        assertThat(left.compareTo(new BigDecimal("25").multiply(per)) < 0).isFalse();
    }

    @Test
    void veBaoSoDangCho() {
        assertThat(RepackFlow.waitingSuffix(BigDecimal.ZERO)).isEmpty();
        assertThat(RepackFlow.waitingSuffix(new BigDecimal("30.00"))).isEqualTo(" (đang chờ lấy 30)");
    }
}
