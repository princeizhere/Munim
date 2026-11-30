package com.server.service;

import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Shop;
import com.server.model.User;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessEvents;
import com.server.util.FileBytes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Shop logos and profile photos. Images are validated by their actual bytes
 * (PNG, JPEG or WebP only — never SVG, which can carry scripts), stored in
 * Supabase Storage under a fresh name on every upload (so caches never show a
 * stale image), and the previous file is deleted.
 * <p>
 * Storage calls are slow, so none runs inside a transaction, and only the image
 * column is ever written ({@code updateAvatarUrl} / {@code updateLogoUrl}): a whole
 * User or Shop saved from a copy read before the upload would undo a password reset,
 * deactivation or suspension saved while it ran. The swap itself is a short
 * transaction holding the row lock, so two uploads at once each delete the right
 * old file.
 */
@Service
@RequiredArgsConstructor
public class MediaService {

    private final SupabaseStorageService storage;
    private final UserRepository userRepository;
    private final ShopRepository shopRepository;
    private final PlatformTransactionManager transactionManager;
    private final ActivityService activity;
    private final AccessEvents accessEvents;

    public void setShopLogo(Long shopId, MultipartFile file) {
        if (!shopRepository.existsById(shopId)) throw new ResourceNotFoundException("Shop not found");
        Image img = read(file);
        String url = storage.upload("shops/" + shopId + "/logo-" + UUID.randomUUID() + img.ext, img.bytes, img.type);
        String old;
        try {
            old = swapShopLogo(shopId, url);
        } catch (RuntimeException e) {
            storage.deleteByUrl(url); // saved nowhere: don't leave it in storage
            throw e;
        }
        storage.deleteByUrl(old);
    }

    public void removeShopLogo(Long shopId) {
        storage.deleteByUrl(swapShopLogo(shopId, null));
    }

    public void setAvatar(Long userId, MultipartFile file) {
        if (!userRepository.existsById(userId)) throw new ResourceNotFoundException("User not found");
        Image img = read(file);
        // A person can belong to several firms, so their photo lives under users/.
        String url = storage.upload("users/" + userId + "-" + UUID.randomUUID() + img.ext, img.bytes, img.type);
        String old;
        try {
            old = swapAvatar(userId, null, url);
        } catch (RuntimeException e) {
            storage.deleteByUrl(url); // saved nowhere: don't leave it in storage
            throw e;
        }
        storage.deleteByUrl(old);
    }

    public void removeAvatar(Long userId) {
        storage.deleteByUrl(swapAvatar(userId, null, null));
    }

    /**
     * Removes a staff member's photo — only someone who works for this owner. {@code check} refuses
     * the change or answers whose staff they are (PeopleService#checkAccountChange), in the same
     * transaction as the change, so nothing about the person can change in between.
     */
    public void removeStaffAvatar(Long staffId, java.util.function.Supplier<Long> check) {
        storage.deleteByUrl(swapAvatar(staffId, check, null));
    }

    /**
     * Sets the person's photo address to {@code url} (null = none) and returns the one it
     * replaces. With {@code ownerCheck}, only if the person works for the owner it answers.
     */
    private String swapAvatar(Long userId, java.util.function.Supplier<Long> ownerCheck, String url) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Long ownerId = ownerCheck != null ? ownerCheck.get() : null;
            User user = userRepository.findByIdForUpdate(userId)
                    .filter(u -> ownerId == null || (u.getOwner() != null && u.getOwner().getId().equals(ownerId)))
                    .orElseThrow(() -> new ResourceNotFoundException(ownerId == null ? "User not found" : "Staff member not found"));
            String previous = user.getAvatarUrl();
            userRepository.updateAvatarUrl(userId, url, Instant.now());
            if (ownerId == null) {
                activity.recordForPerson(userId, ActivityAction.PHOTO_CHANGED, url != null ? "New photo" : "Photo removed",
                        List.of());
            } else if (previous != null) {
                activity.recordAboutPerson(userId, ActivityAction.STAFF_PHOTO_REMOVED, user.getName(), List.of());
            }
            return previous;
        });
    }

    /** Sets the firm's logo address to {@code url} (null = none) and returns the one it replaces. */
    private String swapShopLogo(Long shopId, String url) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Shop shop = shopRepository.findByIdForUpdate(shopId)
                    .orElseThrow(() -> new ResourceNotFoundException("Shop not found"));
            String previous = shop.getLogoUrl();
            shopRepository.updateLogoUrl(shopId, url);
            if (url != null || previous != null) {
                activity.record(shopId, url != null ? ActivityAction.LOGO_CHANGED : ActivityAction.LOGO_REMOVED,
                        "SHOP", shopId, shop.getName());
                // The firm's address shows its logo from a cache (FirmHostResolver).
                accessEvents.shopChanged(shopId);
            }
            return previous;
        });
    }

    private record Image(byte[] bytes, String type, String ext) {}

    private Image read(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BadRequestException("Choose an image to upload.");
        if (file.getSize() > SupabaseStorageService.MAX_BYTES) throw new BadRequestException("Image must be 2 MB or smaller.");
        byte[] b;
        try {
            b = file.getBytes();
        } catch (IOException e) {
            throw new BadRequestException("Could not read the image.");
        }
        FileBytes.Photo photo = FileBytes.photo(b);
        if (photo == null) throw new BadRequestException("Use a PNG, JPG or WebP image.");
        // A small file can still open huge (a 20,000 x 20,000 PNG is about 1.5 MB): the bill PDF opens
        // the logo whole, so its size is read from the header and a huge one is refused before it's kept
        // (one whose header can't be read can't be opened there either: it shows the initials).
        int[] size = size(photo, b);
        if (size != null && (size[0] > MAX_SIDE || size[1] > MAX_SIDE || (long) size[0] * size[1] > MAX_PIXELS)) {
            throw new BadRequestException("Image must be at most " + MAX_SIDE + " x " + MAX_SIDE + " pixels.");
        }
        return new Image(b, photo.type, photo.extension);
    }

    /** The largest image taken, each way and in all (a 12 MP phone photo, 4032 x 3024, fits). */
    static final int MAX_SIDE = 5000;
    static final long MAX_PIXELS = 16_000_000L;

    /** Width and height from the image's header, without opening it; null when they can't be read. */
    static int[] size(FileBytes.Photo photo, byte[] b) {
        if (photo == FileBytes.Photo.WEBP) return webpSize(b);
        try (javax.imageio.stream.ImageInputStream in = javax.imageio.ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(b))) {
            if (in == null) return null;
            java.util.Iterator<javax.imageio.ImageReader> readers = javax.imageio.ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return new int[] {reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** A WebP's canvas size (VP8X, VP8L or plain VP8), which Java can't open itself. */
    private static int[] webpSize(byte[] b) {
        if (b.length < 30) return null;
        String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        switch (chunk) {
            case "VP8X":
                return new int[] {1 + u24(b, 24), 1 + u24(b, 27)};
            case "VP8L":
                if ((b[20] & 0xFF) != 0x2F) return null;
                long bits = (b[21] & 0xFFL) | (b[22] & 0xFFL) << 8 | (b[23] & 0xFFL) << 16 | (b[24] & 0xFFL) << 24;
                return new int[] {1 + (int) (bits & 0x3FFF), 1 + (int) ((bits >> 14) & 0x3FFF)};
            case "VP8 ":
                return new int[] {((b[26] & 0xFF) | (b[27] & 0xFF) << 8) & 0x3FFF, ((b[28] & 0xFF) | (b[29] & 0xFF) << 8) & 0x3FFF};
            default:
                return null;
        }
    }

    private static int u24(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16;
    }
}
