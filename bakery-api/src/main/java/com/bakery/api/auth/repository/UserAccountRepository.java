package com.bakery.api.auth.repository;

import java.util.Optional;

import com.bakery.api.auth.entity.UserAccount;
import com.bakery.framework.repository.BaseRepository;

public interface UserAccountRepository extends BaseRepository<UserAccount> {
    Optional<UserAccount> findByUsername(String username);
    boolean existsByUsername(String username);

    /** 31/BE-2: tài khoản còn hoạt động? (PK + status; JwtAuthenticationFilter gọi mỗi request có token). */
    boolean existsByIdAndStatus(java.util.UUID id, com.bakery.framework.entity.EntityStatus status);

    /** User kèm kho và NCC xem giá (fetch sẵn để dùng ngoài transaction, 11). */
    @org.springframework.data.jpa.repository.Query("""
            SELECT DISTINCT u FROM UserAccount u LEFT JOIN FETCH u.warehouses LEFT JOIN FETCH u.priceSuppliers
            LEFT JOIN FETCH u.role WHERE u.id = :id""")
    Optional<UserAccount> findWithScopeById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);

    /** 28: mặt hàng được phân công cho user (PK user_item (user_id, item_id)). */
    @org.springframework.data.jpa.repository.Query(value = "SELECT item_id FROM user_item WHERE user_id = :id", nativeQuery = true)
    java.util.List<java.util.UUID> findAssignedItemIds(@org.springframework.data.repository.query.Param("id") java.util.UUID id);

    /** 28/BE-7: người được phân công các mặt hàng → [item_id, user_id, full_name] (chỉ tài khoản đang hoạt động). */
    @org.springframework.data.jpa.repository.Query(value = "SELECT ui.item_id, u.id, u.full_name FROM user_item ui JOIN user_account u ON u.id = ui.user_id "
            + "WHERE ui.item_id IN (:ids) AND u.status = 'ACTIVE' ORDER BY u.full_name", nativeQuery = true)
    java.util.List<Object[]> findAssigneesRaw(@org.springframework.data.repository.query.Param("ids") java.util.Collection<java.util.UUID> ids);
}
