package com.server.repository;

import com.server.model.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface CategoryRepository extends JpaRepository<Category, Long> {
    List<Category> findByShopId(Long shopId);
    Optional<Category> findByIdAndShopId(Long id, Long shopId);
    boolean existsByNameAndShopId(String name, Long shopId);
}
