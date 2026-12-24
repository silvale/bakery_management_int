package com.bakery.api.inventory.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import com.bakery.api.inventory.dto.StepHistoryEntry;

/** 28/BE-13: dựng lịch sử các bước từ các phiên bản (Envers) của phiếu. Hàm thuần, không DB. */
public final class StepHistory {

    private StepHistory() {}

    /** Một phiên bản của phiếu: trạng thái, người ghi, lúc ghi, lý do từ chối đang lưu. */
    public record Rev(String status, String actor, Instant at, String rejectedReason) {}

    /**
     * Mỗi lần {@code status} đổi (kể cả phiên bản đầu = tạo phiếu) thành một dòng; sửa nội dung mà không đổi trạng thái thì bỏ.
     * {@code revs} theo thứ tự cũ → mới. Ghi chú = lý do từ chối khi chuyển sang {@code REJECTED}.
     */
    public static List<StepHistoryEntry> build(List<Rev> revs, Function<String, String> label, Map<String, String> names) {
        List<StepHistoryEntry> out = new ArrayList<>();
        String prev = null;
        for (Rev r : revs) {
            if (r.status() == null || Objects.equals(prev, r.status())) continue;
            prev = r.status();
            String note = "REJECTED".equals(r.status()) ? r.rejectedReason() : null;
            out.add(new StepHistoryEntry(r.status(), label.apply(r.status()), r.actor(), names.get(r.actor()), r.at(), note));
        }
        return out;
    }
}
