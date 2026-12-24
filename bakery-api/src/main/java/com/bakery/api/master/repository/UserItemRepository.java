package com.bakery.api.master.repository;

import java.util.UUID;

import com.bakery.api.master.entity.UserItem;
import com.bakery.api.master.entity.UserItem.UserItemId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface UserItemRepository extends JpaRepository<UserItem, UserItemId> {

    @Modifying
    @Query("DELETE FROM UserItem u WHERE u.id.userId = :userId")
    void deleteAllByUserId(UUID userId);
}
