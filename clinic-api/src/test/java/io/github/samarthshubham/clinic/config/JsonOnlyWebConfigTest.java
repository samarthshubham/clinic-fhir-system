package io.github.samarthshubham.clinic.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.xml.MappingJackson2XmlHttpMessageConverter;

class JsonOnlyWebConfigTest {

  @Test
  void responsesAreNeverWrittenAsXml() {
    List<HttpMessageConverter<?>> converters =
        new ArrayList<>(
            List.of(
                new MappingJackson2XmlHttpMessageConverter(),
                new MappingJackson2HttpMessageConverter()));

    new JsonOnlyWebConfig().extendMessageConverters(converters);

    assertThat(converters).singleElement().isInstanceOf(MappingJackson2HttpMessageConverter.class);
  }
}
