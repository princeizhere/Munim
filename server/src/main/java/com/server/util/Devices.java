package com.server.util;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * What device a request came from, in words an owner reads in the activity log: "Chrome on
 * Android", "Safari on iPhone". Only the browser's name and system: no version, no address.
 */
public final class Devices {

    private Devices() {
    }

    /** The current request's device, or null outside a request or for an unknown one. */
    public static String current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servlet) {
            return describe(servlet.getRequest().getHeader("User-Agent"));
        }
        return null;
    }

    public static String describe(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return null;
        String ua = userAgent.toLowerCase();
        String browser = ua.contains("edg/") ? "Edge"
                : ua.contains("samsungbrowser") ? "Samsung Internet"
                : ua.contains("opr/") || ua.contains("opera") ? "Opera"
                : ua.contains("firefox") || ua.contains("fxios") ? "Firefox"
                : ua.contains("chrome") || ua.contains("crios") ? "Chrome"
                : ua.contains("safari") ? "Safari"
                : null;
        String system = ua.contains("android") ? "Android"
                : ua.contains("iphone") ? "iPhone"
                : ua.contains("ipad") ? "iPad"
                : ua.contains("windows") ? "Windows"
                : ua.contains("mac os") || ua.contains("macintosh") ? "Mac"
                : ua.contains("linux") ? "Linux"
                : null;
        if (browser == null && system == null) return null;
        if (browser == null) return system;
        return system == null ? browser : browser + " on " + system;
    }
}
