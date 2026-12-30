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

import io.github.opendal.spring.boot.autoconfigure.OpenDALOperatorRegistry;
import io.github.opendal.spring.boot.resource.OpenDALResource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.opendal.Operator;
import org.apache.opendal.OperatorOutputStream;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.lang.Nullable;
import org.springframework.util.ClassUtils;

/**
 * Synchronous convenience template for streaming raw content and reading or storing JSON objects
 * across default and named Apache OpenDAL {@link Operator} backends.
 */
public class OpenDALTemplate implements BeanFactoryAware {

    private static final String OBJECT_MAPPER_CLASS_NAME = "com.fasterxml.jackson.databind.ObjectMapper";

    @Nullable
    private final Operator operator;

    @Nullable
    private final String operatorName;

    @Nullable
    private final OpenDALOperatorRegistry registry;

    private final Map<String, OpenDALTemplate> namedTemplates;

    @Nullable
    private volatile JsonCodec jsonCodec;

    /**
     * Creates a template bound to a single default {@link Operator}.
     */
    public OpenDALTemplate(Operator operator) {
        this(Objects.requireNonNull(operator, "operator"), null, null, null, new ConcurrentHashMap<>());
    }

    /**
     * Creates a template backed by an {@link OpenDALOperatorRegistry}, supporting both an optional
     * default {@link Operator} and named operators via {@link #forOperator(String)}.
     */
    public OpenDALTemplate(OpenDALOperatorRegistry registry) {
        this(
                Objects.requireNonNull(registry, "registry")
                        .findDefaultOperator()
                        .orElse(null),
                null,
                registry,
                null,
                new ConcurrentHashMap<>());
    }

    /**
     * Creates a template backed by an optional default {@link Operator} and an optional
     * {@link OpenDALOperatorRegistry}. At least one of {@code operator} or {@code registry}
     * must be non-null.
     */
    public OpenDALTemplate(@Nullable Operator operator, @Nullable OpenDALOperatorRegistry registry) {
        this(resolveInitialOperator(operator, registry), null, registry, null, new ConcurrentHashMap<>());
    }

    private OpenDALTemplate(
            @Nullable Operator operator,
            @Nullable String operatorName,
            @Nullable OpenDALOperatorRegistry registry,
            @Nullable JsonCodec jsonCodec,
            Map<String, OpenDALTemplate> namedTemplates) {
        this.operator = operator;
        this.operatorName = operatorName;
        this.registry = registry;
        this.jsonCodec = jsonCodec;
        this.namedTemplates = namedTemplates;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        ClassLoader classLoader = beanFactory instanceof ConfigurableBeanFactory configurable
                ? configurable.getBeanClassLoader()
                : OpenDALTemplate.class.getClassLoader();
        JsonCodec resolvedCodec = ClassUtils.isPresent(OBJECT_MAPPER_CLASS_NAME, classLoader)
                ? JacksonJsonCodec.fromBeanFactory(beanFactory)
                : null;
        this.jsonCodec = resolvedCodec;
        for (OpenDALTemplate named : namedTemplates.values()) {
            named.jsonCodec = resolvedCodec;
        }
    }

    /**
     * Returns the bound blocking {@link Operator}, throwing if no default operator is configured.
     */
    public Operator getOperator() {
        return requireOperator();
    }

    /**
     * Returns a template bound to the named operator registered under {@code opendal.operators.<name>}.
     */
    public OpenDALTemplate forOperator(String operatorName) {
        Objects.requireNonNull(operatorName, "operatorName");
        if (registry == null) {
            throw new IllegalStateException(
                    "No OpenDALOperatorRegistry is attached to this OpenDALTemplate to resolve named operator '"
                            + operatorName
                            + "'.");
        }
        return namedTemplates.computeIfAbsent(operatorName, name -> {
            Operator namedOp = registry.getOperator(name);
            return new OpenDALTemplate(namedOp, name, registry, this.jsonCodec, namedTemplates);
        });
    }

    /**
     * Streams data from {@code inputStream} into the target {@code path} without closing {@code inputStream},
     * returning an {@link OpenDALResource} with the normalized path and logical operator name.
     *
     * <p>If reading from {@code inputStream} or writing fails mid-stream, the underlying
     * {@link OperatorOutputStream} is aborted before closing so uncommitted partial data is discarded.</p>
     */
    public OpenDALResource upload(String path, InputStream inputStream) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(inputStream, "inputStream");
        Operator targetOperator = requireOperator();
        OpenDALResource resource = createWritableResource(targetOperator, path);

