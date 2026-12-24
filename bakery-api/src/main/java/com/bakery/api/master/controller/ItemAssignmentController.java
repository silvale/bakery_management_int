package com.bakery.api.master.controller;

import java.util.List;
import java.util.UUID;

import com.bakery.api.auth.service.AccessScope;
import com.bakery.api.master.service.ItemAssignmentService;
import com.bakery.api.master.service.ItemAssignmentService.Assignee;
import com.bakery.api.master.service.ItemAssignmentService.Assignment;
import com.bakery.framework.security.RequirePermission;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 28/BE-1: phân công mặt hàng cho NV Xử lý. Ngoài quyền màn, user phải được gán một kho của cụm Kho Tổng (Admin bỏ qua). */
@RestController
@RequestMapping("/api/v1/item-assignments")
@RequiredArgsConstructor
public class ItemAssignmentController {

    public record AssignmentRequest(@NotNull List<UUID> itemIds) {}

    private final ItemAssignmentService service;
    private final AccessScope scope;

    @GetMapping
    @RequirePermission(screen = "ITEM_ASSIGN", action = "VIEW")
    public Assignment get(@RequestParam UUID userId) {
        scope.assertKhoTong();
        return service.get(userId);
    }

    @GetMapping("/users")
    @RequirePermission(screen = "ITEM_ASSIGN", action = "VIEW")
    public List<Assignee> users() {
        scope.assertKhoTong();
        return service.assignees();
    }

    @PutMapping("/{userId}")
    @RequirePermission(screen = "ITEM_ASSIGN", action = "UPDATE")
    public Assignment replace(@PathVariable UUID userId, @RequestBody AssignmentRequest body) {
        scope.assertKhoTong();
        return service.replace(userId, body.itemIds());
    }
}
