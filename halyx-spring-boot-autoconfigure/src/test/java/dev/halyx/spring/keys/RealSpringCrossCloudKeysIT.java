/*
 * Copyright 2026 Kamran Zafar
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
package dev.halyx.spring.keys;

import dev.halyx.spring.autoconfigure.HalyxAutoConfiguration;
import dev.halyx.spring.autoconfigure.reactor.HalyxReactorAutoConfiguration;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The cross-cloud key tests on real clouds, on Boot 3.5 and 4: the {@code tck-data} key on each of two or three of
 * AWS KMS, Azure Key Vault and Google Cloud KMS, each behind its own provider in one application. Runs only with
 * {@code -Dhalyx.real.spring.cross-cloud-keys=true}, from cloud-testing/scripts/cross-cloud-keys.sh, which passes:
 * <ul>
 *   <li>{@code halyx.real.spring.cross-cloud-clouds}: the clouds, comma-separated (default {@code aws,azure,gcp});</li>
 *   <li>{@code halyx.real.spring.aws-region}: where the AWS keys are;</li>
 *   <li>{@code halyx.real.spring.azure-vault-url}: the Azure keys' Key Vault;</li>
 *   <li>{@code halyx.real.spring.gcp-project} and {@code .gcp-key-ring}: the Google Cloud keys' global key ring.</li>
 * </ul>
 * The keys are the long-lived ones in cloud-testing/infra/&lt;cloud&gt;/keys, or keys the script made for the run.
 * Sealing and opening create nothing in any cloud.
 */
@EnabledIfSystemProperty(named = "halyx.real.spring.cross-cloud-keys", matches = "true")
class RealSpringCrossCloudKeysIT extends AbstractCrossCloudKeys {

    private static String property(String name) {
        return System.getProperty("halyx.real.spring." + name, "");
    }

    @Override
    protected List<String> clouds() {
        String clouds = property("cross-cloud-clouds");
        return Arrays.stream((clouds.isBlank() ? "aws,azure,gcp" : clouds).split(","))
                .map(String::trim).filter(cloud -> !cloud.isEmpty()).toList();
    }

    @Override
    protected ApplicationContextRunner runner() {
        List<String> properties = new ArrayList<>();
        for (String cloud : clouds()) {
            properties.add("halyx.providers." + cloud + ".type=" + cloud);
            properties.add("halyx.key-stores." + cloud + "keys.provider=" + cloud);
            properties.add("halyx.key-stores." + cloud + "keys.prefix=tck-");
            properties.add("halyx.keys.on" + cloud + ".store=" + cloud + "keys");
            properties.add("halyx.keys.on" + cloud + ".name=data");
            properties.add("halyx.keys.on" + cloud + ".check-on-startup=true");
            switch (cloud) {
                case "aws" -> properties.add("halyx.providers.aws.region=" + property("aws-region"));
                case "azure" -> properties.add("halyx.key-stores.azurekeys.location=" + property("azure-vault-url"));
                case "gcp" -> {
                    properties.add("halyx.providers.gcp.properties.gcp.project-id=" + property("gcp-project"));
                    properties.add("halyx.key-stores.gcpkeys.location=" + property("gcp-key-ring"));
                }
                default -> throw new IllegalArgumentException("Unknown cloud " + cloud + ": use aws, azure or gcp");
            }
        }
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HalyxAutoConfiguration.class,
                        HalyxReactorAutoConfiguration.class))
                .withPropertyValues(properties.toArray(String[]::new));
    }
}