        OperatorOutputStream outputStream = targetOperator.createOutputStream(resource.getPath());
        Throwable copyFailure = null;
        try {
            inputStream.transferTo(outputStream);
        } catch (Throwable ex) {
            copyFailure = ex;
            try {
                outputStream.abort();
            } catch (Throwable abortEx) {
                if (abortEx != ex) {
                    ex.addSuppressed(abortEx);
                }
            }
        } finally {
            if (copyFailure == null) {
                outputStream.close();
            } else {
                try {
                    outputStream.close();
                } catch (Throwable closeEx) {
                    if (closeEx != copyFailure) {
                        copyFailure.addSuppressed(closeEx);
                    }
                }
            }
        }

        if (copyFailure != null) {
            throw propagateUploadFailure(resource, copyFailure);
        }
        return resource;
    }

    /**
     * Lazily returns an {@link OpenDALResource} handle for {@code path} with the normalized path
     * and logical operator name without performing immediate storage I/O.
     */
    public OpenDALResource download(String path) {
        Objects.requireNonNull(path, "path");
        return new OpenDALResource(requireOperator(), path, operatorName);
    }

    /**
     * Serializes {@code object} as JSON using Spring's configured {@code ObjectMapper} and writes it
     * to {@code path}, returning an {@link OpenDALResource} with the normalized path and logical operator name.
     *
     * @throws IllegalStateException if Jackson or Spring's {@code ObjectMapper} is not available
     */
    public OpenDALResource store(String path, Object object) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(object, "object");
        Operator targetOperator = requireOperator();
        OpenDALResource resource = createWritableResource(targetOperator, path);
        byte[] payload = requireJsonCodec().serialize(object);
        targetOperator.write(resource.getPath(), payload);
        return resource;
    }

    /**
     * Reads JSON content from {@code path} and deserializes it into {@code clazz} using Spring's
     * configured {@code ObjectMapper}.
     *
     * @throws IllegalStateException if Jackson or Spring's {@code ObjectMapper} is not available
     */
    public <T> T read(String path, Class<T> clazz) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(clazz, "clazz");
        Operator targetOperator = requireOperator();
        OpenDALResource resource = new OpenDALResource(targetOperator, path, operatorName);
        String normalizedPath = resource.getPath();
        if (normalizedPath.isEmpty() || normalizedPath.endsWith("/")) {
            throw new IllegalArgumentException(
                    "Cannot read JSON object from directory or empty path: " + resource.getDescription());
        }
        JsonCodec codec = requireJsonCodec();
        byte[] content = targetOperator.read(normalizedPath);
        return codec.deserialize(content, clazz);
    }

    private Operator requireOperator() {
        if (operator == null) {
            throw new IllegalStateException("No default OpenDAL Operator is available. Configure 'opendal.scheme', "
                    + "'opendal.default-operator', register an Operator bean, or select a named operator via "
                    + "forOperator(name).");
        }
        return operator;
    }

    private JsonCodec requireJsonCodec() {
        JsonCodec codec = this.jsonCodec;
        if (codec == null) {
            throw new IllegalStateException(
                    "Jackson ObjectMapper is not available; add com.fasterxml.jackson.core:jackson-databind "
                            + "and configure an ObjectMapper bean to use JSON store/read operations.");
        }
        codec.ensureAvailable();
        return codec;
    }

    private OpenDALResource createWritableResource(Operator targetOperator, String rawPath) {
        OpenDALResource resource = new OpenDALResource(targetOperator, rawPath, operatorName);
        String normalizedPath = resource.getPath();
        if (normalizedPath.isEmpty() || normalizedPath.endsWith("/")) {
            throw new IllegalArgumentException(
                    "Cannot write object to directory or empty path: " + resource.getDescription());
        }
        return resource;
    }

    private static RuntimeException propagateUploadFailure(OpenDALResource resource, Throwable failure) {
        if (failure instanceof RuntimeException runtimeEx) {
            return runtimeEx;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof IOException ioEx) {
            return new UncheckedIOException("Failed to upload stream to " + resource.getDescription(), ioEx);
        }
        return new IllegalStateException("Failed to upload stream to " + resource.getDescription(), failure);
    }

    @Nullable
    private static Operator resolveInitialOperator(
            @Nullable Operator operator, @Nullable OpenDALOperatorRegistry registry) {
        if (operator == null && registry == null) {
            throw new IllegalArgumentException("Either an Operator or an OpenDALOperatorRegistry must be provided.");
        }
        if (operator != null) {
            return operator;
        }
        return registry.findDefaultOperator().orElse(null);
    }
}
