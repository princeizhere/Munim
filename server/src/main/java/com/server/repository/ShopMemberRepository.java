package com.server.repository;

import com.server.model.ShopMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ShopMemberRepository extends JpaRepository<ShopMember, Long> {

    @Query("select m from ShopMember m join fetch m.user where m.shop.id = :shopId order by m.user.id")
    List<ShopMember> findByShopIdWithUser(@Param("shopId") Long shopId);

    @Query("select m from ShopMember m join fetch m.shop where m.user.id = :userId order by m.shop.id")
    List<ShopMember> findByUserIdWithShop(@Param("userId") Long userId);

    @Query("select m from ShopMember m join fetch m.shop where m.user.id in :userIds order by m.shop.id")
    List<ShopMember> findByUserIdInWithShop(@Param("userIds") Collection<Long> userIds);

    Optional<ShopMember> findByShopIdAndUserId(Long shopId, Long userId);

    long countByShopId(Long shopId);

    @Modifying
    @Query("delete from ShopMember m where m.shop.id = :shopId")
    int deleteByShopId(@Param("shopId") Long shopId);
}
