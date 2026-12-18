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

import com.azure.core.credential.AccessToken;
import com.azure.security.keyvault.keys.KeyClientBuilder;
import com.azure.security.keyvault.keys.models.CreateRsaKeyOptions;
import com.azure.security.keyvault.keys.models.KeyOperation;
import com.google.api.gax.core.NoCredentialsProvider;
import com.google.api.gax.grpc.GrpcTransportChannel;
import com.google.api.gax.rpc.FixedTransportChannelProvider;
import com.google.cloud.kms.v1.CryptoKey.CryptoKeyPurpose;
import com.google.cloud.kms.v1.KeyManagementServiceClient;
import com.google.cloud.kms.v1.KeyManagementServiceSettings;
import com.google.cloud.kms.v1.KeyRing;
import dev.halyx.azure.parameters.ForceHttpPolicy;
import dev.halyx.spring.autoconfigure.HalyxAutoConfiguration;
import dev.halyx.spring.autoconfigure.reactor.HalyxReactorAutoConfiguration;
import io.grpc.ManagedChannelBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyUsageType;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * The cross-cloud key tests on the emulators, on Boot 3.5 and 4: an AWS KMS key on Floci, an Azure Key Vault key on
 * Floci-az and a Google Cloud KMS key on Floci-gcp, each behind its own provider in one application. Data sealed for
 * all three opens on each alone, and keys move between clouds with the body untouched.
 */
@Testcontainers(disabledWithoutDocker = true)
class HalyxCrossCloudKeysIT extends AbstractCrossCloudKeys {

    private static final String GCP_PROJECT = "floci-local";
    private static final String GCP_KEY_RING = "projects/" + GCP_PROJECT + "/locations/global/keyRings/orders";

    @Container
    static final GenericContainer<?> AWS = new GenericContainer<>(
            DockerImageName.parse(System.getProperty("floci.aws.image", "floci/floci:2.2.0")))
            .withExposedPorts(4566)
            .waitingFor(Wait.forListeningPort());

    @Container
    static final GenericContainer<?> AZURE = new GenericContainer<>(
            DockerImageName.parse(System.getProperty("floci.azure.image", "floci/floci-az:0.14.0")))
            .withExposedPorts(4577)
            .waitingFor(Wait.forListeningPort());

    @Container
    static final GenericContainer<?> GCP = new GenericContainer<>(
            DockerImageName.parse(System.getProperty("floci.gcp.image", "floci/floci-gcp:0.10.0")))
            .withExposedPorts(4588)
            .waitingFor(Wait.forListeningPort());

    @BeforeAll
    static void keys() throws Exception {
        try (KmsClient kms = KmsClient.builder().region(Region.US_EAST_1).endpointOverride(awsEndpoint())
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .build()) {
            String keyId = kms.createKey(b -> b.keySpec(KeySpec.SYMMETRIC_DEFAULT)
                    .keyUsage(KeyUsageType.ENCRYPT_DECRYPT)).keyMetadata().keyId();
            kms.createAlias(b -> b.aliasName("alias/orders-data").targetKeyId(keyId));
        }

        new KeyClientBuilder().vaultUrl(vaultUrl())
                .credential(request -> Mono.just(new AccessToken("emulator", OffsetDateTime.now().plusHours(1))))
                .addPolicy(new ForceHttpPolicy()).disableChallengeResourceVerification().buildClient()
                .createRsaKey(new CreateRsaKeyOptions("orders-data").setKeySize(2048)
                        .setKeyOperations(KeyOperation.WRAP_KEY, KeyOperation.UNWRAP_KEY));

        var channel = ManagedChannelBuilder.forAddress(GCP.getHost(), GCP.getMappedPort(4588)).usePlaintext().build();
        try (KeyManagementServiceClient kms = KeyManagementServiceClient.create(KeyManagementServiceSettings
                .newBuilder()
                .setTransportChannelProvider(FixedTransportChannelProvider.create(GrpcTransportChannel.create(channel)))
                .setCredentialsProvider(NoCredentialsProvider.create()).build())) {
            kms.createKeyRing("projects/" + GCP_PROJECT + "/locations/global", "orders", KeyRing.getDefaultInstance());
            kms.createCryptoKey(GCP_KEY_RING, "orders-data", com.google.cloud.kms.v1.CryptoKey.newBuilder()
                    .setPurpose(CryptoKeyPurpose.ENCRYPT_DECRYPT).build());
        } finally {
            channel.shutdownNow();
        }
    }

    private static URI awsEndpoint() {
        return URI.create("http://" + AWS.getHost() + ":" + AWS.getMappedPort(4566));
    }

    private static String vaultUrl() {
        // https is what the SDKs require; the emulator policy downgrades it to http on the wire.
        return "https://" + AZURE.getHost() + ":" + AZURE.getMappedPort(4577) + "/devstoreaccount1-keyvault";
    }

    @Override
    protected List<String> clouds() {
        return List.of("aws", "azure", "gcp");
    }

    @Override
    protected ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HalyxAutoConfiguration.class,
                        HalyxReactorAutoConfiguration.class))
                .withPropertyValues(
                        "halyx.providers.aws.type=aws",
                        "halyx.providers.aws.region=us-east-1",
                        "halyx.providers.aws.endpoint=" + awsEndpoint(),
                        "halyx.providers.aws.credentials.type=static",
                        "halyx.providers.aws.credentials.id=test",
                        "halyx.providers.aws.credentials.secret=test",
                        "halyx.providers.azure.type=azure",
                        "halyx.providers.azure.credentials.type=anonymous",
                        "halyx.providers.gcp.type=gcp",
                        "halyx.providers.gcp.endpoint=http://" + GCP.getHost() + ":" + GCP.getMappedPort(4588),
                        "halyx.providers.gcp.credentials.type=anonymous",
                        "halyx.providers.gcp.properties[gcp.project-id]=" + GCP_PROJECT,
                        "halyx.key-stores.awskeys.provider=aws",
                        "halyx.key-stores.awskeys.prefix=orders-",
                        "halyx.key-stores.azurekeys.provider=azure",
                        "halyx.key-stores.azurekeys.location=" + vaultUrl(),
                        "halyx.key-stores.azurekeys.prefix=orders-",
                        "halyx.key-stores.azurekeys.properties[azure.emulator.insecure-http]=true",
                        "halyx.key-stores.gcpkeys.provider=gcp",
                        "halyx.key-stores.gcpkeys.location=" + GCP_KEY_RING,
                        "halyx.key-stores.gcpkeys.prefix=orders-",
                        "halyx.keys.onaws.store=awskeys",
                        "halyx.keys.onaws.name=data",
                        "halyx.keys.onaws.check-on-startup=true",
                        "halyx.keys.onazure.store=azurekeys",
                        "halyx.keys.onazure.name=data",
                        "halyx.keys.onazure.check-on-startup=true",
                        "halyx.keys.ongcp.store=gcpkeys",
                        "halyx.keys.ongcp.name=data",
                        "halyx.keys.ongcp.check-on-startup=true");
    }
}
