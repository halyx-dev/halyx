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
package dev.halyx.tck;

import dev.halyx.keys.KeyStoreConfig;
import dev.halyx.keys.SigningAlgorithm;

import java.util.Optional;

/**
 * The key store kit on a store with a prefix, as the real-cloud runs use it: the keys are {@code tck-*}, the store's
 * prefix is {@code tck-}, and the kit names them {@code data}, {@code other} and so on. Stores the kit makes with a
 * prefix of their own put it after {@code tck-}.
 */
class InMemoryPrefixedKeyStoreConformanceTest extends InMemoryKeyStoreConformanceTest {

    private static final String PREFIX = "tck-";

    @Override
    protected KeyStoreConfig.Builder config() {
        return KeyStoreConfig.builder().prefix(PREFIX);
    }

    @Override
    protected String encryptionKey() {
        return unprefixed(super.encryptionKey());
    }

    @Override
    protected String otherEncryptionKey() {
        return unprefixed(super.otherEncryptionKey());
    }

    @Override
    protected String disposableKey() {
        return unprefixed(super.disposableKey());
    }

    @Override
    protected String signingKey(SigningAlgorithm algorithm) {
        return unprefixed(super.signingKey(algorithm));
    }

    @Override
    protected Optional<String> macKey() {
        return super.macKey().map(InMemoryPrefixedKeyStoreConformanceTest::unprefixed);
    }

    @Override
    protected void rotate(String name) {
        super.rotate(PREFIX + name);
    }

    @Override
    protected void disable(String name) {
        super.disable(PREFIX + name);
    }

    @Override
    protected void enable(String name) {
        super.enable(PREFIX + name);
    }

    private static String unprefixed(String name) {
        return name.substring(PREFIX.length());
    }
}
