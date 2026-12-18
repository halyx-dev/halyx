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

import dev.halyx.error.DataIntegrityException;
import dev.halyx.error.InvalidArgumentException;
import dev.halyx.keys.CryptoKey;
import dev.halyx.keys.CryptoKeys;
import dev.halyx.keys.KeyStore;
import dev.halyx.keys.SealedData;
import dev.halyx.keys.SealedHeader;
import dev.halyx.keys.WrappedKey;
import dev.halyx.reactor.ReactiveCryptoKey;
import dev.halyx.reactor.ReactiveCryptoKeys;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One envelope for keys on several clouds at once: data sealed for a key on each opens on each cloud alone, another
 * cloud's store refuses it, and keys are added, moved and removed with the encrypted body untouched. Key stores and
 * keys come from Spring properties, one provider per cloud in one application.
 *
 * <p>A subclass names two or more clouds and gives an application with, for each cloud {@code c}, a key store bean
 * {@code <c>keys} and a key bean {@code on<c>} in it (with its reactive view {@code on<c>Reactive}). It runs on the
 * emulators ({@link HalyxCrossCloudKeysIT}) and on real clouds ({@link RealSpringCrossCloudKeysIT}).
 */
abstract class AbstractCrossCloudKeys {

    static final byte[] AAD = "orders/o-1".getBytes(StandardCharsets.UTF_8);
    /** Several segments, and far more body than header, so the body's bytes can be compared on their own. */
    static final byte[] DATA = random(200 * 1024);

    /** The clouds, in order, by the names their beans use: two or more of {@code aws}, {@code azure}, {@code gcp}. */
    protected abstract List<String> clouds();

    /** The application, with a provider, a key store and a key per cloud. */
    protected abstract ApplicationContextRunner runner();

    /** One cloud's key and key store, from the application. */
    private record Cloud(String name, CryptoKey key, KeyStore store) {
    }

    private List<Cloud> clouds(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed();
        assertThat(clouds()).as("cross-cloud tests need two clouds at least").hasSizeGreaterThanOrEqualTo(2);
        return clouds().stream().map(name -> new Cloud(name, context.getBean("on" + name, CryptoKey.class),
                context.getBean(name + "keys", KeyStore.class))).toList();
    }

    @Test
    void dataSealedForEveryCloudOpensOnEachCloudAlone() {
        runner().run(context -> {
            List<Cloud> clouds = clouds(context);

            SealedData sealed = CryptoKeys.encrypt(DATA, AAD, keys(clouds));

            assertThat(keyIds(sealed)).containsExactlyElementsOf(keyIds(clouds));
            for (Cloud cloud : clouds) {
                SealedData alone = only(sealed, cloud);
                assertThat(alone.keys()).hasSize(1);
                assertThat(cloud.key().decrypt(alone, AAD)).as(cloud.name()).isEqualTo(DATA);
                assertThat(cloud.store().decrypt(alone, AAD)).as(cloud.name()).isEqualTo(DATA);
                for (Cloud other : clouds) {
                    if (other != cloud) {
                        assertThatThrownBy(() -> other.store().decrypt(alone, AAD))
                                .as("%s can't open data sealed for %s alone", other.name(), cloud.name())
                                .isInstanceOf(InvalidArgumentException.class);
                    }
                }
            }
            Cloud last = clouds.get(clouds.size() - 1);
            assertThatThrownBy(() -> last.key().decrypt(sealed, "orders/o-2".getBytes(StandardCharsets.UTF_8)))
                    .as("the AAD is still checked").isInstanceOf(DataIntegrityException.class);
        });
    }

    @Test
    void addToMovesDataOntoAnotherCloudWithoutTouchingTheBody() {
        runner().run(context -> {
            List<Cloud> clouds = clouds(context);
            Cloud first = clouds.get(0);
            Cloud last = clouds.get(clouds.size() - 1);
            SealedData sealed = CryptoKeys.encrypt(DATA, AAD, keys(clouds.subList(0, clouds.size() - 1)));

            SealedData added = last.key().addTo(sealed, first.store());
            SealedData onLast = only(added, last);

            assertThat(keyIds(added)).containsExactlyElementsOf(keyIds(clouds));
            assertThat(body(added)).isEqualTo(body(sealed));
            assertThat(body(onLast)).isEqualTo(body(sealed));
            assertThat(last.store().decrypt(onLast, AAD)).isEqualTo(DATA);
            assertThatThrownBy(() -> first.store().decrypt(onLast, AAD)).isInstanceOf(InvalidArgumentException.class);

            // and back, from the last cloud alone onto the first, opened through the first cloud's entry only
            SealedData back = only(first.key().addTo(onLast, last.store()), first);
            assertThat(body(back)).isEqualTo(body(sealed));
            assertThat(first.store().decrypt(back, AAD)).isEqualTo(DATA);
        });
    }

