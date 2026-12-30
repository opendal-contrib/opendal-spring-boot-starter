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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import io.github.opendal.spring.boot.autoconfigure.OpenDALAutoConfiguration;
import io.github.opendal.spring.boot.autoconfigure.OpenDALOperatorRegistry;
import io.github.opendal.spring.boot.resource.OpenDALResource;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.opendal.OpenDALException;
import org.apache.opendal.Operator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

class OpenDALTemplateTest {

    public record UserProfile(String userName, int score, Instant updatedAt) {}

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, OpenDALAutoConfiguration.class));

    @Test
    void streamsUploadLazilyDownloadsAndLeavesInputStreamOpen(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues("opendal.scheme=fs", "opendal.options.root=" + tempDir.toAbsolutePath())
                .run(context -> {
                    OpenDALTemplate template = context.getBean(OpenDALTemplate.class);
                    Operator operator = context.getBean(Operator.class);
                    assertThat(template.getOperator()).isSameAs(operator);

                    // Lazy download does not touch storage until read/inspected.
                    OpenDALResource lazyHandle = template.download("/blobs/./payload.bin");
                    assertThat(lazyHandle.getPath()).isEqualTo("blobs/payload.bin");
                    assertThat(lazyHandle.getOperatorName()).isNull();
                    assertThat(lazyHandle.getURI()).isEqualTo(URI.create("opendal://blobs/payload.bin"));
                    assertThat(lazyHandle.exists()).isFalse();
                    assertThatThrownBy(lazyHandle::getInputStream).isInstanceOf(FileNotFoundException.class);

                    // Multi-chunk streaming payload (> 16 KB OperatorOutputStream buffer).
                    byte[] payload = new byte[48_000];
                    Arrays.fill(payload, (byte) 'k');
                    payload[0] = 'S';
                    payload[payload.length - 1] = 'E';

                    TrackableInputStream source = new TrackableInputStream(payload, -1, null);
                    OpenDALResource uploaded = template.upload("/blobs//./payload.bin", source);

                    assertThat(source.isClosed()).isFalse();
                    assertThat(uploaded.getPath()).isEqualTo("blobs/payload.bin");
                    assertThat(uploaded.getOperatorName()).isNull();
                    assertThat(uploaded.getURI()).isEqualTo(URI.create("opendal://blobs/payload.bin"));
                    assertThat(uploaded.exists()).isTrue();
                    assertThat(lazyHandle.exists()).isTrue();

                    try (InputStream in = template.download("blobs/payload.bin").getInputStream()) {
                        assertThat(in.readAllBytes()).isEqualTo(payload);
                    }
                });
    }

    @Test
    void abortsOutputPreservesFailureAndKeepsSourceOpenWhenUploadFailsMidStream(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues(
                        "opendal.scheme=memory",
                        "opendal.operators.disk.scheme=fs",
                        "opendal.operators.disk.options.root=" + tempDir.toAbsolutePath())
                .run(context -> {
                    OpenDALTemplate memoryTemplate = context.getBean(OpenDALTemplate.class);
                    OpenDALTemplate diskTemplate = memoryTemplate.forOperator("disk");

                    // Case 1: Checked IOException after buffered bytes (< 16 KB) on memory backend.
                    IOException ioFailure = new IOException("source read failed after 4KB");
                    byte[] smallPrefix = new byte[8_192];
                    Arrays.fill(smallPrefix, (byte) 'a');
                    TrackableInputStream failingIoStream = new TrackableInputStream(smallPrefix, 4_096, ioFailure);

                    assertThatThrownBy(() -> memoryTemplate.upload("partial/buffered.bin", failingIoStream))
                            .isInstanceOf(UncheckedIOException.class)
                            .hasCause(ioFailure);
                    assertThat(failingIoStream.isClosed()).isFalse();
                    assertThat(memoryTemplate.download("partial/buffered.bin").exists())
                            .isFalse();

                    // Case 2: Checked IOException after multiple native flushes (> 16 KB) on memory backend
                    // (which only commits on writer close) and on fs backend (where abort() discards the
                    // buffered tail and attaches backend Unsupported cleanup as a suppressed exception).
                    IOException flushedIoFailure = new IOException("memory source failed after 36KB");
                    byte[] largePrefix = new byte[48_000];
                    Arrays.fill(largePrefix, (byte) 'b');
                    TrackableInputStream failingFlushedMemoryStream =
                            new TrackableInputStream(largePrefix, 36_000, flushedIoFailure);

                    assertThatThrownBy(() -> memoryTemplate.upload("partial/flushed.bin", failingFlushedMemoryStream))
                            .isInstanceOf(UncheckedIOException.class)
                            .hasCause(flushedIoFailure);
                    assertThat(failingFlushedMemoryStream.isClosed()).isFalse();
                    assertThat(memoryTemplate.download("partial/flushed.bin").exists())
                            .isFalse();

                    IOException fsIoFailure = new IOException("disk source failed after 36KB");
                    TrackableInputStream failingFsStream = new TrackableInputStream(largePrefix, 36_000, fsIoFailure);

                    assertThatThrownBy(() -> diskTemplate.upload("partial/flushed.bin", failingFsStream))
                            .isInstanceOf(UncheckedIOException.class)
                            .hasCause(fsIoFailure);
                    assertThat(failingFsStream.isClosed()).isFalse();
                    // Buffered tail (36,000 - 32,768 = 3,232 bytes) was discarded by abort() rather than flushed on
                    // close().
                    assertThat(diskTemplate.download("partial/flushed.bin").contentLength())
                            .isLessThan(36_000L);

                    // Case 3: RuntimeException from source stream is rethrown directly without wrapping.
                    IllegalStateException runtimeFailure = new IllegalStateException("corrupt upstream chunk");
                    TrackableInputStream failingRuntimeStream =
                            new TrackableInputStream(smallPrefix, 2_048, runtimeFailure);

                    assertThatThrownBy(() -> memoryTemplate.upload("partial/runtime.bin", failingRuntimeStream))
                            .isSameAs(runtimeFailure);
                    assertThat(failingRuntimeStream.isClosed()).isFalse();
                    assertThat(memoryTemplate.download("partial/runtime.bin").exists())
                            .isFalse();
                });
    }

    @Test
    void storesAndReadsJsonAndSharesConfiguredObjectMapperAcrossNamedTemplates() {
        contextRunner
                .withPropertyValues("opendal.scheme=memory", "opendal.operators.archive.scheme=memory")
                .withUserConfiguration(SnakeCaseJacksonConfig.class)
                .run(context -> {
                    OpenDALTemplate defaultTemplate = context.getBean(OpenDALTemplate.class);
                    OpenDALTemplate archiveTemplate = defaultTemplate.forOperator("archive");
                    assertThat(defaultTemplate.forOperator("archive")).isSameAs(archiveTemplate);

                    UserProfile alice = new UserProfile("Alice", 42, Instant.parse("2026-12-30T06:00:00Z"));
                    OpenDALResource defaultRes = defaultTemplate.store("/users/./alice.json", alice);
                    assertThat(defaultRes.getPath()).isEqualTo("users/alice.json");
                    assertThat(defaultRes.getOperatorName()).isNull();
                    assertThat(defaultRes.getURI()).isEqualTo(URI.create("opendal://users/alice.json"));
                    assertThat(defaultRes.getContentAsString(StandardCharsets.UTF_8))
                            .contains("\"user_name\":\"Alice\"");
                    assertThat(defaultTemplate.read("/users//alice.json", UserProfile.class))
                            .isEqualTo(alice);

                    UserProfile bob = new UserProfile("Bob", 99, Instant.parse("2026-12-30T07:00:00Z"));
                    OpenDALResource archiveRes = archiveTemplate.store("/snapshots/./bob.json", bob);
                    assertThat(archiveRes.getPath()).isEqualTo("snapshots/bob.json");
                    assertThat(archiveRes.getOperatorName()).isEqualTo("archive");
                    assertThat(archiveRes.getURI()).isEqualTo(URI.create("opendal+archive://snapshots/bob.json"));
                    assertThat(archiveRes.getContentAsString(StandardCharsets.UTF_8))
                            .contains("\"user_name\":\"Bob\"");
                    assertThat(archiveTemplate.read("snapshots/bob.json", UserProfile.class))
                            .isEqualTo(bob);

                    assertThat(defaultTemplate.download("snapshots/bob.json").exists())
                            .isFalse();
                    assertThatThrownBy(() -> defaultTemplate.read("users/missing.json", UserProfile.class))
                            .isInstanceOf(OpenDALException.class)
                            .extracting(ex -> ((OpenDALException) ex).getCode())
                            .isEqualTo(OpenDALException.Code.NotFound);
                });
    }

    @Test
    void supportsRegistryWithOnlyNamedOperatorsAndNoDefaultOperatorBean() {
        contextRunner
                .withPropertyValues(
                        "opendal.operators.primary.scheme=memory", "opendal.operators.archive.scheme=memory")
                .withUserConfiguration(SnakeCaseJacksonConfig.class)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(Operator.class);
                    assertThat(context).hasSingleBean(OpenDALOperatorRegistry.class);
                    assertThat(context).hasSingleBean(OpenDALTemplate.class);

                    OpenDALTemplate rootTemplate = context.getBean(OpenDALTemplate.class);
                    assertThatThrownBy(rootTemplate::getOperator)
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("No default OpenDAL Operator");
                    assertThatThrownBy(() -> rootTemplate.download("a.txt")).isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(() -> rootTemplate.upload("a.txt", new ByteArrayInputStream(new byte[] {1})))
                            .isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(
                                    () -> rootTemplate.store("a.json", new UserProfile("NoDefault", 1, Instant.EPOCH)))
                            .isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(() -> rootTemplate.read("a.json", UserProfile.class))
                            .isInstanceOf(IllegalStateException.class);

                    // Named templates work without any default Operator bean.
                    OpenDALTemplate archive = rootTemplate.forOperator("archive");
                    OpenDALResource uploaded = archive.upload(
                            "/raw/hello.txt", new ByteArrayInputStream("named-only".getBytes(StandardCharsets.UTF_8)));
                    assertThat(uploaded.getPath()).isEqualTo("raw/hello.txt");
                    assertThat(uploaded.getOperatorName()).isEqualTo("archive");
                    assertThat(uploaded.getURI()).isEqualTo(URI.create("opendal+archive://raw/hello.txt"));
                    assertThat(archive.download("raw/hello.txt").getContentAsString(StandardCharsets.UTF_8))
                            .isEqualTo("named-only");

                    UserProfile profile = new UserProfile("NamedUser", 88, Instant.EPOCH);
                    OpenDALResource stored = archive.store("profiles/u1.json", profile);
                    assertThat(stored.getOperatorName()).isEqualTo("archive");
                    assertThat(stored.getContentAsString(StandardCharsets.UTF_8))
                            .contains("\"user_name\":\"NamedUser\"");
                    assertThat(archive.read("profiles/u1.json", UserProfile.class))
                            .isEqualTo(profile);

                    // Programmatic construction directly from a named-only registry also works.
                    OpenDALOperatorRegistry registry = context.getBean(OpenDALOperatorRegistry.class);
                    OpenDALTemplate manualTemplate = new OpenDALTemplate(registry);
                    assertThat(manualTemplate
                                    .forOperator("archive")
                                    .download("raw/hello.txt")
                                    .getContentAsString(StandardCharsets.UTF_8))
                            .isEqualTo("named-only");
                    assertThatThrownBy(() ->
                                    manualTemplate.forOperator("archive").read("profiles/u1.json", UserProfile.class))
                            .isInstanceOf(IllegalStateException.class);
                });
    }

    @Test
    void failsOnlyJsonCallsWithIllegalStateExceptionWhenJacksonOrMapperAbsent() {
        // 1. Jackson completely absent from classpath.
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OpenDALAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("com.fasterxml.jackson"))
                .withPropertyValues("opendal.scheme=memory", "opendal.operators.archive.scheme=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenDALTemplate template = context.getBean(OpenDALTemplate.class);
                    verifyStreamingWorksAndJsonThrowsIllegalState(template);
                    verifyStreamingWorksAndJsonThrowsIllegalState(template.forOperator("archive"));
                });

        // 2. Jackson on classpath, but no ObjectMapper bean configured in context (including named-only registry).
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OpenDALAutoConfiguration.class))
                .withPropertyValues("opendal.scheme=memory", "opendal.operators.archive.scheme=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenDALTemplate template = context.getBean(OpenDALTemplate.class);
                    verifyStreamingWorksAndJsonThrowsIllegalState(template);
                    verifyStreamingWorksAndJsonThrowsIllegalState(template.forOperator("archive"));
                });

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OpenDALAutoConfiguration.class))
                .withPropertyValues("opendal.operators.archive.scheme=memory")
                .run(context -> assertThatThrownBy(() -> context.getBean(OpenDALTemplate.class)
                                .forOperator("archive")
                                .read("missing.json", String.class))
                        .isInstanceOf(IllegalStateException.class));

        // 3. Multiple non-primary ObjectMapper beans (no unique mapper).
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OpenDALAutoConfiguration.class))
                .withUserConfiguration(TwoNonPrimaryObjectMappersConfig.class)
                .withPropertyValues("opendal.scheme=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenDALTemplate template = context.getBean(OpenDALTemplate.class);
                    verifyStreamingWorksAndJsonThrowsIllegalState(template);
                });

        // 4. Multiple ObjectMapper beans with one @Primary uses the primary mapper.
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OpenDALAutoConfiguration.class))
                .withUserConfiguration(PrimaryAndSecondaryObjectMappersConfig.class)
                .withPropertyValues("opendal.scheme=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenDALTemplate template = context.getBean(OpenDALTemplate.class);
                    UserProfile profile = new UserProfile("Eli", 15, Instant.EPOCH);
                    OpenDALResource stored = template.store("users/eli.json", profile);
                    assertThat(stored.getContentAsString(StandardCharsets.UTF_8))
                            .contains("\"user_name\":\"Eli\"");
                    assertThat(template.read("users/eli.json", UserProfile.class))
                            .isEqualTo(profile);
                });
    }

    @Test
    void validatesStandaloneOperatorTemplateAndPathConstraints() throws IOException {
        try (Operator operator = Operator.of("memory", Map.of())) {
            OpenDALTemplate standalone = new OpenDALTemplate(operator);
            standalone.upload("plain.txt", new ByteArrayInputStream("standalone".getBytes(StandardCharsets.UTF_8)));
            assertThat(standalone.download("plain.txt").getContentAsString(StandardCharsets.UTF_8))
                    .isEqualTo("standalone");

            assertThatThrownBy(() -> standalone.forOperator("any"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No OpenDALOperatorRegistry");
            assertThatThrownBy(() -> standalone.store("x.json", Map.of("k", "v")))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> standalone.upload("", new ByteArrayInputStream(new byte[0])))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> standalone.upload("dir/", new ByteArrayInputStream(new byte[0])))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> standalone.download("../escape.txt")).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new OpenDALTemplate(null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    private static void verifyStreamingWorksAndJsonThrowsIllegalState(OpenDALTemplate template) throws IOException {
        OpenDALResource resource =
                template.upload("raw/greeting.txt", new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));
        assertThat(resource.exists()).isTrue();
        assertThat(template.download("raw/greeting.txt").getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("hello");

        UserProfile sample = new UserProfile("NoMapper", 1, Instant.EPOCH);
        assertThatThrownBy(() -> template.store("users/sample.json", sample)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> template.read("raw/greeting.txt", UserProfile.class))
                .isInstanceOf(IllegalStateException.class);
        // Must fail with IllegalStateException before performing storage I/O (not OpenDALException NotFound).
        assertThatThrownBy(() -> template.read("users/missing.json", UserProfile.class))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> template.read("users/missing.json", String.class))
                .isInstanceOf(IllegalStateException.class);
    }

    private static final class TrackableInputStream extends InputStream {

        private final byte[] data;
        private final int failAtOffset;
        private final Throwable failure;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private int position = 0;

        private TrackableInputStream(byte[] data, int failAtOffset, Throwable failure) {
            this.data = data;
            this.failAtOffset = failAtOffset;
            this.failure = failure;
        }

        boolean isClosed() {
            return closed.get();
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == -1 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (failAtOffset >= 0 && position >= failAtOffset) {
                throwFailure();
            }
            if (position >= data.length) {
                return -1;
            }
            int limit = failAtOffset >= 0 ? Math.min(data.length, failAtOffset) : data.length;
            int toCopy = Math.min(len, limit - position);
            if (toCopy <= 0) {
                throwFailure();
            }
            System.arraycopy(data, position, b, off, toCopy);
            position += toCopy;
            return toCopy;
        }

        private void throwFailure() throws IOException {
            if (failure instanceof IOException ioEx) {
                throw ioEx;
            }
            if (failure instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            if (failure instanceof Error err) {
                throw err;
            }
            throw new IOException(failure);
        }

        @Override
        public void close() {
            closed.set(true);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SnakeCaseJacksonConfig {

        @Bean
        ObjectMapper customObjectMapper() {
            return new ObjectMapper()
                    .findAndRegisterModules()
                    .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoNonPrimaryObjectMappersConfig {

        @Bean
        ObjectMapper firstObjectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        ObjectMapper secondObjectMapper() {
            return new ObjectMapper()
                    .findAndRegisterModules()
                    .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PrimaryAndSecondaryObjectMappersConfig {

        @Bean
        @Primary
        ObjectMapper primarySnakeCaseMapper() {
            return new ObjectMapper()
                    .findAndRegisterModules()
                    .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        }

        @Bean
        ObjectMapper secondaryCamelCaseMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }
}
