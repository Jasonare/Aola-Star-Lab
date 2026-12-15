package com.aola.lab;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 动态页面默认不缓存未读通知徽标，但不覆盖图片、文件等接口显式设置的缓存头。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public void postHandle(HttpServletRequest request, HttpServletResponse response, Object handler,
                    ModelAndView modelAndView) {
                if (modelAndView != null && !response.isCommitted()
                        && response.getHeader(HttpHeaders.CACHE_CONTROL) == null) {
                    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                }
            }
        }).addPathPatterns("/**");
    }
}