    @Test
    void rewrapReplacesOneCloudsEntryWithAnothers() {
        runner().run(context -> {
            List<Cloud> clouds = clouds(context);
            Cloud last = clouds.get(clouds.size() - 1);
            Cloud replaced = clouds.get(clouds.size() - 2);
            List<Cloud> kept = clouds.subList(0, clouds.size() - 2);
            SealedData sealed = CryptoKeys.encrypt(DATA, AAD, keys(clouds.subList(0, clouds.size() - 1)));

            SealedData moved = last.key().rewrap(sealed, replaced.store());

            List<String> expected = new ArrayList<>(keyIds(kept));
            expected.add(keyId(last.key()));
            assertThat(keyIds(moved)).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(body(moved)).isEqualTo(body(sealed));
            assertThat(last.store().decrypt(only(moved, last), AAD)).isEqualTo(DATA);
            for (Cloud cloud : kept) {
                assertThat(cloud.store().decrypt(only(moved, cloud), AAD)).as(cloud.name()).isEqualTo(DATA);
            }
            assertThatThrownBy(() -> replaced.store().decrypt(moved, AAD))
                    .isInstanceOf(InvalidArgumentException.class);
        });
    }

    @Test
    void aStreamSealedForEveryCloudOpensOnEach() {
        runner().run(context -> {
            List<Cloud> clouds = clouds(context);
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            try (OutputStream out = CryptoKeys.encryptingStream(sink, AAD, keys(clouds))) {
                out.write(DATA);
            }

            for (Cloud cloud : clouds) {
                SealedData alone = only(SealedData.parse(sink.toByteArray()), cloud);
                try (InputStream in = cloud.store().decryptingStream(new ByteArrayInputStream(alone.toBytes()),
                        AAD)) {
                    assertThat(in.readAllBytes()).as(cloud.name()).isEqualTo(DATA);
                }
            }
        });
    }

    @Test
    void theReactiveViewSealsForEveryCloud() {
        runner().run(context -> {
            List<Cloud> clouds = clouds(context);
            ReactiveCryptoKey[] reactive = clouds.stream()
                    .map(cloud -> context.getBean("on" + cloud.name() + "Reactive", ReactiveCryptoKey.class))
                    .toArray(ReactiveCryptoKey[]::new);

            SealedData sealed = ReactiveCryptoKeys.encrypt(DATA, AAD, reactive).block(Duration.ofSeconds(60));

            assertThat(sealed).isNotNull();
            assertThat(keyIds(sealed)).hasSameSizeAs(clouds);
            assertThat(reactive[0].decrypt(only(sealed, clouds.get(0)), AAD).block(Duration.ofSeconds(60)))
                    .isEqualTo(DATA);
            for (Cloud cloud : clouds) {
                assertThat(cloud.key().decrypt(only(sealed, cloud), AAD)).as(cloud.name()).isEqualTo(DATA);
            }
        });
    }

    private static CryptoKey[] keys(List<Cloud> clouds) {
        return clouds.stream().map(Cloud::key).toArray(CryptoKey[]::new);
    }

    private static String keyId(CryptoKey key) {
        return key.metadata().keyId();
    }

    private static List<String> keyIds(List<Cloud> clouds) {
        return clouds.stream().map(cloud -> keyId(cloud.key())).toList();
    }

    private static List<String> keyIds(SealedData sealed) {
        return sealed.keys().stream().map(WrappedKey::keyId).toList();
    }

    /** {@code sealed} with every entry but {@code cloud}'s key's removed. */
    private static SealedData only(SealedData sealed, Cloud cloud) {
        SealedData alone = sealed;
        for (String keyId : keyIds(sealed)) {
            if (!keyId.equals(keyId(cloud.key()))) {
                alone = alone.withoutKey(keyId);
            }
        }
        return alone;
    }

    /** The encrypted body: everything after the header. */
    private static byte[] body(SealedData sealed) {
        byte[] bytes = sealed.toBytes();
        int header = SealedHeader.read(new ByteArrayInputStream(bytes)).length();
        return Arrays.copyOfRange(bytes, header, bytes.length);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }
}
