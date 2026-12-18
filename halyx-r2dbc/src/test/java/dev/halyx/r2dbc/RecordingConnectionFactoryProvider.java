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
package dev.halyx.r2dbc;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryMetadata;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.ConnectionFactoryProvider;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

/** An R2DBC driver, {@code halyx-recording}, that only keeps the options it was created with. */
public final class RecordingConnectionFactoryProvider implements ConnectionFactoryProvider {

    static final String DRIVER = "halyx-recording";

    /** A factory that remembers its options and opens no connections. */
    record Recorded(ConnectionFactoryOptions options) implements ConnectionFactory {

        @Override
        public Publisher<? extends Connection> create() {
            return Mono.error(new UnsupportedOperationException("recording only"));
        }

        @Override
        public ConnectionFactoryMetadata getMetadata() {
            return () -> DRIVER;
        }
    }

    @Override
    public ConnectionFactory create(ConnectionFactoryOptions options) {
        return new Recorded(options);
    }

    @Override
    public boolean supports(ConnectionFactoryOptions options) {
        return DRIVER.equals(options.getValue(ConnectionFactoryOptions.DRIVER));
    }

    @Override
    public String getDriver() {
        return DRIVER;
    }
}
