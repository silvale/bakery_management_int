package com.bakery.api.inventory.dto;

import java.time.Instant;

/** 28/BE-13: một lần chuyển trạng thái của phiếu nhập nhiều cấp / phiếu trả. {@code by} = id người thao tác, {@code byName} = họ tên. */
public record StepHistoryEntry(String status, String label, String by, String byName, Instant at, String note) {}
