package com.server.config;

import com.server.exception.GlobalExceptionHandler;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.WebRequest;

import java.util.Map;

/**
 * The body of an error that reaches the container's /error page instead of GlobalExceptionHandler:
 * a role rule's refusal (Spring Security's 403), an error inside a filter, a URL the firewall
 * rejects. Spring would answer with the HTTP reason phrase ("Forbidden", "Internal Server Error")
 * and the path; Munim answers with its own short words and nothing else (owner, 12 Nov 2026).
 */
@Component
public class MunimErrorAttributes extends DefaultErrorAttributes {

    @Override
    public Map<String, Object> getErrorAttributes(WebRequest request, ErrorAttributeOptions options) {
        Map<String, Object> body = super.getErrorAttributes(request, ErrorAttributeOptions.defaults());
        Object status = body.get("status");
        int code = status instanceof Integer i ? i : 500;
        body.put("error", GlobalExceptionHandler.plainFor(code));
        body.remove("path");
        body.remove("message");
        body.remove("trace");
        body.remove("exception");
        body.remove("errors");
        return body;
    }
}
