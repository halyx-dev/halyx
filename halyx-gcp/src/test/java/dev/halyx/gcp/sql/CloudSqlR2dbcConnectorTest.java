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
package dev.halyx.gcp.sql;

import dev.halyx.Halyx;
import dev.halyx.config.Credentials;
import dev.halyx.config.ProviderConfig;
import dev.halyx.error.UnsupportedFeatureException;
import dev.halyx.gcp.GcpProperties;
import dev.halyx.sql.SqlAuth;
import dev.halyx.sql.SqlConfig;
import dev.halyx.sql.SqlEndpoint;
import dev.halyx.sql.SqlEngine;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Option;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R2DBC through the Cloud SQL R2DBC connectors, which are test dependencies, as far as it goes without Google. */
class CloudSqlR2dbcConnectorTest {

    @Test
    void optionsNameTheConnectorsDriverAndProtocol() {
        assertThat(CloudSqlConnector.r2dbcOptions(SqlEngine.POSTGRESQL, "p:r:i", true))
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                        "driver", "gcp", "protocol", "postgresql", "ENABLE_IAM_AUTH", "true"));
        assertThat(CloudSqlConnector.r2dbcOptions(SqlEngine.MYSQL, "p:r:i", false))
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.of("driver", "gcp", "protocol", "mysql"));
    }

    @Test
    void sqlServerHasNoR2dbcConnector() {
        assertThatThrownBy(() -> CloudSqlConnector.r2dbcOptions(SqlEngine.SQLSERVER, "p:r:i", false))
                .isInstanceOf(UnsupportedFeatureException.class)
                .hasMessageContaining("no Cloud SQL R2DBC connector for SQL Server");
    }

    @Test
    void anInstanceGivesAnEndpointForTheConnector() {
        try (Halyx halyx = gcp(Credentials.defaultChain())) {
            SqlEndpoint endpoint = halyx.provider("gcp").sqlEndpoint(config(SqlEngine.POSTGRESQL));

            assertThat(endpoint.host()).isEqualTo("shop:europe-west1:orders");
            assertThat(endpoint.database()).isEqualTo("orders");
            assertThat(endpoint.tlsRequired()).as("the connector sets up TLS").isFalse();
            assertThat(endpoint.r2dbcOptions()).containsEntry("driver", "gcp").containsEntry("protocol", "postgresql")
                    .doesNotContainKey("ENABLE_IAM_AUTH").doesNotContainKey("TARGET_PRINCIPAL");
            assertThat(endpoint.credentials().login().username()).isEqualTo("orders_admin");
            assertThat(endpoint.credentials().login().password()).isEqualTo("secret");
        }
    }

    @Test
    void anImpersonatedIdentityIsTheConnectorsTargetPrincipal() {
        try (Halyx halyx = gcp(Credentials.impersonate("orders@shop.iam.gserviceaccount.com"))) {
            assertThat(halyx.provider("gcp").sqlEndpoint(config(SqlEngine.MYSQL)).r2dbcOptions())
                    .containsEntry("TARGET_PRINCIPAL", "orders@shop.iam.gserviceaccount.com");
        }
    }

    /** R2DBC finds Google's driver by these options, and it builds its factory without calling Google. */
    @ParameterizedTest
    @EnumSource(value = SqlEngine.class, names = {"POSTGRESQL", "MYSQL"})
    void googlesConnectorAcceptsTheOptions(SqlEngine engine) {
        ConnectionFactoryOptions.Builder options = ConnectionFactoryOptions.builder()
                .option(ConnectionFactoryOptions.HOST, "shop:europe-west1:orders")
                .option(ConnectionFactoryOptions.DATABASE, "orders")
                .option(ConnectionFactoryOptions.USER, "orders-app");
        CloudSqlConnector.r2dbcOptions(engine, "shop:europe-west1:orders", true)
                .forEach((name, value) -> options.option(Option.valueOf(name), value));

        assertThat(ConnectionFactories.get(options.build()).getClass().getName())
                .isEqualTo("com.google.cloud.sql.core.CloudSqlConnectionFactory");
    }

    private static Halyx gcp(Credentials credentials) {
        return Halyx.builder().register("gcp", ProviderConfig.of("gcp")
                .property(GcpProperties.PROJECT_ID, "shop")
                .credentials(credentials)).build();
    }

    private static SqlConfig config(SqlEngine engine) {
        return SqlConfig.builder(engine)
                .database("orders")
                .auth(SqlAuth.password("orders_admin", "secret"))
                .property(GcpProperties.SQL_INSTANCE, "shop:europe-west1:orders")
                .build();
    }
}
