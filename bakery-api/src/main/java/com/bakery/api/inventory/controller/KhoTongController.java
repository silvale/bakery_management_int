package com.bakery.api.inventory.controller;

import java.util.List;

import com.bakery.api.inventory.service.LowStockService;
import com.bakery.api.inventory.service.LowStockService.LowItem;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 28/BE-7: cảnh báo sắp hết của cụm Kho Tổng. Quyền PROCESSING:VIEW kiểm trong service. */
@RestController
@RequestMapping("/api/v1/kho-tong")
@RequiredArgsConstructor
public class KhoTongController {

    private final LowStockService service;

    @GetMapping("/low-stock")
    public List<LowItem> lowStock() { return service.lowStock(); }
}
