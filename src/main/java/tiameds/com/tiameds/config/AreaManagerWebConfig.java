package tiameds.com.tiameds.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tiameds.com.tiameds.filter.AreaManagerLabAccessInterceptor;

@Configuration
public class AreaManagerWebConfig implements WebMvcConfigurer {

    private final AreaManagerLabAccessInterceptor labAccessInterceptor;

    public AreaManagerWebConfig(AreaManagerLabAccessInterceptor labAccessInterceptor) {
        this.labAccessInterceptor = labAccessInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(labAccessInterceptor);
    }
}
