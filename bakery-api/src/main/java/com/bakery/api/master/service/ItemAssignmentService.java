package com.bakery.api.master.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.api.master.entity.UserItem;
import com.bakery.api.master.repository.UserItemRepository;
import com.bakery.framework.exception.ResourceNotFoundException;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 28/BE-1: phân công mặt hàng cho tài khoản (QL Kho Tổng, Admin). */
@Service
@RequiredArgsConstructor
public class ItemAssignmentService {

    public record Assignment(UUID userId, List<UUID> itemIds) {}
    public record Assignee(UUID userId, String username, String fullName, long itemCount) {}

    private final UserAccountRepository userRepository;
    private final UserItemRepository repository;
    private final EntityManager em;

    @Transactional(readOnly = true)
    public Assignment get(UUID userId) {
        requireUser(userId);
        return new Assignment(userId, userRepository.findAssignedItemIds(userId));
    }

    /** Thay toàn bộ phân công của user bằng {@code itemIds} (trùng thì gộp). */
    @Transactional
    public Assignment replace(UUID userId, List<UUID> itemIds) {
        requireUser(userId);
        LinkedHashSet<UUID> ids = new LinkedHashSet<>(itemIds == null ? List.of() : itemIds);
        if (ids.contains(null)) throw new IllegalArgumentException("Danh sách mặt hàng có phần tử trống");
        if (!ids.isEmpty()) {
            long found = em.createQuery("SELECT COUNT(i) FROM Item i WHERE i.id IN :ids", Long.class)
                    .setParameter("ids", ids).getSingleResult();
            if (found != ids.size()) throw new IllegalArgumentException("Có mặt hàng không tồn tại");
        }
        repository.deleteAllByUserId(userId);
        repository.saveAll(ids.stream().map(i -> new UserItem(userId, i)).toList());
        return new Assignment(userId, List.copyOf(ids));
    }

    /** Tài khoản đang dùng có quyền PROCESSING:ASSIGNED_ONLY (idx PK role_permission) kèm số mặt hàng được giao. */
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<Assignee> assignees() {
        List<Object[]> rows = em.createNativeQuery("""
                SELECT u.id, u.username, u.full_name,
                       (SELECT COUNT(*) FROM user_item ui WHERE ui.user_id = u.id)
                  FROM user_account u
                  JOIN role_permission rp ON rp.role_id = u.role_id
                   AND rp.screen_code = 'PROCESSING' AND rp.action_code = 'ASSIGNED_ONLY'
                 WHERE u.status = 'ACTIVE'
                 ORDER BY u.full_name, u.username""").getResultList();
        return rows.stream().map(r -> new Assignee((UUID) r[0], (String) r[1], (String) r[2], ((Number) r[3]).longValue())).toList();
    }

    private void requireUser(UUID userId) {
        if (!userRepository.existsById(userId)) throw new ResourceNotFoundException("UserAccount", userId);
    }
}
