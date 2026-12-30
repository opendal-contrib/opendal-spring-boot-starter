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

package io.github.opendal.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.opendal.spring.boot.actuator.OpenDALHealthIndicator;
import io.github.opendal.spring.boot.autoconfigure.OpenDALOperatorRegistry;
import io.github.opendal.spring.boot.core.OpenDALTemplate;
import io.github.opendal.spring.boot.resource.OpenDALResource;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.apache.opendal.AsyncOperator;
import org.apache.opendal.Operator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.WritableResource;

@SpringBootTest(
        classes = OpenDALSpringBootIntegrationTest.TestApplication.class,
        properties = {
            "opendal.scheme=memory",
            "opendal.layers.retry.enabled=true",
            "opendal.operators.secondary.scheme=memory"
        })
class OpenDALSpringBootIntegrationTest {

    @Autowired
    private Operator operator;

    @Autowired
    private AsyncOperator asyncOperator;

    @Autowired
    private OpenDALOperatorRegistry registry;

    @Autowired
    private OpenDALHealthIndicator healthIndicator;

    @Autowired
    private OpenDALTemplate openDALTemplate;

    @Value("opendal://integration/welcome.txt")
    private Resource defaultResource;

    @Value("opendal+secondary://integration/backup.txt")
    private Resource secondaryResource;

    @Test
    void endToEndSpringBootAutoDiscoveryWorks() throws Exception {
        assertThat(defaultResource).isInstanceOf(OpenDALResource.class);
        assertThat(secondaryResource).isInstanceOf(OpenDALResource.class);

        try (OutputStream out = ((WritableResource) defaultResource).getOutputStream()) {
            out.write("spring-boot-e2e".getBytes(StandardCharsets.UTF_8));
        }

        assertThat(new String(operator.read("integration/welcome.txt"), StandardCharsets.UTF_8))
                .isEqualTo("spring-boot-e2e");
        assertThat(new String(asyncOperator.read("integration/welcome.txt").join(), StandardCharsets.UTF_8))
                .isEqualTo("spring-boot-e2e");

        openDALTemplate
                .forOperator("secondary")
                .upload(
                        "integration/backup.txt",
                        new ByteArrayInputStream("backup-content".getBytes(StandardCharsets.UTF_8)));
        assertThat(secondaryResource.getContentAsString(StandardCharsets.UTF_8)).isEqualTo("backup-content");
        assertThat(registry.getOperator("secondary").read("integration/backup.txt"))
                .isEqualTo("backup-content".getBytes(StandardCharsets.UTF_8));

        SampleRecord record = new SampleRecord("boot-e2e", Instant.parse("2026-12-28T00:00:00Z"));
        OpenDALResource stored = openDALTemplate.store("integration/record.json", record);
        assertThat(stored.getPath()).isEqualTo("integration/record.json");
        assertThat(openDALTemplate.read("integration/record.json", SampleRecord.class))
                .isEqualTo(record);

        assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.UP);
    }

    record SampleRecord(String name, Instant createdAt) {}

    @SpringBootApplication
    static class TestApplication {}
}
