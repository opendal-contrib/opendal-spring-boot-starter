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

package io.github.opendal.spring.boot.autoconfigure;

import io.github.opendal.spring.boot.core.OpenDALTemplate;
import io.github.opendal.spring.boot.resource.OpenDALProtocolResolver;
import java.util.List;
import org.apache.opendal.AsyncExecutor;
import org.apache.opendal.AsyncOperator;
import org.apache.opendal.Operator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.lang.Nullable;

/**
 * Spring Boot auto-configuration for Apache OpenDAL.
 */
@AutoConfiguration(afterName = "org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration")
@ConditionalOnClass({Operator.class, AsyncOperator.class})
@ConditionalOnProperty(prefix = "opendal", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(OpenDALProperties.class)
public class OpenDALAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    @Conditional(OnExecutorThreadsConfiguredCondition.class)
    public AsyncExecutor opendalAsyncExecutor(OpenDALProperties properties) {
        Integer threads = properties.getExecutor().getThreads();
        if (threads == null || threads <= 0) {
            throw new IllegalArgumentException("'opendal.executor.threads' must be positive.");
        }
        return AsyncExecutor.createTokioExecutor(threads);
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenDALOperatorFactory opendalOperatorFactory(
            @Nullable AsyncExecutor executor, ObjectProvider<OpenDALOperatorCustomizer> customizersProvider) {
        List<OpenDALOperatorCustomizer> customizers =
                customizersProvider.orderedStream().toList();
        return new OpenDALOperatorFactory(executor, customizers);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean({AsyncOperator.class, Operator.class})
    @Conditional(OnDefaultOperatorConfiguredCondition.class)
    public AsyncOperator opendalAsyncOperator(OpenDALProperties properties, OpenDALOperatorFactory factory) {
        OpenDALProperties.ResolvedOperator resolved = properties.resolveDefaultOperator();
        if (resolved == null) {
            throw new IllegalStateException("No default OpenDAL operator configuration found.");
        }
        return factory.createAsyncOperator(resolved.getName(), resolved.getProperties());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(Operator.class)
    @ConditionalOnBean(AsyncOperator.class)
    public Operator opendalOperator(AsyncOperator asyncOperator) {
        return asyncOperator.blocking();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public OpenDALOperatorRegistry opendalOperatorRegistry(
            OpenDALProperties properties,
            OpenDALOperatorFactory factory,
            @Nullable Operator defaultOperator,
            @Nullable AsyncOperator defaultAsyncOperator) {
        return new OpenDALOperatorRegistry(properties, factory, defaultOperator, defaultAsyncOperator);
    }

    @Bean
    @ConditionalOnMissingBean
    public static OpenDALProtocolResolver opendalProtocolResolver() {
        return new OpenDALProtocolResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenDALTemplate openDALTemplate(
            @Nullable Operator defaultOperator, OpenDALOperatorRegistry opendalOperatorRegistry) {
        return new OpenDALTemplate(defaultOperator, opendalOperatorRegistry);
    }
}
