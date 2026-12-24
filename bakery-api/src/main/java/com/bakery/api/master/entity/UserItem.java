package com.bakery.api.master.entity;

import java.io.Serializable;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 28: phân công mặt hàng cho một tài khoản (bảng {@code user_item}). */
@Getter
@Setter
@Entity
@Table(name = "user_item")
@NoArgsConstructor
public class UserItem {

    @EmbeddedId
    private UserItemId id;

    public UserItem(UUID userId, UUID itemId) { this.id = new UserItemId(userId, itemId); }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class UserItemId implements Serializable {
        @Column(name = "user_id") private UUID userId;
        @Column(name = "item_id") private UUID itemId;
    }
}
