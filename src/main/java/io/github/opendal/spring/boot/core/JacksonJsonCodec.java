/*
 * Copyright 2026 opendal-contrib authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.github.opendal.spring.boot.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.lang.Nullable;

/**
 * Jackson-backed {@link JsonCodec} loaded only when {@code jackson-databind} is on the classpath.
 */
final class JacksonJsonCodec implements JsonCodec {

    private final ObjectProvider<ObjectMapper> objectMapperProvider;

    @Nullable
    private volatile ObjectMapper resolvedMapper;

    private JacksonJsonCodec(ObjectProvider<ObjectMapper> objectMapperProvider) {
        this.objectMapperProvider = objectMapperProvider;
    }

    static JsonCodec fromBeanFactory(BeanFactory beanFactory) {
        return new JacksonJsonCodec(beanFactory.getBeanProvider(ObjectMapper.class));
    }

    @Override
    public void ensureAvailable() {
        requireObjectMapper();
    }

    @Override
    public byte[] serialize(Object value) {
        ObjectMapper mapper = requireObjectMapper();
        try {
            return mapper.writeValueAsBytes(value);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "Failed to serialize object of type " + value.getClass().getName() + " to JSON", ex);
        }
    }

    @Override
    public <T> T deserialize(byte[] content, Class<T> type) {
        ObjectMapper mapper = requireObjectMapper();
        try {
            return mapper.readValue(content, type);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to deserialize JSON content into " + type.getName(), ex);
        }
    }

    private ObjectMapper requireObjectMapper() {
        ObjectMapper mapper = this.resolvedMapper;
        if (mapper != null) {
            return mapper;
        }
        mapper = this.objectMapperProvider.getIfUnique();
        if (mapper == null) {
            throw new IllegalStateException("No unique Jackson ObjectMapper bean is available in the Spring context; "
                    + "configure a single or @Primary ObjectMapper bean to use JSON store/read operations.");
        }
        this.resolvedMapper = mapper;
        return mapper;
    }
}
