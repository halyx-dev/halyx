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

import dev.halyx.sql.SqlEndpoint;
import dev.halyx.sql.SqlEngine;
import dev.halyx.sql.spi.SqlLogin;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Option;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DriversTest {

    private static final Map<String, String> OPTIONS = Map.of(
            "driver", RecordingConnectionFactoryProvider.DRIVER, "protocol", "postgresql", "ENABLE_IAM_AUTH", "true");

    @Test
    void aProvidersOwnDriverGetsItsOptionsWithTheHostDatabaseAndLogin() {
        SqlEndpoint endpoint = new SqlEndpoint(SqlEngine.POSTGRESQL, "project:region:instance", 5432, "orders",
                () -> SqlLogin.password("orders_app", "secret"), false, OPTIONS);

        var factory = (RecordingConnectionFactoryProvider.Recorded) Drivers.forEndpoint(endpoint)
                .apply(SqlLogin.password("orders_app", "secret"));

        ConnectionFactoryOptions options = factory.options();
        assertThat(options.getValue(ConnectionFactoryOptions.DRIVER)).isEqualTo(RecordingConnectionFactoryProvider.DRIVER);
        assertThat(options.getValue(ConnectionFactoryOptions.PROTOCOL)).isEqualTo("postgresql");
        assertThat(options.getValue(ConnectionFactoryOptions.HOST)).isEqualTo("project:region:instance");
        assertThat(options.getValue(ConnectionFactoryOptions.DATABASE)).isEqualTo("orders");
        assertThat(options.getValue(ConnectionFactoryOptions.USER)).isEqualTo("orders_app");
        assertThat(String.valueOf(options.getValue(ConnectionFactoryOptions.PASSWORD))).isEqualTo("secret");
        assertThat(options.getValue(Option.valueOf("ENABLE_IAM_AUTH"))).isEqualTo("true");
        assertThat(options.hasOption(ConnectionFactoryOptions.PORT)).as("the driver chooses the port").isFalse();
    }

    @Test
    void aLoginWithoutAPasswordSendsNone() {
        SqlEndpoint endpoint = new SqlEndpoint(SqlEngine.MYSQL, "p:r:i", 3306, "orders",
                () -> SqlLogin.password("orders-app", null), false, OPTIONS);

        var factory = (RecordingConnectionFactoryProvider.Recorded) Drivers.forEndpoint(endpoint)
                .apply(SqlLogin.password("orders-app", null));

        assertThat(factory.options().hasOption(ConnectionFactoryOptions.PASSWORD)).isFalse();
    }

    @Test
    void loginsWithJdbcPropertiesAreRefused() {
        SqlEndpoint endpoint = new SqlEndpoint(SqlEngine.SQLSERVER, "p:r:i", 1433, "orders",
                () -> SqlLogin.password("u", "p"), false, OPTIONS);
        SqlLogin token = new SqlLogin("u", null, Map.of("accessToken", "t"), null);

        assertThatThrownBy(() -> Drivers.forEndpoint(endpoint).apply(token)).hasMessageContaining("connection properties");
    }

    @Test
    void endpointsWithoutOptionsKeepTheEnginesDriver() {
        SqlEndpoint endpoint = new SqlEndpoint(SqlEngine.POSTGRESQL, "db.example", 5432, "orders",
                () -> SqlLogin.password("u", "p"), true);

        assertThat(endpoint.r2dbcOptions()).isEmpty();
        assertThat(Drivers.forEndpoint(endpoint).apply(SqlLogin.password("u", "p")).getClass().getName())
                .isEqualTo("io.r2dbc.postgresql.PostgresqlConnectionFactory");
    }
}
