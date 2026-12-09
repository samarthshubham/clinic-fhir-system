package io.github.samarthshubham.clinic.config;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.xml.MappingJackson2XmlHttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The CQL engine needs jackson-dataformat-xml to read its model files, which would otherwise make
 * Spring MVC answer {@code Accept: *}{@code /*} requests with XML.
 */
@Configuration(proxyBeanMethods = false)
public class JsonOnlyWebConfig implements WebMvcConfigurer {

  @Override
  public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
    converters.removeIf(MappingJackson2XmlHttpMessageConverter.class::isInstance);
  }
}
