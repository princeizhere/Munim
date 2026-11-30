package com.server.service;

import com.server.dto.product.CategoryRequest;
import com.server.dto.product.CategoryResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Category;
import com.server.model.Shop;
import com.server.repository.CategoryRepository;
import com.server.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final ActivityService activity;

    public List<CategoryResponse> getAll(Long shopId) {
        return categoryRepository.findByShopId(shopId)
                .stream().map(this::toResponse).toList();
    }

    @Transactional
    public CategoryResponse create(Long shopId, CategoryRequest request, Shop shop) {
        if (categoryRepository.existsByNameAndShopId(request.getName(), shopId)) {
            throw new BadRequestException("Category already exists");
        }
        Category category = Category.builder()
                .name(request.getName())
                .shop(shop)
                .build();
        category = categoryRepository.save(category);
        activity.record(shopId, ActivityAction.CATEGORY_CREATED, "CATEGORY", category.getId(), category.getName());
        return toResponse(category);
    }

    @Transactional
    public CategoryResponse update(Long shopId, Long id, CategoryRequest request) {
        Category category = categoryRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        String before = category.getName();
        category.setName(request.getName());
        if (!before.equals(category.getName())) {
            activity.record(shopId, ActivityAction.CATEGORY_RENAMED, "CATEGORY", category.getId(), category.getName(),
                    List.of(new ActivityChanges.Change("Name", before, category.getName())));
        }
        return toResponse(categoryRepository.save(category));
    }

    /** Deletes the category; its products stay, uncategorised (in the same transaction). */
    @Transactional
    public void delete(Long shopId, Long id) {
        Category category = categoryRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        int freed = productRepository.clearCategory(category.getId());
        categoryRepository.deleteById(category.getId());
        activity.record(shopId, ActivityAction.CATEGORY_DELETED, "CATEGORY", category.getId(),
                category.getName() + (freed > 0 ? " · " + freed + (freed == 1 ? " product" : " products") + " now uncategorised" : ""),
                ActivityChanges.deleted(ActivityChanges.category(category)));
    }

    private CategoryResponse toResponse(Category c) {
        return CategoryResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .shopId(c.getShop().getId())
                .build();
    }
}
