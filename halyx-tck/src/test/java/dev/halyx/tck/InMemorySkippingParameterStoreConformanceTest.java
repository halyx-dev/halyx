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

import java.util.Map;

/**
 * The parameter kit with a test declared not applicable, as the real-cloud runs declare SSM's {@code largeValues}
 * through encryption: the skipped test must be skipped, not fail in its clean-up.
 */
class InMemorySkippingParameterStoreConformanceTest extends InMemoryParameterStoreConformanceTest {

    @Override
    protected Map<String, String> notApplicableWithEncryption() {
        return Map.of("largeValues", "declared here to check the kit skips it cleanly");
    }
}
